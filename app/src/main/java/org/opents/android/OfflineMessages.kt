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
    val generation: ULong,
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
    val generation = directRecipient?.generation ?: initial.audioGeneration
    fun connectionAvailable(): Boolean {
        val snapshot = model.snapshot ?: return false
        return !snapshot.reconnecting && snapshot.currentChannel != null &&
            snapshot.audioGeneration == generation && snapshot.serverKey == serverKey &&
            snapshot.identityUid == identityUid
    }

    val available = connectionAvailable()
    val latestClose by rememberUpdatedState(close)
    LaunchedEffect(available) {
        if (!available) latestClose()
    }
    if (!available) return

    val scope = rememberCoroutineScope()
    var messages by remember { mutableStateOf(emptyList<OfflineMessageHeader>()) }
    var message by remember { mutableStateOf<OfflineMessageBody?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var writing by remember(directRecipient) { mutableStateOf(directRecipient != null) }
    var deleting by remember { mutableStateOf<OfflineMessageBody?>(null) }
    var recipient by remember(directRecipient) { mutableStateOf(directRecipient?.uid.orEmpty()) }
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
    var subject by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }

    suspend fun request(action: OfflineMessageAction): Boolean {
        if (!connectionAvailable()) return false
        return when (val response = model.offlineMessage(action)) {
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

    fun run(operation: suspend () -> Unit) {
        if (busy) return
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
                writing = false
                recipient = ""
                subject = ""
                content = ""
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

    LaunchedEffect(directRecipient) {
        if (directRecipient == null) run { request(OfflineMessageAction.List) }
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
                if (busy) LinearProgressIndicator()
                error?.let { Text(it) }
                val selected = message
                when {
                    writing -> {
                        if (directRecipient == null) {
                            Field(stringResource(R.string.recipient_uid), recipient) { recipient = it }
                            known[recipient.trim()]?.let { Text(it) }
                            if (known.isNotEmpty()) {
                                var picking by remember { mutableStateOf(false) }
                                Box {
                                    TextButton(onClick = { picking = true }) { Text(stringResource(R.string.known_recipients)) }
                                    DropdownMenu(expanded = picking, onDismissRequest = { picking = false },
                                        modifier = Modifier.heightIn(max = 240.dp)) {
                                        known.entries.sortedWith(compareBy({ it.value.lowercase() }, { it.key })).forEach { (uid, name) ->
                                            DropdownMenuItem(text = { Text(name) }, onClick = { recipient = uid; picking = false })
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(stringResource(R.string.offline_message_to, directRecipient.name))
                        }
                        Field(stringResource(R.string.subject), subject) { subject = it }
                        OutlinedTextField(value = content, onValueChange = { content = it },
                            label = { Text(stringResource(R.string.message)) }, maxLines = 5)
                    }
                    selected != null -> {
                        Text(selected.subject)
                        Text(known[selected.senderUid] ?: selected.senderUid)
                        Text(selected.text)
                        Row {
                            TextButton(enabled = !busy, onClick = {
                                recipient = selected.senderUid
                                writing = true
                                error = null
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
                            TextButton(enabled = !busy, onClick = { writing = true }) {
                                Text(stringResource(R.string.new_message))
                            }
                        }
                        if (!busy && messages.isEmpty() && error == null) Text(stringResource(R.string.empty_inbox))
                        LazyColumn(Modifier.heightIn(max = 280.dp)) {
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
                TextButton(enabled = !busy && recipient.isNotBlank() && subject.isNotBlank() &&
                    content.isNotBlank(), onClick = {
                    run {
                        if (request(OfflineMessageAction.Send(recipient.trim(), subject.trim(), content))) {
                            Toast.makeText(context, R.string.offline_sent, Toast.LENGTH_SHORT).show()
                            if (directRecipient != null) {
                                close()
                            } else {
                                writing = false
                                message = null
                                recipient = ""
                                content = ""
                                subject = ""
                            }
                        }
                    }
                }) { Text(stringResource(R.string.send)) }
            } else TextButton(onClick = close) { Text(stringResource(R.string.close)) }
        },
        dismissButton = {
            if (writing || message != null) TextButton(enabled = !busy, onClick = ::back) {
                Text(stringResource(if (writing) R.string.cancel else R.string.offline_back))
            }
        },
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
