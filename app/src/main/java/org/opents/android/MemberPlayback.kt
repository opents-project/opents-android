package org.opents.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import uniffi.opents_core.GroupKind
import uniffi.opents_core.RoomMember
import uniffi.opents_core.SpeakerMix
import uniffi.opents_core.SpeakerSpatialPosition

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemberPlayback(
    model: ConnectionModel,
    member: RoomMember,
    inline: Boolean = false,
    onChat: ((RoomMember) -> Unit)? = null,
    onWriteOffline: (OfflineMessageRecipient) -> Unit,
    onClose: () -> Unit,
) {
    val connection = model.snapshot
    val generation = remember(model, member.clientId, member.databaseId, member.uid) { connection?.audioGeneration }
    val canAct = connection?.reconnecting == false && connection.audioGeneration == generation &&
        connection.currentChannel != null
    fun currentMember(requireCurrentChannel: Boolean = false): RoomMember? {
        val snapshot = model.snapshot ?: return null
        if (!canAct || snapshot.reconnecting || snapshot.audioGeneration != generation ||
            snapshot.currentChannel == null) return null
        return snapshot.rooms.asSequence()
            .filter { !requireCurrentChannel || it.id == snapshot.currentChannel }
            .flatMap { it.memberDetails.asSequence() }
            .firstOrNull { it.clientId == member.clientId && it.databaseId == member.databaseId && it.uid == member.uid }
    }

    val current = model.speakerMix(member) ?: SpeakerMix(1f, 0f, false)
    var mix by remember(generation, member.databaseId) { mutableStateOf(current) }
    var position by remember(generation, member.databaseId) { mutableStateOf(model.spatialPosition(member.databaseId)) }
    val quality = rememberMemberQuality(model, member, generation)
    var speaking by remember(generation, member.databaseId) { mutableStateOf(false) }
    var writingComplaint by remember { mutableStateOf(false) }
    var assigningGroups by remember { mutableStateOf<Pair<GroupKind, MemberGroupTarget>?>(null) }
    var showPoke by remember { mutableStateOf(false) }
    var removeAvatar by remember { mutableStateOf(false) }
    val chooseAvatar = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { source ->
        if (source != null && currentMember()?.isSelf == true) model.changeAvatar(source)
    }
    LaunchedEffect(canAct, member.clientId, member.databaseId, member.uid) {
        if (!canAct) {
            onClose()
            return@LaunchedEffect
        }
        currentMember()?.let { model.requestMemberDetails(it, generation) }
        while (true) {
            val latest = currentMember()
            speaking = latest?.let(model::isSpeaking) == true
            delay(250)
        }
    }

    fun update(value: SpeakerMix) {
        val latest = currentMember() ?: return
        mix = value
        model.setSpeakerMix(latest, value)
    }

    fun reposition(value: SpeakerSpatialPosition?) {
        val latest = currentMember() ?: return
        position = value
        model.setSpatialPosition(latest.databaseId, value)
    }

    val uid = member.uid
    val sameChannel = uid != null && member.databaseId != 0uL && currentMember(requireCurrentChannel = true) != null
    val targetChannel = connection?.currentChannel?.takeIf { sameChannel }
    val actor = connection?.rooms?.firstOrNull { it.id == targetChannel }?.memberDetails?.firstOrNull { it.isSelf }
    val priorityPermissionKeys = arrayOf(
        model, generation, targetChannel, connection?.identityUid, member.clientId, member.databaseId, uid,
        actor?.clientId, actor?.serverGroups, actor?.channelGroup, actor?.inheritedChannelGroupFrom,
        member.serverGroups, member.channelGroup, member.inheritedChannelGroupFrom,
    )
    var canChangePriority by remember(*priorityPermissionKeys) { mutableStateOf(false) }
    LaunchedEffect(*priorityPermissionKeys) {
        if (generation == null || targetChannel == null || actor == null) return@LaunchedEffect
        while (true) {
            canChangePriority = false
            canChangePriority = model.canChangePrioritySpeaker(member, targetChannel, generation)
            delay(30_000)
        }
    }
    val memberRoom = connection?.rooms?.firstOrNull { room ->
        room.memberDetails.any { it.clientId == member.clientId && it.databaseId == member.databaseId && it.uid == uid }
    }
    val currentActor = connection?.rooms?.firstOrNull { it.id == connection.currentChannel }
        ?.memberDetails?.firstOrNull { it.isSelf }
    val assignmentKeys = arrayOf(
        model, canAct, generation, connection?.identityUid, connection?.currentChannel, memberRoom?.id,
        member.clientId, member.databaseId, uid, member.serverGroups, member.channelGroup,
        member.inheritedChannelGroupFrom, currentActor?.serverGroups, currentActor?.channelGroup,
        currentActor?.inheritedChannelGroupFrom, connection?.channelGroups,
    )
    var canAssignServerGroups by remember(*assignmentKeys) { mutableStateOf(false) }
    var canAssignChannelGroup by remember(*assignmentKeys) { mutableStateOf(false) }
    var openingGroupPicker by remember(*assignmentKeys) { mutableStateOf(false) }
    val groupPickerScope = rememberCoroutineScope()
    LaunchedEffect(*assignmentKeys, assigningGroups == null) {
        if (!canAct || assigningGroups != null) return@LaunchedEffect
        val target = model.memberGroupTarget(member) ?: return@LaunchedEffect
        while (true) {
            canAssignServerGroups = false
            canAssignChannelGroup = false
            canAssignServerGroups = model.memberGroupAssignmentOptions(GroupKind.SERVER, target).isNotEmpty()
            canAssignChannelGroup = model.memberGroupAssignmentOptions(GroupKind.CHANNEL, target).isNotEmpty()
            delay(30_000)
        }
    }
    fun openGroupPicker(kind: GroupKind) {
        if (openingGroupPicker) return
        val target = model.memberGroupTarget(member) ?: return
        openingGroupPicker = true
        groupPickerScope.launch {
            val allowed = model.memberGroupAssignmentOptions(kind, target).isNotEmpty()
            if (allowed) {
                assigningGroups = kind to target
            } else if (kind == GroupKind.SERVER) {
                canAssignServerGroups = false
            } else {
                canAssignChannelGroup = false
            }
            openingGroupPicker = false
        }
    }
    ServerDetails(inline, stringResource(R.string.member_details_pane, member.name), onClose) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    modifier = Modifier.size(56.dp).clearAndSetSemantics { },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Box(Modifier.clip(CircleShape), contentAlignment = Alignment.Center) {
                        Text(member.name.take(1).uppercase(), style = MaterialTheme.typography.titleLarge)
                        ServerArtwork(model.avatarKey(member), 56.dp, null) { model.avatar(member) }
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(member.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    member.awayMessage?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                }
                ServerArtwork(model.artworkKey(member.iconId), 20.dp, null) { model.icon(member.iconId) }
                TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
            }

            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            ) {
                if (!member.isSelf && !uid.isNullOrBlank()) {
                    if (onChat != null) {
                        FilledTonalButton(enabled = canAct, onClick = { currentMember()?.let(onChat) }) {
                            Text(stringResource(R.string.member_direct_chat))
                        }
                    }
                    TextButton(enabled = canAct, onClick = {
                        val latest = currentMember()
                        val latestUid = latest?.uid
                        val snapshot = model.snapshot
                        if (latest != null && !latest.isSelf && !latestUid.isNullOrBlank() &&
                            latest.name.isNotBlank() && snapshot != null) {
                            onWriteOffline(OfflineMessageRecipient(
                                uid = latestUid,
                                name = latest.name,
                                serverKey = snapshot.serverKey,
                                identityUid = snapshot.identityUid,
                            ))
                        }
                    }) { Text(stringResource(R.string.write_offline_message)) }
                }
                MemberSection(R.string.status)
                val status = buildList {
                    if (speaking) add(stringResource(R.string.speaking))
                    if (member.isRecording) add(stringResource(R.string.voice_recording_active))
                    if (member.prioritySpeaker) add(stringResource(R.string.tree_priority_speaker))
                    val request = member.talkPowerRequest
                    if (request != null) {
                        add(stringResource(R.string.tree_talk_requested))
                        if (request.isNotBlank()) add(request)
                    } else if (member.talkPowerGranted) {
                        add(stringResource(R.string.tree_talk_granted))
                    }
                }
                if (status.isNotEmpty()) Text(status.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                memberVersionLabel(member.opentsVersion, member.clientVersion)?.let {
                    MemberValue(R.string.member_client_version, it)
                }
                memberPlatformLabel(member.clientPlatform)?.let {
                    MemberValue(R.string.member_platform, it)
                }
                if (quality != null) MemberQualityFields(member, quality)
                if (status.isEmpty() && quality == null) {
                    Text(stringResource(R.string.member_connected), style = MaterialTheme.typography.bodySmall)
                }

                memberRoom?.let { Text(stringResource(R.string.member_in_channel, it.name)) }
                if (member.serverGroups.isNotEmpty()) {
                    Text(stringResource(R.string.member_server_groups, member.serverGroups.joinToString { it.name }))
                }
                member.channelGroup?.let { Text(stringResource(R.string.member_channel_group, it.name)) }
                if (!member.isSelf) {
                    MemberSection(R.string.member_playback)
                    MemberSlider(stringResource(R.string.member_volume, (100 * mix.gain).roundToInt()),
                        mix.gain, 0f..2f, canAct) { update(mix.copy(gain = it)) }
                    MemberSlider(stringResource(R.string.balance), mix.pan, -1f..1f, canAct) { update(mix.copy(pan = it)) }
                    MemberToggle(R.string.mute_member, mix.muted, canAct) { update(mix.copy(muted = it)) }
                    MemberToggle(R.string.spatial_audio, position != null, canAct) {
                        reposition(if (it) SpeakerSpatialPosition(0f, 0f, 1f) else null)
                    }
                    position?.let { spatial ->
                        MemberSlider(stringResource(R.string.azimuth, spatial.azimuth.roundToInt()),
                            spatial.azimuth, -180f..180f, canAct) { reposition(spatial.copy(azimuth = it)) }
                        MemberSlider(stringResource(R.string.elevation, spatial.elevation.roundToInt()),
                            spatial.elevation, -45f..45f, canAct) { reposition(spatial.copy(elevation = it)) }
                        MemberSlider(stringResource(R.string.distance, spatial.distance),
                            spatial.distance, 1f..8f, canAct) { reposition(spatial.copy(distance = it)) }
                    }
                    TextButton(enabled = canAct, onClick = {
                        update(SpeakerMix(1f, 0f, false))
                        reposition(null)
                    }) { Text(stringResource(R.string.reset_playback)) }
                }

                MemberSection(R.string.member_actions)
                if (member.isSelf) {
                    TextButton(enabled = canAct, onClick = {
                        if (currentMember()?.isSelf == true) chooseAvatar.launch(arrayOf("image/*"))
                    }) { Text(stringResource(R.string.choose_avatar)) }
                    if (member.avatarRevision?.isNotBlank() == true) {
                        TextButton(enabled = canAct, onClick = { removeAvatar = true }) { Text(stringResource(R.string.remove_avatar)) }
                    }
                } else if (uid != null) {
                    TextButton(enabled = canAct, onClick = {
                        if (connection != null && currentMember() != null) {
                            model.toggleWhisperTarget(connection, null, uid)
                            onClose()
                        }
                    }) {
                        Text(stringResource(if (uid in model.whisperMembers) R.string.remove_whisper_target else R.string.whisper))
                    }
                    TextButton(enabled = canAct, onClick = { showPoke = true }) {
                        Text(stringResource(R.string.poke))
                    }
                    TextButton(enabled = canAct, onClick = {
                        currentMember()?.let { model.toggleFriend(uid, it.name) }
                    }) {
                        Text(stringResource(if (uid in model.friends) R.string.remove_contact else R.string.add_contact))
                    }
                    TextButton(enabled = canAct, onClick = {
                        if (currentMember() != null) model.toggleBlocked(uid)
                    }) { Text(stringResource(if (uid in model.blockedUids) R.string.unblock else R.string.block)) }
                }
                if (canAssignServerGroups) {
                    TextButton(enabled = !openingGroupPicker, onClick = { openGroupPicker(GroupKind.SERVER) }) {
                        Text(stringResource(R.string.member_assign_server_groups))
                    }
                }
                if (canAssignChannelGroup) {
                    TextButton(enabled = !openingGroupPicker, onClick = { openGroupPicker(GroupKind.CHANNEL) }) {
                        Text(stringResource(R.string.member_assign_channel_group))
                    }
                }
                if (canChangePriority) {
                    TextButton(onClick = {
                        currentMember(requireCurrentChannel = true)?.let {
                            model.changeMemberTalkPower(it, priority = true, enabled = !it.prioritySpeaker)
                        }
                    }) {
                        Text(stringResource(if (member.prioritySpeaker) R.string.clear_priority_speaker else R.string.set_priority_speaker))
                    }
                }
                if (!member.isSelf) {
                    TextButton(enabled = sameChannel, onClick = {
                        currentMember(requireCurrentChannel = true)?.let {
                            model.changeMemberTalkPower(it, priority = false, enabled = !it.talkPowerGranted)
                        }
                    }) {
                        Text(stringResource(if (member.talkPowerGranted) R.string.revoke_talk_power else R.string.grant_talk_power))
                    }
                    TextButton(enabled = canAct && member.databaseId != 0uL, onClick = { writingComplaint = true }) {
                        Text(stringResource(R.string.report_member, member.name))
                    }
                }
            }
        }
    }

    assigningGroups?.let { (kind, target) ->
        MemberGroupAssignmentDialog(model, kind, target) { assigningGroups = null }
    }

    if (showPoke) {
        var message by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPoke = false },
            title = { Text(stringResource(R.string.poke_member_title, member.name)) },
            text = { Field(stringResource(R.string.message), message) { message = it } },
            confirmButton = {
                TextButton(enabled = canAct, onClick = {
                    val latest = currentMember()
                    latest?.uid?.let { model.sendPoke(latest.clientId, it, message) }
                    showPoke = false
                }) { Text(stringResource(R.string.send)) }
            },
            dismissButton = {
                TextButton(onClick = { showPoke = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (writingComplaint) {
        var reason by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { writingComplaint = false },
            title = { Text(stringResource(R.string.report_member, member.name)) },
            text = { Field(stringResource(R.string.reason), reason) { reason = it } },
            confirmButton = {
                TextButton(enabled = canAct && reason.isNotBlank(), onClick = {
                    currentMember()?.let { model.submitComplaint(it, reason) }
                    writingComplaint = false
                }) { Text(stringResource(R.string.send)) }
            },
            dismissButton = {
                TextButton(onClick = { writingComplaint = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (removeAvatar) AlertDialog(
        onDismissRequest = { removeAvatar = false },
        title = { Text(stringResource(R.string.remove_avatar)) },
        confirmButton = {
            TextButton(enabled = canAct, onClick = {
                if (currentMember()?.isSelf == true) model.changeAvatar(null)
                removeAvatar = false
            }) { Text(stringResource(R.string.remove)) }
        },
        dismissButton = {
            TextButton(onClick = { removeAvatar = false }) { Text(stringResource(R.string.cancel)) }
        },
    )
}

internal fun memberVersionLabel(openTsVersion: String?, clientVersion: String?): String? =
    openTsVersion?.takeIf { it.isNotBlank() }?.let { "OpenTS $it" } ?: clientVersion?.takeIf { it.isNotBlank() }

internal fun memberPlatformLabel(platform: String?): String? = when {
    platform.isNullOrBlank() -> null
    platform == "OS X" -> "macOS"
    else -> platform
}

@Composable
private fun MemberValue(label: Int, value: String) {
    if (LocalDensity.current.fontScale >= 1.3f) {
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 4.dp)) {
            Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(label), modifier = Modifier.weight(0.38f), style = MaterialTheme.typography.bodyMedium)
        Text(value, modifier = Modifier.weight(0.62f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
    }
}

@Composable
private fun MemberSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, enabled: Boolean, update: (Float) -> Unit) {
    Text(label, Modifier.clearAndSetSemantics {})
    Slider(value, onValueChange = update, modifier = Modifier.semantics { contentDescription = label },
        enabled = enabled, valueRange = range)
}

@Composable
private fun MemberToggle(label: Int, checked: Boolean, enabled: Boolean, update: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = update),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
private fun MemberSection(label: Int) {
    HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 10.dp))
    Text(
        stringResource(label),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(bottom = 4.dp).semantics { heading() },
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
