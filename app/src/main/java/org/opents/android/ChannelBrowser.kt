package org.opents.android

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import uniffi.opents_core.Room
import uniffi.opents_core.RoomMember
import uniffi.opents_core.Snapshot

private sealed interface TreeEntry {
    val depth: Int
    val key: String
    data class Channel(val room: Room, override val depth: Int) : TreeEntry {
        override val key get() = "channel:${room.id}"
    }
    data class Member(val roomId: ULong, val member: RoomMember, override val depth: Int) : TreeEntry {
        override val key get() = "member:$roomId:${member.clientId}"
    }
}

private fun channelEntries(rooms: List<Pair<Room, Int>>, expanded: Set<ULong>): List<TreeEntry> = buildList {
    var closedDepth = Int.MAX_VALUE
    for ((room, depth) in rooms) {
        if (depth > closedDepth) continue
        add(TreeEntry.Channel(room, depth))
        if (room.id in expanded) {
            closedDepth = Int.MAX_VALUE
            for (member in room.memberDetails.sortedByDescending { it.isSelf }) {
                add(TreeEntry.Member(room.id, member, depth + 1))
            }
        } else closedDepth = depth
    }
}

internal enum class ChannelTreeAction(val label: Int) {
    EXPAND_ALL(R.string.tree_expand_all),
    COLLAPSE_ALL(R.string.tree_collapse_all),
    CREATE(R.string.create_channel),
}

@Composable
internal fun ChannelTreeMenu(reconnecting: Boolean, onAction: (ChannelTreeAction) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) {
            HomeIcon(R.drawable.ic_channel_tree_options, stringResource(R.string.tree_options))
        }
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            ChannelTreeAction.entries.forEach { action ->
                DropdownMenuItem(
                    text = { Text(stringResource(action.label)) },
                    enabled = action != ChannelTreeAction.CREATE || !reconnecting,
                    onClick = { menu = false; onAction(action) },
                )
            }
        }
    }
}

@Composable
internal fun ChannelBrowser(
    model: ConnectionModel,
    state: Snapshot,
    locateRequest: Int,
    sidebarConnections: (@Composable () -> Unit)?,
    treeAction: ChannelTreeAction?,
    onTreeActionHandled: () -> Unit,
    openChannel: (Room) -> Unit,
    joinChannel: (Room) -> Unit,
    copyChannelInvite: (Room) -> Unit,
    openMemberChat: (RoomMember) -> Unit,
    editNickname: (RoomMember) -> Unit,
    openMember: (RoomMember) -> Unit,
    createChannel: () -> Unit,
) {
    val ordered = remember(state.rooms) { orderedRooms(state.rooms) }
    val byId = remember(ordered) { ordered.associate { it.first.id to it.first } }
    val parents = remember(ordered) { ordered.map { it.first.parent }.toSet() }
    val current = state.currentChannel
    val server = state.serverKey ?: model.login.address
    val prefs = LocalContext.current.getSharedPreferences("channel_expansion", 0)
    var saved by remember(server) {
        mutableStateOf(prefs.getStringSet(server, emptySet()).orEmpty().mapNotNull { it.toULongOrNull() }.toSet())
    }
    var revealed by remember(server) { mutableStateOf(emptySet<ULong>()) }
    val expanded = saved + revealed
    val list = rememberLazyListState()
    val path = remember(byId, current) {
        buildSet {
            var node = byId[current]
            while (node != null && add(node.id)) node = byId[node.parent]
        }
    }
    fun save(ids: Set<ULong>) {
        saved = ids
        prefs.edit().putStringSet(server, ids.map { it.toString() }.toSet()).apply()
    }
    suspend fun locate() {
        revealed = revealed + path
        val index = channelEntries(ordered, saved + revealed).indexOfFirst { it.key == "channel:$current" }
        if (index >= 0) {
            val headerOffset = if (sidebarConnections != null && (index > 0 || locateRequest > 0)) 1 else 0
            list.scrollToItem(index + headerOffset)
        }
    }
    LaunchedEffect(server, current, path, locateRequest) { if (path.isNotEmpty()) locate() }
    val entries = remember(ordered, expanded) { channelEntries(ordered, expanded) }
    val compactIndent = LocalDensity.current.fontScale >= 1.3f
    fun handleTreeAction(action: ChannelTreeAction) {
        when (action) {
            ChannelTreeAction.EXPAND_ALL ->
                save(byId.values.filter { it.id in parents || it.memberDetails.isNotEmpty() }.map { it.id }.toSet())
            ChannelTreeAction.COLLAPSE_ALL -> {
                revealed = emptySet()
                save(emptySet())
            }
            ChannelTreeAction.CREATE -> if (!state.reconnecting) createChannel()
        }
    }
    LaunchedEffect(treeAction) {
        if (treeAction != null) {
            handleTreeAction(treeAction)
            onTreeActionHandled()
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        LazyColumn(state = list, contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 12.dp)) {
            if (sidebarConnections != null) item(key = "sidebar-heading") {
                Column {
                    sidebarConnections()
                    HorizontalDivider()
                }
            }
            items(entries, key = { it.key }) { entry ->
                val indent = if (compactIndent) (entry.depth.coerceAtMost(5) * 8).dp else (entry.depth.coerceAtMost(7) * 14).dp
                when (entry) {
                    is TreeEntry.Channel -> {
                        val room = entry.room
                        val active = room.id == current
                        var showMenu by remember(room.id) { mutableStateOf(false) }
                        val colors = MaterialTheme.colorScheme
                        val status = buildList {
                            if (active) add(stringResource(R.string.tree_joined))
                            if (room.passwordRequired) add(stringResource(R.string.tree_password_protected))
                            if ((room.subscribed || active) && room.members.isNotEmpty()) {
                                add(pluralStringResource(R.plurals.tree_member_count, room.members.size, room.members.size))
                            }
                        }.joinToString()
                        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                            .background(if (active) colors.secondaryContainer else Color.Transparent)
                            .padding(start = indent), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).combinedClickable(
                                onClickLabel = stringResource(R.string.open_channel_details), role = Role.Button,
                                onLongClickLabel = stringResource(R.string.channel_actions),
                                onLongClick = { showMenu = true },
                                onClick = { openChannel(room) },
                            ).heightIn(min = 48.dp)
                                .semantics { if (status.isNotEmpty()) stateDescription = status }
                                .padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                DropdownMenu(showMenu, onDismissRequest = { showMenu = false }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.tree_row_details)) },
                                        onClick = { showMenu = false; openChannel(room) })
                                    if (active) {
                                        if (!state.reconnecting && serverInviteUrl(model.login.address, room.id) != null) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.tree_copy_channel_invite)) },
                                                onClick = { showMenu = false; copyChannelInvite(room) },
                                            )
                                        }
                                    } else DropdownMenuItem(
                                        text = { Text(stringResource(R.string.tree_join_channel)) },
                                        enabled = !state.reconnecting,
                                        onClick = { showMenu = false; joinChannel(room) },
                                    )
                                }
                                TreeIcon(if (active) R.drawable.ic_voice_current_channel else R.drawable.ic_tree_channel,
                                    tint = if (active) colors.primary else colors.onSurfaceVariant)
                                Text(room.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                                if (room.iconId != 0u) ServerArtwork(model.artworkKey(room.iconId), 16.dp, null) { model.icon(room.iconId) }
                                if (room.passwordRequired) TreeIcon(R.drawable.ic_tree_lock, small = true)
                                if (room.subscribed || active) {
                                    if (room.members.isNotEmpty()) {
                                        TreeIcon(R.drawable.ic_tree_person, null, small = true)
                                        Text(room.members.size.toString(), Modifier.clearAndSetSemantics {},
                                            style = MaterialTheme.typography.labelMedium)
                                    }
                                } else Text("—", Modifier.clearAndSetSemantics {}, color = colors.onSurfaceVariant)
                            }
                            if (room.id in parents || room.memberDetails.isNotEmpty()) {
                                val open = room.id in expanded
                                IconButton(onClick = {
                                    if (open) {
                                        revealed = revealed - room.id
                                        save(saved - room.id)
                                    } else save(saved + room.id)
                                }) {
                                    Icon(painterResource(R.drawable.ic_home_expand),
                                        stringResource(if (open) R.string.tree_collapse else R.string.tree_expand, room.name),
                                        Modifier.size(20.dp).rotate(if (open) 0f else -90f))
                                }
                            } else Spacer(Modifier.width(20.dp))
                        }
                    }
                    is TreeEntry.Member -> TreeMemberRow(
                        model, entry.member, entry.roomId, state.audioGeneration, Modifier.padding(start = indent),
                        openMember, openMemberChat, editNickname,
                    )
                }
            }
        }
    }
}

@Composable
private fun TreeIcon(icon: Int, description: String? = null,
                     tint: Color = MaterialTheme.colorScheme.onSurfaceVariant, small: Boolean = false) {
    Icon(painterResource(icon), description, Modifier.size(if (small) 14.dp else 20.dp), tint = tint)
}

@Composable
private fun TreeMemberRow(
    model: ConnectionModel,
    member: RoomMember,
    roomId: ULong,
    generation: ULong,
    modifier: Modifier,
    open: (RoomMember) -> Unit,
    openChat: (RoomMember) -> Unit,
    editNickname: (RoomMember) -> Unit,
) {
    var speaking by remember(generation, member.clientId, member.databaseId) { mutableStateOf(false) }
    var locallyMuted by remember(generation, member.databaseId) { mutableStateOf(false) }
    val blocked = member.uid in model.blockedUids
    LaunchedEffect(generation, member.clientId, member.databaseId, blocked) {
        speaking = false
        while (true) {
            locallyMuted = !member.isSelf && model.speakerMix(member)?.muted == true
            speaking = !blocked && !locallyMuted && model.isSpeaking(member)
            delay(250)
        }
    }
    val quality = rememberMemberQuality(model, member, generation, roomId)
    val ready = model.snapshot?.let {
        it.currentChannel != null && !it.reconnecting && it.audioGeneration == generation
    } == true
    var showingQuality by remember(generation, member.clientId, member.databaseId, member.uid, ready) {
        mutableStateOf(false)
    }
    val heading = stringResource(R.string.member_quality_details, member.name)
    val ping = memberPing(quality)
    val loss = memberSummaryLoss(quality)
    val qualityDescription = loss?.let { stringResource(R.string.member_quality_summary_loss, ping, it) } ?: ping
    val density = LocalDensity.current
    val fontScale = density.fontScale
    val qualityStyle = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    val qualityPadding = 3.dp
    val measurer = rememberTextMeasurer()
    val reservedPing = memberPingLabel(9_999.0)
    val reservedPingWidth = with(density) {
        measurer.measure(reservedPing, style = qualityStyle, softWrap = false, maxLines = 1).size.width.toDp()
    }
    BoxWithConstraints(modifier.fillMaxWidth().padding(end = 4.dp)) {
        val stackedBadges = maxWidth < 340.dp || fontScale >= 1.3f
        val minimumQualityWidth = if (fontScale >= 1.3f) 88.dp else 72.dp
        val qualityWidth = maxOf(minimumQualityWidth, reservedPingWidth + qualityPadding * 2)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            var showMenu by remember(member.clientId, member.databaseId) { mutableStateOf(false) }
            Row(Modifier.weight(1f).heightIn(min = 48.dp).combinedClickable(
                onClickLabel = stringResource(R.string.open_member_details), role = Role.Button,
                onLongClickLabel = stringResource(R.string.member_actions),
                onLongClick = { showMenu = true },
                onClick = { open(member) },
            ).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DropdownMenu(showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.tree_row_details)) },
                        onClick = { showMenu = false; open(member) })
                    if (member.isSelf) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.change_nickname)) },
                            enabled = ready,
                            onClick = { showMenu = false; editNickname(member) },
                        )
                    } else if (!member.uid.isNullOrBlank()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.tree_send_private_message)) },
                            enabled = ready,
                            onClick = { showMenu = false; openChat(member) },
                        )
                    }
                }
                val status = treePresence(
                    isAway = member.awayMessage != null,
                    outputOff = if (member.isSelf) model.outputMuted else member.outputMuted || !member.outputEnabled,
                    microphoneOff = if (member.isSelf) {
                        model.microphoneMuted || !model.microphoneAvailable
                    } else {
                        member.microphoneMuted || !member.microphoneEnabled
                    },
                    speaking = speaking,
                )
                val friend = member.uid != null && member.uid in model.friends
                val contactIcon = when {
                    blocked -> R.drawable.ic_tree_blocked
                    friend -> R.drawable.ic_tree_friend
                    else -> null
                }
                val contactLabel = when {
                    blocked -> stringResource(R.string.tree_blocked)
                    friend -> stringResource(R.string.tree_friend)
                    else -> null
                }
                val icon = when (status) {
                    TreePresence.AWAY -> R.drawable.ic_tree_away
                    TreePresence.OUTPUT_OFF -> R.drawable.ic_voice_output_off
                    TreePresence.MICROPHONE_OFF -> R.drawable.ic_tree_mic_off
                    TreePresence.SPEAKING -> R.drawable.ic_tree_wave
                    TreePresence.IDLE -> R.drawable.ic_tree_person
                }
                val awayReason = treeAwayReason(member.awayMessage)
                val label = when (status) {
                    TreePresence.AWAY -> awayReason?.let {
                        stringResource(R.string.tree_away_with_reason, it)
                    } ?: stringResource(R.string.tree_away)
                    TreePresence.OUTPUT_OFF -> stringResource(R.string.tree_output_muted)
                    TreePresence.MICROPHONE_OFF -> stringResource(R.string.tree_mic_muted)
                    TreePresence.SPEAKING -> stringResource(R.string.speaking)
                    TreePresence.IDLE -> null
                }
                TreeIcon(icon, label,
                    tint = if (status == TreePresence.SPEAKING) Color(0xFF32A96B) else MaterialTheme.colorScheme.onSurfaceVariant)
                val badges: @Composable () -> Unit = {
                    TreeMemberBadges(member, contactIcon, contactLabel, locallyMuted)
                }
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(member.name, Modifier.weight(2f, fill = false),
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium)
                        if (member.iconId != 0u) {
                            ServerArtwork(model.artworkKey(member.iconId), 16.dp, null) { model.icon(member.iconId) }
                        }
                        if (member.isRecording) {
                            TreeIcon(R.drawable.ic_voice_record, stringResource(R.string.voice_recording_active),
                                tint = MaterialTheme.colorScheme.error, small = true)
                        }
                        if (awayReason != null) {
                            Text("[$awayReason]", Modifier.weight(1f, fill = false).clearAndSetSemantics { },
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (stackedBadges) badges()
                }
                if (!stackedBadges) badges()
            }
            TextButton(
                onClick = { showingQuality = true },
                enabled = ready,
                modifier = Modifier.width(qualityWidth).heightIn(min = 48.dp).semantics {
                    contentDescription = heading
                    stateDescription = qualityDescription
                },
                contentPadding = PaddingValues(horizontal = qualityPadding),
            ) {
                Column(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
                    Text(ping, Modifier.fillMaxWidth(), style = qualityStyle, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
                    if (loss != null) {
                        Text(loss, Modifier.fillMaxWidth(), style = qualityStyle, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
                    }
                }
            }
        }
    }
    if (showingQuality && ready) {
        AlertDialog(
            onDismissRequest = { showingQuality = false },
            title = { Text(heading) },
            text = { MemberQualityFields(member, quality, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = { showingQuality = false }) { Text(stringResource(R.string.close)) }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TreeMemberBadges(
    member: RoomMember, contactIcon: Int?, contactLabel: String?, locallyMuted: Boolean,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (contactIcon != null) TreeIcon(contactIcon, contactLabel, small = true)
        if (locallyMuted) TreeIcon(R.drawable.ic_voice_output_off, stringResource(R.string.tree_local_mute), small = true)
        val groups = member.serverGroups.filter { it.iconId != 0u }
        val channelGroup = member.channelGroup?.takeIf { it.iconId != 0u }
        val talkPowerLabel = when {
            member.talkPowerRequest != null -> R.string.tree_talk_requested
            member.talkPowerGranted -> R.string.tree_talk_granted
            else -> null
        }
        if (member.isSelf || groups.isNotEmpty() || channelGroup != null || talkPowerLabel != null || member.prioritySpeaker) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (member.isSelf) {
                    Text(stringResource(R.string.you), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                }
                if (groups.isNotEmpty()) {
                    GroupBadge("S", groups.map { it.name }, MaterialTheme.colorScheme.primary)
                }
                if (channelGroup != null) {
                    GroupBadge("C", listOf(channelGroup.name), MaterialTheme.colorScheme.tertiary)
                }
                if (talkPowerLabel != null) {
                    val icon = if (member.talkPowerRequest != null) R.drawable.ic_tree_request else R.drawable.ic_tree_mic_add
                    TreeIcon(icon, stringResource(talkPowerLabel), small = true)
                }
                if (member.prioritySpeaker) {
                    TreeIcon(R.drawable.ic_tree_priority_speaker, stringResource(R.string.tree_priority_speaker), small = true)
                }
            }
        }
    }
}

@Composable
private fun GroupBadge(letter: String, names: List<String>, tint: Color) {
    Text(letter, Modifier.clip(MaterialTheme.shapes.extraSmall).background(tint.copy(alpha = 0.13f))
        .semantics { stateDescription = names.joinToString() }.padding(horizontal = 4.dp),
        style = MaterialTheme.typography.labelSmall, color = tint)
}
private fun orderedRooms(rooms: List<Room>): List<Pair<Room, Int>> = buildList {
    val groups = rooms.groupBy { it.parent }
    val seen = mutableSetOf<ULong>()
    fun visit(parent: ULong, depth: Int) {
        val siblings = groups[parent].orEmpty()
        val successors = siblings.groupBy { it.predecessor }
        fun append(room: Room) {
            if (seen.add(room.id)) {
                add(room to depth)
                visit(room.id, depth + 1)
                successors[room.id].orEmpty().forEach(::append)
            }
        }
        successors[0uL].orEmpty().forEach(::append)
        siblings.forEach(::append)
    }
    visit(0uL, 0)
    rooms.filter { it.id !in seen }.forEach { add(it to 0) }
}
