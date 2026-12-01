package org.opents.android

import androidx.compose.ui.res.stringResource
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import uniffi.opents_core.RoomMember
import uniffi.opents_core.SpeakerMix
import uniffi.opents_core.SpeakerSpatialPosition

@Composable
fun MemberPlayback(model: ConnectionModel, member: RoomMember, onClose: () -> Unit) {
    val current = model.speakerMix(member) ?: SpeakerMix(1f, 0f, false)
    var mix by remember(member.databaseId) { mutableStateOf(current) }
    var position by remember(member.databaseId) { mutableStateOf(model.spatialPosition(member.databaseId)) }
    var quality by remember(member.databaseId) { mutableStateOf(model.memberQuality(member)) }
    var speaking by remember(member.databaseId) { mutableStateOf(false) }
    var writingComplaint by remember { mutableStateOf(false) }
    var removeAvatar by remember { mutableStateOf(false) }
    val chooseAvatar = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { source ->
        if (source != null) model.changeAvatar(source)
    }
    LaunchedEffect(member.clientId, member.databaseId) {
        while (true) {
            quality = model.memberQuality(member)
            speaking = model.isSpeaking(member)
            kotlinx.coroutines.delay(250)
        }
    }

    fun update(value: SpeakerMix) {
        mix = value
        model.setSpeakerMix(member, value)
    }

    fun reposition(value: SpeakerSpatialPosition?) {
        position = value
        model.setSpatialPosition(member.databaseId, value)
    }

    if (writingComplaint) {
        var reason by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { writingComplaint = false },
            title = { Text(stringResource(R.string.report_member, member.name)) },
            text = { Field(stringResource(R.string.reason), reason) { reason = it } },
            confirmButton = {
                TextButton(enabled = reason.isNotBlank(), onClick = {
                    model.submitComplaint(member, reason)
                    writingComplaint = false
                }) { Text(stringResource(R.string.send)) }
            },
            dismissButton = {
                TextButton(onClick = { writingComplaint = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(member.name) },
        text = {
            Column(Modifier.heightIn(max = 390.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ServerArtwork(model.avatarKey(member), 64.dp, member.name) { model.avatar(member) }
                    ServerArtwork(model.artworkKey(member.iconId), 20.dp, null) { model.icon(member.iconId) }
                }
                if (member.isSelf) {
                    TextButton(onClick = { chooseAvatar.launch(arrayOf("image/*")) }) {
                        Text(stringResource(R.string.choose_avatar))
                    }
                    if (member.avatarRevision?.isNotBlank() == true) {
                        TextButton(onClick = { removeAvatar = true }) { Text(stringResource(R.string.remove_avatar)) }
                    }
                }
                if (speaking) Text(stringResource(R.string.speaking))
                member.clientPlatform?.let { Text(it) }
                member.opentsVersion?.let { Text("OpenTS $it") }
                member.clientVersion?.let { Text("Client version: $it") }
                quality?.let {
                    Text("Ping: ${it.pingMs?.roundToInt() ?: "—"} ms")
                    Text("Jitter: ${it.deviationMs?.roundToInt() ?: "—"} ms")
                    val rx = it.incomingLoss?.let { loss -> (loss * 100).roundToInt() }
                    val tx = it.outgoingLoss?.let { loss -> (loss * 100).roundToInt() }
                    Text("Packet loss: ${rx ?: "—"}% in / ${tx ?: "—"}% out")
                    Text("Traffic: ${it.incomingBytesPerSecond ?: "—"} B/s in / ${it.outgoingBytesPerSecond ?: "—"} B/s out")
                }
                TextButton(onClick = { model.changeMemberTalkPower(member, priority = true, enabled = !member.prioritySpeaker) }) {
                    Text(stringResource(if (member.prioritySpeaker) R.string.clear_priority_speaker else R.string.set_priority_speaker))
                }
                if (!member.isSelf) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    TextButton(onClick = { writingComplaint = true }) {
                        Text(stringResource(R.string.report_member, member.name))
                    }
                    TextButton(onClick = { model.changeMemberTalkPower(member, priority = false, enabled = !member.talkPowerGranted) }) {
                        Text(stringResource(if (member.talkPowerGranted) R.string.revoke_talk_power else R.string.grant_talk_power))
                    }
                    Text("Volume: ${(100 * mix.gain).roundToInt()}%")
                    Slider(value = mix.gain, valueRange = 0f..2f, onValueChange = { update(mix.copy(gain = it)) })
                    Text(stringResource(R.string.balance))
                    Slider(value = mix.pan, valueRange = -1f..1f, onValueChange = { update(mix.copy(pan = it)) })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = mix.muted, onCheckedChange = { update(mix.copy(muted = it)) })
                        Text(stringResource(R.string.mute_member), Modifier.padding(start = 12.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = position != null, onCheckedChange = {
                            reposition(if (it) SpeakerSpatialPosition(0f, 0f, 1f) else null)
                        })
                        Text(stringResource(R.string.spatial_audio), Modifier.padding(start = 12.dp))
                    }
                    position?.let { spatial ->
                        Text(stringResource(R.string.azimuth, spatial.azimuth.roundToInt()))
                        Slider(spatial.azimuth, onValueChange = { reposition(spatial.copy(azimuth = it)) },
                            valueRange = -180f..180f)
                        Text(stringResource(R.string.elevation, spatial.elevation.roundToInt()))
                        Slider(spatial.elevation, onValueChange = { reposition(spatial.copy(elevation = it)) },
                            valueRange = -45f..45f)
                        Text(stringResource(R.string.distance, spatial.distance))
                        Slider(spatial.distance, onValueChange = { reposition(spatial.copy(distance = it)) },
                            valueRange = 1f..8f)
                    }
                    TextButton(onClick = { update(SpeakerMix(1f, 0f, false)); reposition(null) }) { Text(stringResource(R.string.reset_playback)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
    if (removeAvatar) AlertDialog(
        onDismissRequest = { removeAvatar = false },
        title = { Text(stringResource(R.string.remove_avatar)) },
        confirmButton = {
            TextButton(onClick = {
                model.changeAvatar(null)
                removeAvatar = false
            }) { Text(stringResource(R.string.remove)) }
        },
        dismissButton = {
            TextButton(onClick = { removeAvatar = false }) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
fun ContactsDialog(model: ConnectionModel, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.contacts)) },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                if (model.friends.isEmpty() && model.blockedUids.isEmpty()) Text(stringResource(R.string.empty_contacts))
                model.friends.forEach { (uid, name) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f))
                        TextButton(onClick = { model.toggleFriend(uid, name) }) { Text(stringResource(R.string.remove)) }
                    }
                }
                model.blockedUids.forEach { uid ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(model.friends[uid] ?: uid, Modifier.weight(1f))
                        TextButton(onClick = { model.toggleBlocked(uid) }) { Text(stringResource(R.string.unblock)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
    )
}
