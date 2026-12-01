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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import uniffi.opents_core.ChannelCapacity
import uniffi.opents_core.ChannelChange
import uniffi.opents_core.ChannelLifetime
import uniffi.opents_core.ManagedCodec
import uniffi.opents_core.Room
import uniffi.opents_core.Snapshot

enum class ChannelEditorAction(val label: Int) {
    CREATE(R.string.create_channel), EDIT(R.string.edit_channel),
    MOVE(R.string.move_channel), DELETE(R.string.delete_channel),
}

data class ChannelEditorTarget(val room: Room?, val action: ChannelEditorAction)

@Composable
fun ChannelEditor(model: ConnectionModel, state: Snapshot, target: ChannelEditorTarget, close: () -> Unit) {
    val room = target.room?.let { targetRoom -> state.rooms.firstOrNull { it.id == targetRoom.id } ?: targetRoom }
    val creating = target.action == ChannelEditorAction.CREATE
    val editing = target.action == ChannelEditorAction.EDIT
    var name by remember { mutableStateOf(if (editing) room?.name.orEmpty() else "") }
    var topic by remember { mutableStateOf(if (editing) room?.topic.orEmpty() else "") }
    var description by remember { mutableStateOf(if (editing) room?.description.orEmpty() else "") }
    var descriptionEdited by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var replacePassword by remember { mutableStateOf(false) }
    var lifetime by remember { mutableStateOf<ChannelLifetime?>(null) }
    var codec by remember { mutableStateOf<ManagedCodec?>(null) }
    var capacity by remember { mutableStateOf("") }
    var unlimited by remember { mutableStateOf(false) }
    var parent by remember { mutableStateOf(room?.parent ?: 0uL) }
    var predecessor by remember { mutableStateOf(room?.predecessor ?: 0uL) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val capacityChoice = when {
        unlimited -> ChannelCapacity.Unlimited
        capacity.isNotBlank() -> capacity.toUIntOrNull()?.let { ChannelCapacity.Limited(it) }
        else -> null
    }
    LaunchedEffect(room?.description) {
        if (editing && !descriptionEdited) description = room?.description.orEmpty()
    }
    LaunchedEffect(Unit) {
        if (editing && room != null && room.description == null) {
            model.changeChannel(ChannelChange.ReadDescription(room.id))
        }
    }

    fun change(): ChannelChange = when (target.action) {
        ChannelEditorAction.CREATE -> ChannelChange.Create(
            room?.id ?: 0uL, name.trim(), lifetime ?: ChannelLifetime.TEMPORARY, codec,
            password, topic, description, capacityChoice,
        )
        ChannelEditorAction.EDIT -> {
            val original = checkNotNull(room)
            ChannelChange.Edit(
                original.id, name.trim().takeUnless { it == original.name }, lifetime, codec,
                password.takeIf { replacePassword }, topic.takeUnless { it == original.topic.orEmpty() },
                description.takeIf { descriptionEdited }, capacityChoice,
            )
        }
        ChannelEditorAction.MOVE -> ChannelChange.Move(checkNotNull(room).id, parent, predecessor)
        ChannelEditorAction.DELETE -> ChannelChange.Delete(checkNotNull(room).id)
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(target.action.label)) },
        text = {
            Column(Modifier.heightIn(max = 450.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                error?.let { Text(it) }
                if (busy) LinearProgressIndicator()
                when {
                    creating || editing -> {
                        Field(stringResource(R.string.name), name) { name = it }
                        Field(stringResource(R.string.topic), topic) { topic = it }
                        OutlinedTextField(description, onValueChange = {
                            description = it
                            descriptionEdited = true
                        }, label = { Text(stringResource(R.string.description)) }, maxLines = 5)
                        if (editing) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(replacePassword, onCheckedChange = { replacePassword = it })
                                Text(stringResource(R.string.replace_password))
                            }
                        }
                        if (creating || replacePassword) {
                            Field(stringResource(R.string.channel_password), password, secret = true) { password = it }
                        }
                        val default = stringResource(if (editing) R.string.keep_existing else R.string.server_default)
                        Text(stringResource(R.string.channel_lifetime))
                        TextButton(onClick = {
                            lifetime = when (lifetime) {
                                null -> ChannelLifetime.TEMPORARY
                                ChannelLifetime.TEMPORARY -> ChannelLifetime.SEMI_PERMANENT
                                ChannelLifetime.SEMI_PERMANENT -> ChannelLifetime.PERMANENT
                                ChannelLifetime.PERMANENT -> null
                            }
                        }) {
                            Text(when (lifetime) {
                                null -> default
                                ChannelLifetime.TEMPORARY -> stringResource(R.string.temporary)
                                ChannelLifetime.SEMI_PERMANENT -> stringResource(R.string.semi_permanent)
                                ChannelLifetime.PERMANENT -> stringResource(R.string.permanent)
                            })
                        }
                        Text(stringResource(R.string.channel_codec))
                        TextButton(onClick = {
                            codec = when (codec) {
                                null -> ManagedCodec.VOICE
                                ManagedCodec.VOICE -> ManagedCodec.MUSIC
                                ManagedCodec.MUSIC -> null
                            }
                        }) {
                            Text(when (codec) {
                                null -> default
                                ManagedCodec.VOICE -> "Opus Voice"
                                ManagedCodec.MUSIC -> "Opus Music"
                            })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(unlimited, onCheckedChange = { unlimited = it })
                            Text(stringResource(R.string.unlimited_capacity))
                        }
                        if (!unlimited) Field(stringResource(R.string.capacity), capacity) {
                            if (it.all(Char::isDigit)) capacity = it
                        }
                    }
                    target.action == ChannelEditorAction.MOVE -> {
                        Text(stringResource(R.string.choose_parent))
                        TextButton(onClick = { parent = 0uL; predecessor = 0uL }) {
                            Text(markSelected(parent == 0uL, stringResource(R.string.top_level)))
                        }
                        state.rooms.filter { it.id != room?.id }.forEach { candidate ->
                            TextButton(onClick = { parent = candidate.id; predecessor = 0uL }) {
                                Text(markSelected(parent == candidate.id, candidate.name))
                            }
                        }
                        Text(stringResource(R.string.place_after))
                        TextButton(onClick = { predecessor = 0uL }) {
                            Text(markSelected(predecessor == 0uL, stringResource(R.string.move_first)))
                        }
                        state.rooms.filter { it.id != room?.id && it.parent == parent }.forEach { candidate ->
                            TextButton(onClick = { predecessor = candidate.id }) {
                                Text(markSelected(predecessor == candidate.id, candidate.name))
                            }
                        }
                    }
                    else -> Text(stringResource(R.string.delete_channel_prompt, room?.name.orEmpty()))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (!(creating || editing) || name.isNotBlank()) &&
                (unlimited || capacity.isBlank() || capacityChoice != null), onClick = {
                error = null
                busy = true
                scope.launch {
                    try {
                        error = model.changeChannel(change())
                        if (error == null) close()
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        error = failure.localizedMessage ?: "Channel change failed."
                    } finally {
                        busy = false
                    }
                }
            }) { Text(stringResource(if (target.action == ChannelEditorAction.DELETE) R.string.delete else R.string.save)) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = close) { Text(stringResource(R.string.cancel)) }
        },
    )
}

private fun markSelected(selected: Boolean, text: String) = if (selected) "✓ $text" else text
