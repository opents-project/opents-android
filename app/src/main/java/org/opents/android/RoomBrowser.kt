package org.opents.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalFocusManager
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import uniffi.opents_core.Room
import uniffi.opents_core.RoomMember
import uniffi.opents_core.Snapshot

internal sealed interface TreeEntry {
    val depth: Int
    val key: String
    data class RoomItem(val room: Room, override val depth: Int) : TreeEntry {
        override val key get() = "room:${room.id}"
    }
    data class Member(val roomId: ULong, val member: RoomMember, override val depth: Int) : TreeEntry {
        override val key get() = "member:$roomId:${member.clientId}"
    }
}

internal fun roomEntries(rooms: List<Pair<Room, Int>>, expanded: Set<ULong>): List<TreeEntry> = buildList {
    var closedDepth = Int.MAX_VALUE
    for ((room, depth) in rooms) {
        if (depth > closedDepth) continue
        add(TreeEntry.RoomItem(room, depth))
        if (room.id in expanded) {
            closedDepth = Int.MAX_VALUE
            // Stable self-first order without sorting a copy of each member list.
            for (member in room.memberDetails) {
                if (member.isSelf) add(TreeEntry.Member(room.id, member, depth + 1))
            }
            for (member in room.memberDetails) {
                if (!member.isSelf) add(TreeEntry.Member(room.id, member, depth + 1))
            }
        } else closedDepth = depth
    }
}

internal data class TreeMatch(val room: Room, val member: RoomMember? = null) {
    val key get() = if (member == null) "room:${room.id}" else "member:${room.id}:${member.clientId}"
}

// Keep normalized text only. Results must always reference the latest snapshot.
internal class RoomSearchNames {
    private val forms = HashMap<String, String>()

    operator fun get(name: String): String = forms[name] ?: name.searchForm().also {
        if (forms.size < 4096) forms[name] = it
    }
}

internal fun searchRooms(
    rooms: List<Room>,
    query: String,
    names: RoomSearchNames = RoomSearchNames(),
): List<TreeMatch> {
    val term = query.trim().searchForm()
    if (term.isEmpty()) return emptyList()
    return buildList {
        for (room in rooms) {
            if (term in names[room.name]) add(TreeMatch(room))
            for (member in room.memberDetails) {
                if (term in names[member.name]) add(TreeMatch(room, member))
            }
        }
    }
}

private enum class RoomTreeAction(val label: Int, val icon: Int) {
    LOCATE(R.string.tree_locate, R.drawable.ic_voice_current_room),
    EXPAND_ALL(R.string.tree_expand_all, R.drawable.ic_home_expand),
    COLLAPSE_ALL(R.string.tree_collapse_all, R.drawable.ic_menu_collapse),
    CREATE(R.string.create_room, R.drawable.ic_home_add),
}

@Composable
private fun RoomTreeMenu(state: Snapshot, onAction: (RoomTreeAction) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) {
            HomeIcon(R.drawable.ic_room_tree_options, stringResource(R.string.tree_options))
        }
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            RoomTreeAction.entries.forEach { action ->
                DropdownMenuItem(
                    text = { Text(stringResource(action.label)) },
                    leadingIcon = { HomeIcon(action.icon) },
                    enabled = when (action) {
                        RoomTreeAction.LOCATE -> state.currentRoom != null
                        RoomTreeAction.CREATE -> state.currentRoom != null && !state.reconnecting
                        else -> true
                    },
                    onClick = { menu = false; onAction(action) },
                )
            }
        }
    }
}

@Composable
internal fun RoomBrowser(
    model: ConnectionModel,
    state: Snapshot,
    locateRequest: Int,
    sidebarConnections: (@Composable () -> Unit)?,
    locateRoom: () -> Unit,
    openRoom: (Room) -> Unit,
    joinRoom: (Room) -> Unit,
    copyRoomInvite: (Room) -> Unit,
    openMemberChat: (RoomMember) -> Unit,
    editNickname: (RoomMember) -> Unit,
    openMember: (RoomMember) -> Unit,
    createRoom: () -> Unit,
) {
    val ordered = remember(state.rooms) { orderedRooms(state.rooms) }
    val byId = remember(ordered) { ordered.associate { it.first.id to it.first } }
    val parents = remember(ordered) { ordered.map { it.first.parent }.toSet() }
    val current = state.currentRoom
    val server = state.serverKey ?: model.login.address
    val prefs = LocalContext.current.getSharedPreferences("channel_expansion", 0)
    var saved by remember(server) {
        mutableStateOf(RoomExpansion.decode(prefs.getStringSet(server, null)))
    }
    val focus = LocalFocusManager.current
    var query by rememberSaveable(server, locateRequest) { mutableStateOf("") }
    var locatedKey by rememberSaveable(server, query, locateRequest) { mutableStateOf<String?>(null) }
    val matches = if (query.isBlank()) emptyList() else {
        val names = remember(server) { RoomSearchNames() }
        val rooms = remember(ordered) { ordered.map { it.first } }
        remember(rooms, query, names) { searchRooms(rooms, query, names) }
    }
    val located = locatedKey?.let { key -> matches.firstOrNull { it.key == key } }
    val path = remember(byId, current) { roomPath(byId, current) }
    var revealed by remember(server, current, path, locateRequest) { mutableStateOf(path) }
    val searchPath = roomPath(byId, located?.room?.id)
    val expanded = remember(saved, byId.keys, revealed, searchPath) {
        saved.expanded(byId.keys) + revealed + searchPath
    }
    val list = rememberLazyListState()
    val locatedList = rememberLazyListState()
    fun clearSearch() {
        query = ""
        locatedKey = null
        focus.clearFocus()
    }
    BackHandler(enabled = query.isNotEmpty()) { clearSearch() }
    fun save(value: RoomExpansion) {
        saved = value
        prefs.edit().putStringSet(server, value.encode()).apply()
    }
    val entries = remember(ordered, expanded) { roomEntries(ordered, expanded) }
    LaunchedEffect(server, current, path, locateRequest) {
        val index = entries.indexOfFirst { it.key == "room:$current" }
        if (index >= 0) {
            val headerOffset = if (sidebarConnections != null && (index > 0 || locateRequest > 0)) 1 else 0
            list.scrollToItem(index + headerOffset)
        }
    }
    val resultIndex = if (located == null) -1 else entries.indexOfFirst { it.key == located.key }
    LaunchedEffect(locatedKey, resultIndex) {
        if (resultIndex >= 0) locatedList.scrollToItem(resultIndex + if (sidebarConnections == null) 0 else 1)
    }
    val compactIndent = LocalDensity.current.fontScale >= 1.3f
    fun handleTreeAction(action: RoomTreeAction) {
        when (action) {
            RoomTreeAction.LOCATE -> locateRoom()
            RoomTreeAction.EXPAND_ALL, RoomTreeAction.COLLAPSE_ALL -> {
                revealed = emptySet()
                save(RoomExpansion(defaultOpen = action == RoomTreeAction.EXPAND_ALL))
            }
            RoomTreeAction.CREATE -> if (!state.reconnecting) createRoom()
        }
    }
    var searchFocused by remember { mutableStateOf(false) }
    val pinned = searchFocused || query.isNotEmpty()
    var collapsed by remember(server, locateRequest, pinned) { mutableStateOf(false) }
    val threshold = with(LocalDensity.current) { 16.dp.toPx() }
    val searchScroll = remember(list, threshold, pinned, server, locateRequest) {
        object : NestedScrollConnection {
            private var travel = 0f

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (pinned || source != NestedScrollSource.UserInput) return Offset.Zero
                // Observe only the room list. Never consume motion or follow programmatic jumps.
                travel = if (collapsed) {
                    (travel + available.y).coerceAtLeast(0f)
                } else if (list.canScrollForward) {
                    (travel + available.y).coerceAtMost(0f)
                } else 0f
                if (travel <= -threshold || travel >= threshold) {
                    collapsed = travel < 0f
                    travel = 0f
                }
                return Offset.Zero
            }
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        AnimatedVisibility(
            visible = !collapsed,
            enter = expandVertically(expandFrom = Alignment.Top),
            exit = shrinkVertically(shrinkTowards = Alignment.Top),
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it; locatedKey = null },
                    modifier = Modifier.weight(1f).onFocusChanged { searchFocused = it.isFocused },
                    shape = MaterialTheme.shapes.extraLarge,
                    placeholder = { Text(stringResource(R.string.tree_search), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null) },
                    trailingIcon = if (query.isEmpty()) null else {
                        { IconButton(onClick = ::clearSearch) { Icon(painterResource(R.drawable.ic_search_clear), stringResource(R.string.tree_search_clear)) } }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                )
                RoomTreeMenu(state) {
                    clearSearch()
                    handleTreeAction(it)
                }
            }
        }
        if (query.isNotBlank() && located == null) {
            LazyColumn(Modifier.fillMaxSize()) {
                if (matches.isEmpty()) item {
                    EmptyRoomTree(R.drawable.ic_chat_search, R.string.tree_search_empty)
                }
                items(matches, key = { it.key }) { result ->
                    ListItem(
                        headlineContent = { Text(result.member?.name ?: result.room.name) },
                        supportingContent = result.member?.let { { Text(result.room.name) } },
                        leadingContent = { TreeIcon(if (result.member == null) R.drawable.ic_tree_room else R.drawable.ic_tree_person) },
                        modifier = Modifier.clickable {
                            focus.clearFocus()
                            locatedKey = result.key
                        },
                    )
                }
            }
            return@Column
        }
        LazyColumn(
            modifier = Modifier.nestedScroll(searchScroll),
            state = if (located == null) list else locatedList,
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 12.dp),
        ) {
            if (sidebarConnections != null) item(key = "sidebar-heading") {
                Column {
                    sidebarConnections()
                    HorizontalDivider()
                }
            }
            if (entries.isEmpty() && !state.reconnecting) item(key = "empty-rooms") {
                EmptyRoomTree(R.drawable.ic_tree_room, R.string.tree_no_visible_rooms)
            }
            items(entries, key = { it.key }) { entry ->
                val indent = if (compactIndent) (entry.depth.coerceAtMost(5) * 8).dp else (entry.depth.coerceAtMost(7) * 14).dp
                val highlight = if (entry.key == located?.key) Modifier.clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.tertiaryContainer) else Modifier
                when (entry) {
                    is TreeEntry.RoomItem -> {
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
                        Row(highlight.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                            .background(if (active && located?.key != entry.key) colors.secondaryContainer else Color.Transparent)
                            .padding(start = indent), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).combinedClickable(
                                onClickLabel = stringResource(R.string.open_room_details), role = Role.Button,
                                onLongClickLabel = stringResource(R.string.room_actions),
                                onLongClick = { showMenu = true },
                                onClick = { openRoom(room) },
                            ).heightIn(min = 48.dp)
                                .semantics { if (status.isNotEmpty()) stateDescription = status }
                                .padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                DropdownMenu(showMenu, onDismissRequest = { showMenu = false }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.tree_row_details)) },
                                        onClick = { showMenu = false; openRoom(room) })
                                    if (!active) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.tree_join_room)) },
                                            enabled = !state.reconnecting,
                                            onClick = { showMenu = false; joinRoom(room) },
                                        )
                                    }
                                    if (!state.reconnecting && serverInviteUrl(model.login.address, room.id) != null) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.copy_room_invite_named, room.name)) },
                                            onClick = { showMenu = false; copyRoomInvite(room) },
                                        )
                                    }
                                }
                                TreeIcon(if (active) R.drawable.ic_voice_current_room else R.drawable.ic_tree_room,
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
                                    if (open && room.id in searchPath) clearSearch()
                                    revealed = revealed - room.id
                                    save(saved.setOpen(room.id, !open))
                                }) {
                                    Icon(painterResource(R.drawable.ic_home_expand),
                                        stringResource(if (open) R.string.tree_collapse else R.string.tree_expand, room.name),
                                        Modifier.size(20.dp).rotate(if (open) 0f else -90f))
                                }
                            } else Spacer(Modifier.width(20.dp))
                        }
                    }
                    is TreeEntry.Member -> TreeMemberRow(
                        model, entry.member, entry.roomId, state.audioGeneration, highlight.padding(start = indent),
                        openMember, openMemberChat, editNickname,
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyRoomTree(icon: Int, message: Int) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(icon), null, Modifier.size(32.dp), tint = tint)
        Text(stringResource(message), color = tint, textAlign = TextAlign.Center)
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
    var playback by remember(model, generation, member.databaseId, member.uid) {
        mutableStateOf<uniffi.opents_core.SpeakerMix?>(null)
    }
    val locallyMuted = playback?.muted == true
    val blocked = member.uid in model.blockedUids
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, model, generation, member.clientId, member.databaseId, member.uid, blocked) {
        speaking = false
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val mix = if (member.isSelf || member.databaseId == 0uL) null else model.speakerMix(member)
                playback = mix
                speaking = !blocked && mix?.muted != true && model.isSpeaking(member)
                delay(250)
            }
        }
    }
    val monitor = rememberMemberQuality(model, member, generation, roomId)
    val quality = monitor.latest
    val ready = model.snapshot?.let {
        it.currentRoom != null && !it.reconnecting && it.audioGeneration == generation
    } == true
    var showingQuality by remember(generation, member.clientId, member.databaseId, member.uid, ready) {
        mutableStateOf(false)
    }
    var management by remember(model, generation, roomId, member.clientId, member.databaseId, member.uid) {
        mutableStateOf<ManagementRequest?>(null)
    }
    management?.let { MemberManagementDialog(model, it) { management = null } }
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
                    if (!member.isSelf) {
                        MemberQuickVolume(model, member, ready) { showMenu = false; open(member) }
                    }
                    MemberManagement(model, member, ready, menu = true) {
                        showMenu = false
                        management = it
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
                    TreePresence.OUTPUT_OFF -> stringResource(if (member.isSelf && model.microphoneMuted)
                        R.string.voice_both_muted else R.string.tree_output_muted)
                    TreePresence.MICROPHONE_OFF -> stringResource(R.string.tree_mic_muted)
                    TreePresence.SPEAKING -> stringResource(R.string.speaking)
                    TreePresence.IDLE -> null
                }
                Box {
                    TreeIcon(icon, label,
                        tint = if (status == TreePresence.SPEAKING) Color(0xFF32A96B) else MaterialTheme.colorScheme.onSurfaceVariant)
                    val percent = playback?.gain?.let { (it * 100).roundToInt() }
                    if (!blocked && !locallyMuted && percent != null && percent != 100) {
                        VolumeBadge(percent, Modifier.align(Alignment.BottomEnd).offset(x = 3.dp, y = 3.dp))
                    }
                }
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
            text = { MemberQualityFields(member, monitor, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = { showingQuality = false }) { Text(stringResource(R.string.close)) }
            },
        )
    }
}

@Composable
private fun VolumeBadge(percent: Int, modifier: Modifier) {
    val label = stringResource(R.string.member_volume, percent)
    val fill = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onPrimary
    Canvas(modifier.size(11.dp).semantics { contentDescription = label }) {
        drawCircle(fill)
        val horizontal = Offset(3.dp.toPx(), 0f)
        val vertical = Offset(0f, 3.dp.toPx())
        drawLine(ink, center - horizontal, center + horizontal, 1.5.dp.toPx())
        if (percent > 100) drawLine(ink, center - vertical, center + vertical, 1.5.dp.toPx())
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
        val roomGroup = member.roomGroup?.takeIf { it.iconId != 0u }
        val talkPowerLabel = when {
            member.talkPowerRequest != null -> R.string.tree_talk_requested
            member.talkPowerGranted -> R.string.tree_talk_granted
            else -> null
        }
        if (member.isSelf || groups.isNotEmpty() || roomGroup != null || talkPowerLabel != null || member.prioritySpeaker) {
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
                if (roomGroup != null) {
                    GroupBadge("C", listOf(roomGroup.name), MaterialTheme.colorScheme.tertiary)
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
internal fun orderedRooms(rooms: List<Room>): List<Pair<Room, Int>> = buildList {
    val groups = rooms.groupBy { it.parent }
    val seen = mutableSetOf<ULong>()
    fun visit(parent: ULong, depth: Int) {
        val siblings = groups[parent] ?: return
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
