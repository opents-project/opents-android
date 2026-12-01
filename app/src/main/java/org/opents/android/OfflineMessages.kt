package org.opents.android

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.text.DateFormat
import java.util.Date
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import uniffi.opents_core.OfflineMessageAction
import uniffi.opents_core.OfflineMessageBody
import uniffi.opents_core.OfflineMessageHeader
import uniffi.opents_core.OfflineMessageResponse

internal data class OfflineMessageRecipient(
    val uid: String,
    val name: String,
    val serverKey: String?,
    val identityUid: String,
) {
    companion object {
        val saver = listSaver<OfflineMessageRecipient?, String>(
            save = { if (it == null) emptyList() else listOf(it.uid, it.name, it.serverKey.orEmpty(), it.identityUid) },
            restore = { if (it.size == 4) OfflineMessageRecipient(it[0], it[1], it[2], it[3]) else null },
        )
    }
}

internal data class OfflineDraftSendResult(val response: OfflineMessageResponse?, val removed: Boolean)

internal fun offlineDeliveryUnconfirmed(response: OfflineMessageResponse?): Boolean =
    response == null || response is OfflineMessageResponse.Failed && response.message in setOf(
        "Connection closed", "Connection interrupted", "Offline message request timed out.",
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OfflineMessages(
    model: ConnectionModel,
    directRecipient: OfflineMessageRecipient? = null,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val initial = remember(model) { model.snapshot } ?: return
    val serverKey = directRecipient?.serverKey ?: initial.serverKey
    val identityUid = directRecipient?.identityUid ?: initial.identityUid
    if (serverKey == null || identityUid.isBlank()) return
    val account = remember(serverKey, identityUid) { ChatHistoryAccount(serverKey, identityUid) }
    val drafts = remember(account) { OfflineDrafts.forAccount(context, account) }
    val current = model.snapshot
    val sameAccount = current?.serverKey == account.server && current.identityUid == account.identity
    val generation = current?.audioGeneration
    fun connectionAvailable(): Boolean {
        val latest = model.snapshot ?: return false
        return !latest.reconnecting && latest.currentChannel != null && latest.audioGeneration == generation &&
            latest.serverKey == account.server && latest.identityUid == account.identity
    }
    val available = connectionAvailable()
    if (current != null && !current.reconnecting && !sameAccount) {
        LaunchedEffect(account) { close() }
        return
    }

    val scope = rememberCoroutineScope()
    var messages by remember { mutableStateOf(emptyList<OfflineMessageHeader>()) }
    var message by remember { mutableStateOf<OfflineMessageBody?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var slot by rememberSaveable(account, directRecipient?.uid) {
        mutableStateOf(directRecipient?.uid?.let(OfflineDrafts::recipientSlot))
    }
    val writing = slot != null
    val saved = drafts.entries
    val sending = drafts.isSending(slot)
    fun composeFor(uid: String?) {
        slot = uid?.let(OfflineDrafts::recipientSlot) ?: OfflineDrafts.NEW
        error = null
    }
    var discard by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<OfflineMessageBody?>(null) }
    val rooms = model.snapshot?.rooms.orEmpty()
    val known = remember(rooms, model.friends, directRecipient) {
        buildMap {
            putAll(model.friends)
            for (room in rooms) for (member in room.memberDetails) {
                member.uid?.takeIf { it.isNotBlank() && !member.isSelf }?.let { put(it, member.name) }
            }
            if (directRecipient != null) put(directRecipient.uid, directRecipient.name)
        }
    }
    val defaultRecipient = slot?.takeIf { it != OfflineDrafts.NEW }?.removePrefix("to:").orEmpty()
    val initialDraft = OfflineDraft(defaultRecipient, known[defaultRecipient].orEmpty())
    val draft = saved[slot] ?: initialDraft
    fun edit(change: (OfflineDraft) -> OfflineDraft) {
        val key = slot ?: return
        if (!busy) drafts.update(key, initialDraft, change)
    }
    val recipient = draft.recipient
    val subject = draft.subject
    val content = draft.body

    fun handleResponse(response: OfflineMessageResponse): Boolean {
        return when (response) {
            is OfflineMessageResponse.Inbox -> { messages = response.messages; true }
            is OfflineMessageResponse.Message -> { message = response.body; true }
            OfflineMessageResponse.Confirmed -> true
            is OfflineMessageResponse.Failed -> { error = response.message; false }
            is OfflineMessageResponse.PermissionDenied -> {
                error = response.permission?.let { context.getString(R.string.offline_permission_id, it.toString()) }
                    ?: context.getString(R.string.offline_permission)
                false
            }
        }
    }

    suspend fun request(action: OfflineMessageAction): Boolean =
        connectionAvailable() && handleResponse(model.offlineMessage(action))

    fun run(operation: suspend () -> Unit) {
        if (busy || !connectionAvailable()) return
        busy = true
        error = null
        scope.launch {
            try {
                operation()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                error = failure.localizedMessage ?: "Offline message request failed."
            } finally {
                busy = false
            }
        }
    }

    fun back() {
        when {
            directRecipient != null || (!writing && message == null) -> close()
            writing -> {
                slot = null
                error = null
            }
            else -> { message = null; error = null }
        }
    }

    suspend fun markRead(id: UInt) {
        if (request(OfflineMessageAction.MarkRead(id))) {
            messages = messages.map { if (it.id == id) it.copy(isRead = true) else it }
        }
    }

    LaunchedEffect(directRecipient, generation, available) {
        if (available && directRecipient == null) run { request(OfflineMessageAction.List) }
    }
    fun sendDraft() {
        val submittedSlot = slot ?: return
        val expectedGeneration = generation ?: return
        val pending = model.sendOfflineDraft(account, expectedGeneration, submittedSlot, draft.revision)
            ?: return
        error = null
        scope.launch {
            val result = pending.await()
            if (slot != submittedSlot) return@launch
            val response = result.response
            when {
                response == OfflineMessageResponse.Confirmed -> {
                    Toast.makeText(context, R.string.offline_sent, Toast.LENGTH_SHORT).show()
                    if (result.removed && submittedSlot !in drafts.entries) {
                        if (directRecipient != null) close()
                        else {
                            slot = null
                            message = null
                        }
                    }
                }
                offlineDeliveryUnconfirmed(response) -> {
                    if (drafts.entries[submittedSlot]?.deliveryUnconfirmed != true) {
                        error = context.getString(R.string.offline_delivery_unconfirmed)
                    }
                }
                response != null -> handleResponse(response)
            }
        }
    }

    val selected = message
    val title = when {
        writing -> R.string.write_offline_message
        selected != null -> R.string.offline_message_detail
        else -> R.string.offline_messages
    }
    Dialog(onDismissRequest = { if (!busy) back() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(
                modifier = Modifier.imePadding(),
                containerColor = MaterialTheme.colorScheme.surface,
                topBar = {
                    TopAppBar(
                        title = { Text(stringResource(title)) },
                        navigationIcon = {
                            IconButton(enabled = !busy, onClick = ::back) {
                                Icon(painterResource(R.drawable.ic_mail_back), stringResource(R.string.offline_back))
                            }
                        },
                        actions = {
                            when {
                                writing && draft.revision.isNotEmpty() -> IconButton(enabled = !sending, onClick = { discard = true }) {
                                    Icon(painterResource(R.drawable.ic_mail_delete), stringResource(R.string.discard_offline_draft))
                                }
                                !writing && selected != null -> IconButton(enabled = !busy && available, onClick = { deleting = selected }) {
                                    Icon(painterResource(R.drawable.ic_mail_delete), stringResource(R.string.delete))
                                }
                                !writing -> IconButton(enabled = !busy && available, onClick = { run { request(OfflineMessageAction.List) } }) {
                                    Icon(painterResource(R.drawable.ic_mail_refresh), stringResource(R.string.refresh))
                                }
                            }
                        },
                    )
                },
                floatingActionButton = {
                    if (!writing && selected == null) {
                        val label = stringResource(R.string.new_message)
                        Box(Modifier.windowInsetsPadding(WindowInsets.safeGestures.only(WindowInsetsSides.Bottom))) {
                            ExtendedFloatingActionButton(
                                onClick = { composeFor(null) },
                                modifier = Modifier.semantics { contentDescription = label },
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                icon = { Icon(painterResource(R.drawable.ic_mail_compose), null) },
                                text = { Text(label) },
                            )
                        }
                    }
                },
                bottomBar = {
                    if (writing || selected != null) {
                        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                            Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeContent.only(WindowInsetsSides.Bottom))
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                                if (writing) {
                                    Button(enabled = available && !busy && !sending && recipient.isNotBlank() &&
                                        subject.isNotBlank() && content.isNotBlank(), onClick = ::sendDraft) { Text(stringResource(R.string.send)) }
                                } else if (selected != null) {
                                    if (messages.any { it.id == selected.id && !it.isRead }) TextButton(enabled = available && !busy,
                                        onClick = { run { markRead(selected.id) } }) { Text(stringResource(R.string.mark_read)) }
                                    Button(enabled = !busy, onClick = { composeFor(selected.senderUid) }) { Text(stringResource(R.string.offline_reply)) }
                                }
                            }
                        }
                    }
                },
            ) { padding ->
                Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    if (busy || sending) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (!available) Text(stringResource(R.string.reconnecting), Modifier.padding(12.dp))
                    error?.let { Text(it, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error) }
                    if (writing) {
                        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (draft.deliveryUnconfirmed) Text(stringResource(R.string.offline_delivery_unconfirmed))
                            if (slot == OfflineDrafts.NEW) {
                                Field(stringResource(R.string.recipient_uid), recipient) { edit { current -> current.copy(recipient = it) } }
                                known[recipient.trim()]?.let { Text(it) }
                                if (known.isNotEmpty()) {
                                    var picking by remember { mutableStateOf(false) }
                                    Box {
                                        TextButton(onClick = { picking = true }) { Text(stringResource(R.string.known_recipients)) }
                                        DropdownMenu(expanded = picking, onDismissRequest = { picking = false },
                                            modifier = Modifier.heightIn(max = 280.dp)) {
                                            known.entries.sortedBy { it.value.lowercase() }.forEach { (uid, name) ->
                                                DropdownMenuItem(text = { Text(name) }, onClick = {
                                                    edit { current -> current.copy(recipient = uid) }
                                                    picking = false
                                                })
                                            }
                                        }
                                    }
                                }
                            } else {
                                Text(stringResource(R.string.offline_message_to, known[recipient] ?: draft.name.ifBlank { recipient }),
                                    style = MaterialTheme.typography.titleMedium)
                            }
                            Field(stringResource(R.string.subject), subject) { edit { current -> current.copy(subject = it) } }
                            OutlinedTextField(value = content, onValueChange = { edit { current -> current.copy(body = it) } },
                                label = { Text(stringResource(R.string.message)) }, modifier = Modifier.fillMaxWidth(), minLines = 5)
                        }
                    } else if (selected != null) {
                        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(selected.subject, style = MaterialTheme.typography.headlineSmall)
                            Text(known[selected.senderUid] ?: selected.senderUid, style = MaterialTheme.typography.titleSmall)
                            Text(mailDate(selected.timestamp), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            HorizontalDivider()
                            SelectionContainer { ChatMessageText(selected.text) }
                        }
                    } else if (!busy && messages.isEmpty() && saved.isEmpty() && error == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.empty_inbox)) }
                    } else {
                        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                            items(saved.entries.sortedBy { it.value.name }, key = { it.key }) { (key, entry) ->
                                ListItem(modifier = Modifier.clickable { slot = key },
                                    headlineContent = { Text(stringResource(R.string.offline_draft, entry.subject.ifBlank { stringResource(R.string.new_message) })) },
                                    supportingContent = { Text(known[entry.recipient] ?: entry.name.ifBlank { entry.recipient }) })
                                HorizontalDivider()
                            }
                            items(messages.sortedByDescending { it.timestamp }, key = { it.id.toLong() }) { entry ->
                                InboxRow(entry, known[entry.senderUid] ?: entry.senderUid, enabled = !busy && available) {
                                    run { if (request(OfflineMessageAction.Read(entry.id)) && !entry.isRead) markRead(entry.id) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false },
        title = { Text(stringResource(R.string.discard_offline_draft)) },
        confirmButton = {
            TextButton(onClick = {
                val removed = slot?.let { !drafts.isSending(it) && drafts.removeIfUnchanged(it, draft.revision) }
                discard = false
                if (removed == true) back()
            }) { Text(stringResource(R.string.delete)) }
        },
        dismissButton = { TextButton(onClick = { discard = false }) { Text(stringResource(R.string.cancel)) } },
    )
    deleting?.let { selected ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.delete_message)) },
            text = { Text(selected.subject) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    run {
                        if (request(OfflineMessageAction.Delete(selected.id))) {
                            message = null
                            request(OfflineMessageAction.List)
                        }
                    }
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun InboxRow(entry: OfflineMessageHeader, sender: String, enabled: Boolean, open: () -> Unit) {
    val unread = stringResource(R.string.offline_unread)
    Column(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = open)
        .semantics { if (!entry.isRead) stateDescription = unread }
        .padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!entry.isRead) Spacer(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
            Text(sender, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(mailDate(entry.timestamp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(entry.subject, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            fontWeight = if (entry.isRead) FontWeight.Normal else FontWeight.SemiBold)
    }
    HorizontalDivider()
}

@Composable
private fun mailDate(seconds: Long): String = remember(seconds) {
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(seconds * 1000))
}
