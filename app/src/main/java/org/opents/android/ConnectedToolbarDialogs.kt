package org.opents.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import uniffi.opents_core.RoomMember
import uniffi.opents_core.Snapshot

@Composable
internal fun AwayReasonDialog(previousReason: String, onCancel: () -> Unit, onConfirm: (String, Boolean) -> Unit) {
    var reason by rememberSaveable { mutableStateOf(previousReason) }
    var skipPrompt by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.set_away)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(stringResource(R.string.away_reason_optional), reason) { reason = it }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                    value = skipPrompt, role = Role.Checkbox, onValueChange = { skipPrompt = it },
                ), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = skipPrompt, onCheckedChange = null)
                    Text(stringResource(R.string.away_skip_future_prompt))
                }
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
        confirmButton = { TextButton(onClick = { onConfirm(reason, skipPrompt) }) { Text(stringResource(R.string.set_away)) } },
    )
}

@Composable
internal fun PrivateChatPicker(state: Snapshot, onCancel: () -> Unit, onSelect: (RoomMember) -> Unit) {
    val recipients = state.rooms.asSequence().flatMap { it.memberDetails.asSequence() }
        .filter { !it.isSelf && !it.uid.isNullOrBlank() }.distinctBy { it.uid }
        .sortedBy { it.name.lowercase() }.toList()
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.chat_directs)) },
        text = {
            if (recipients.isEmpty()) {
                Text(stringResource(R.string.no_private_chat_recipients))
            } else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                items(recipients, key = { it.clientId.toInt() }) { recipient ->
                    TextButton(onClick = { onSelect(recipient) }) { Text(recipient.name) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

internal fun Snapshot.publicIdentityUid(): String? {
    if (reconnecting || currentRoom == null) return null
    return identityUid.takeIf(String::isNotBlank) ?: selfMember()?.uid?.takeIf(String::isNotBlank)
}

@Composable
internal fun MyIdentityDialog(uid: String?, onClose: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.my_identity)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.public_identity_uid))
                if (uid == null) {
                    Text(stringResource(R.string.identity_uid_unavailable))
                } else {
                    SelectionContainer { Text(uid) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = uid != null,
                onClick = { uid?.let { copyPublicText(context, R.string.public_identity_uid, it) } },
            ) { Text(stringResource(R.string.copy_identity_uid)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}
