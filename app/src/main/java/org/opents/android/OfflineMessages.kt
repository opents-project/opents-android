package org.opents.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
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
    fun connectionAvailable(): Boolean {
        val target = directRecipient ?: return true
        val snapshot = model.snapshot ?: return false
        return !snapshot.reconnecting && snapshot.currentChannel != null &&
            snapshot.audioGeneration == target.generation && snapshot.serverKey == target.serverKey &&
            snapshot.identityUid == target.identityUid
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
                error = response.permission?.let { "Permission denied (#$it)." } ?: "Permission denied."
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

    LaunchedEffect(directRecipient) {
        if (directRecipient == null) run { request(OfflineMessageAction.List) }
    }
    AlertDialog(
        onDismissRequest = close,
        title = {
            Text(stringResource(if (directRecipient == null) R.string.offline_messages else R.string.write_offline_message))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) LinearProgressIndicator()
                error?.let { Text(it) }
                val selected = message
                when {
                    writing -> {
                        if (directRecipient == null) {
                            Field(stringResource(R.string.recipient_uid), recipient) { recipient = it }
                        } else {
                            Text(stringResource(R.string.offline_message_to, directRecipient.name))
                        }
                        Field(stringResource(R.string.subject), subject) { subject = it }
                        OutlinedTextField(value = content, onValueChange = { content = it },
                            label = { Text(stringResource(R.string.message)) }, maxLines = 5)
                    }
                    selected != null -> {
                        Text(selected.subject)
                        Text(model.friends[selected.senderUid] ?: selected.senderUid)
                        Text(selected.text)
                        Row {
                            TextButton(enabled = !busy, onClick = {
                                run {
                                    if (request(OfflineMessageAction.MarkRead(selected.id))) {
                                        request(OfflineMessageAction.List)
                                        message = null
                                    }
                                }
                            }) { Text(stringResource(R.string.mark_read)) }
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
                                TextButton(enabled = !busy, onClick = { run { request(OfflineMessageAction.Read(entry.id)) } }) {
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
                            if (directRecipient != null) {
                                close()
                            } else {
                                writing = false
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
            if (writing || message != null) TextButton(enabled = !busy, onClick = {
                if (directRecipient != null) {
                    close()
                } else {
                    writing = false
                    message = null
                    error = null
                }
            }) { Text(stringResource(R.string.cancel)) }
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
