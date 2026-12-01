package org.opents.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import uniffi.opents_core.TemporaryServerPassword
import java.text.DateFormat
import java.util.Date

@Composable
fun TemporaryPasswords(model: ConnectionModel, currentChannel: ULong?, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(emptyList<TemporaryServerPassword>()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var revoke by remember { mutableStateOf<TemporaryServerPassword?>(null) }
    var password by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("30") }
    var restrictToChannel by remember { mutableStateOf(false) }
    var channelPassword by remember { mutableStateOf("") }
    val duration = minutes.toUIntOrNull()?.takeIf { it in 1u..(UInt.MAX_VALUE / 60u) }?.times(60u)

    suspend fun refresh() {
        val result = model.listTemporaryPasswords()
        status = result.error
        if (result.error == null) entries = result.passwords
    }

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                block()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                status = failure.localizedMessage ?: "Temporary password operation failed."
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { run { refresh() } }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.temporary_passwords)) },
        text = {
            Column(Modifier.heightIn(max = 450.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) LinearProgressIndicator()
                status?.let { Text(it) }
                if (creating) {
                    Field(stringResource(R.string.server_password), password, secret = true) { password = it }
                    Field(stringResource(R.string.description), description) { description = it }
                    Field(stringResource(R.string.validity_minutes), minutes) { minutes = it }
                    if (currentChannel != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(restrictToChannel, onCheckedChange = { restrictToChannel = it })
                            Text(stringResource(R.string.restrict_current_channel))
                        }
                        if (restrictToChannel) Field(stringResource(R.string.channel_password), channelPassword, secret = true) {
                            channelPassword = it
                        }
                    }
                } else {
                    Row {
                        TextButton(enabled = !busy, onClick = { run { refresh() } }) {
                            Text(stringResource(R.string.refresh))
                        }
                        TextButton(enabled = !busy, onClick = { creating = true }) {
                            Text(stringResource(R.string.create_password))
                        }
                    }
                    if (entries.isEmpty() && !busy && status == null) Text(stringResource(R.string.no_temporary_passwords))
                    entries.forEach { entry ->
                        Text(entry.description.ifBlank { stringResource(R.string.temporary_password) })
                        Text(DateFormat.getDateTimeInstance().format(Date(entry.expiresAt * 1000)))
                        TextButton(enabled = !busy, onClick = { revoke = entry }) {
                            Text(stringResource(R.string.revoke_password))
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (creating) {
                TextButton(enabled = !busy && password.isNotBlank() && duration != null, onClick = {
                    run {
                        status = model.changeTemporaryPassword(password, description, checkNotNull(duration),
                            if (restrictToChannel) currentChannel ?: 0uL else 0uL, channelPassword)
                        if (status == null) {
                            creating = false
                            password = ""
                            channelPassword = ""
                            refresh()
                        }
                    }
                }) { Text(stringResource(R.string.save)) }
            } else TextButton(onClick = close) { Text(stringResource(R.string.close)) }
        },
        dismissButton = {
            if (creating) TextButton(enabled = !busy, onClick = { creating = false }) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
    revoke?.let { entry ->
        AlertDialog(
            onDismissRequest = { revoke = null },
            title = { Text(stringResource(R.string.revoke_password)) },
            text = { Text(entry.description.ifBlank { stringResource(R.string.temporary_password) }) },
            confirmButton = {
                TextButton(onClick = {
                    revoke = null
                    run {
                        status = model.changeTemporaryPassword(entry.password)
                        if (status == null) refresh()
                    }
                }) { Text(stringResource(R.string.revoke_password)) }
            },
            dismissButton = { TextButton(onClick = { revoke = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
