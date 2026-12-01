package org.opents.android

import androidx.compose.ui.res.stringResource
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

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(member.name) },
        text = {
            Column(Modifier.heightIn(max = 390.dp).verticalScroll(rememberScrollState())) {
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
                if (!member.isSelf) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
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
