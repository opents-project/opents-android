package org.opents.android

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import uniffi.opents_core.RoomMember
import uniffi.opents_core.Snapshot

@Composable
internal fun AwayReasonDialog(previousReason: String, onCancel: () -> Unit, onConfirm: (String) -> Unit) {
    var reason by rememberSaveable { mutableStateOf(previousReason) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.set_away)) },
        text = { Field(stringResource(R.string.away_reason_optional), reason) { reason = it } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
        confirmButton = { TextButton(onClick = { onConfirm(reason) }) { Text(stringResource(R.string.set_away)) } },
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
