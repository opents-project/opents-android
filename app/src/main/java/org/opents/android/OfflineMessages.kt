package org.opents.android

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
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
    AlertDialog(
        onDismissRequest = { if (!busy) back() },
        title = {
            Text(stringResource(if (directRecipient == null) R.string.offline_messages else R.string.write_offline_message))
        },
        text = {
            Column(
                modifier = if (writing || message != null) Modifier.verticalScroll(rememberScrollState()) else Modifier,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (busy || sending) LinearProgressIndicator()
                if (!available) Text(stringResource(R.string.reconnecting))
                error?.let { Text(it) }
                val selected = message
                when {
                    writing -> {
                        if (draft.deliveryUnconfirmed) Text(stringResource(R.string.offline_delivery_unconfirmed))
                        if (slot == OfflineDrafts.NEW) {
                            Field(stringResource(R.string.recipient_uid), recipient) { edit { current -> current.copy(recipient = it) } }
                            known[recipient.trim()]?.let { Text(it) }
                            if (known.isNotEmpty()) {
                                var picking by remember { mutableStateOf(false) }
                                Box {
                                    TextButton(onClick = { picking = true }) { Text(stringResource(R.string.known_recipients)) }
                                    DropdownMenu(expanded = picking, onDismissRequest = { picking = false },
                                        modifier = Modifier.heightIn(max = 240.dp)) {
                                        known.entries.sortedWith(compareBy({ it.value.lowercase() }, { it.key })).forEach { (uid, name) ->
                                            DropdownMenuItem(text = { Text(name) }, onClick = { edit { current -> current.copy(recipient = uid) }; picking = false })
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(stringResource(R.string.offline_message_to, known[recipient] ?: draft.name.ifBlank { recipient }))
                        }
                        Field(stringResource(R.string.subject), subject) { edit { current -> current.copy(subject = it) } }
                        OutlinedTextField(value = content, onValueChange = { edit { current -> current.copy(body = it) } },
                            label = { Text(stringResource(R.string.message)) }, maxLines = 5)
                        if (draft.revision.isNotEmpty()) {
                            TextButton(enabled = !busy && !sending, onClick = { discard = true }) { Text(stringResource(R.string.discard_offline_draft)) }
                        }
                    }
                    selected != null -> {
                        Text(selected.subject)
                        Text(known[selected.senderUid] ?: selected.senderUid)
                        Text(selected.text)
                        Row {
                            TextButton(enabled = !busy, onClick = {
                                composeFor(selected.senderUid)
                            }) { Text(stringResource(R.string.offline_reply)) }
                            if (messages.any { it.id == selected.id && !it.isRead }) {
                                TextButton(enabled = !busy, onClick = { run { markRead(selected.id) } }) {
                                    Text(stringResource(R.string.mark_read))
                                }
                            }
                            TextButton(enabled = !busy, onClick = { deleting = selected }) {
                                Text(stringResource(R.string.delete))
                            }
                        }
                    }
                    else -> {
                        Row {
                            TextButton(enabled = !busy, onClick = { run { request(OfflineMessageAction.List) } }) {
                                Text(stringResource(R.string.refresh))
                            }
                            TextButton(enabled = !busy, onClick = { composeFor(null) }) {
                                Text(stringResource(R.string.new_message))
                            }
                        }
                        if (!busy && messages.isEmpty() && saved.isEmpty() && error == null) Text(stringResource(R.string.empty_inbox))
                        LazyColumn(Modifier.heightIn(max = 280.dp)) {
                            items(saved.entries.filter { it.value.revision.isNotEmpty() }.sortedBy { it.value.name }, key = { it.key }) { (key, entry) ->
                                TextButton(onClick = { slot = key }) {
                                    Text(stringResource(R.string.offline_draft, entry.subject.ifBlank { entry.name.ifBlank { entry.recipient } }))
                                }
                            }
                            items(messages, key = { it.id.toLong() }) { entry ->
                                TextButton(enabled = !busy, onClick = {
                                    run { if (request(OfflineMessageAction.Read(entry.id)) && !entry.isRead) markRead(entry.id) }
                                }) {
                                    Text(if (entry.isRead) entry.subject else "• ${entry.subject}")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (writing) {
                TextButton(enabled = available && !busy && !sending && recipient.isNotBlank() &&
                    subject.isNotBlank() && content.isNotBlank(), onClick = {
                    val submittedSlot = slot ?: return@TextButton
                    val expectedGeneration = generation ?: return@TextButton
                    val pending = model.sendOfflineDraft(account, expectedGeneration, submittedSlot, draft.revision)
                        ?: return@TextButton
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
                }) { Text(stringResource(R.string.send)) }
            } else TextButton(onClick = close) { Text(stringResource(R.string.close)) }
        },
        dismissButton = {
            if (writing || message != null) TextButton(enabled = !busy, onClick = ::back) {
                Text(stringResource(R.string.offline_back))
            }
        },
    )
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
