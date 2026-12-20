package org.opents.android

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import uniffi.opents_core.ChatScope
import uniffi.opents_core.Snapshot
import java.text.DateFormat
import java.text.Normalizer
import java.util.Date

@Composable
internal fun ChatScreen(
    model: ConnectionModel, state: Snapshot, selection: String?, targetMessage: String?,
    openRoom: (uniffi.opents_core.Room) -> Unit, writeOffline: (OfflineMessageRecipient) -> Unit,
    onTargetOpened: () -> Unit, startPrivateChat: () -> Unit, select: (String?) -> Unit,
) {
    val current = state.currentRoom?.let { ChatScope.Room(it) }
    val threads = model.chatThreads
    val destination = selection ?: current?.draftKey() ?: return
    val members = remember(state.rooms) {
        state.rooms.flatMap { it.memberDetails }.filter { !it.isSelf && it.uid != null }.associateBy { it.uid }
    }
    val rooms = remember(state.rooms) { state.rooms.associateBy { it.id } }
    val thread = threads[destination]
    val directUid = destination.takeIf { it.startsWith("direct:") }?.removePrefix("direct:")
    val roomId = destination.removePrefix("channel:").toULongOrNull()
    val peer = members[directUid]
    val scope = when {
        directUid != null -> ChatScope.Direct(peer?.clientId ?: 0u, directUid)
        roomId != null -> ChatScope.Room(roomId)
        else -> ChatScope.Server
    }
    val canSend = !state.reconnecting && when (scope) {
        is ChatScope.Room -> state.currentRoom == scope.id
        is ChatScope.Direct -> peer != null
        ChatScope.Server -> true
    }
    fun name(key: String): String {
        val id = key.removePrefix("channel:").toULongOrNull()
        val uid = key.removePrefix("direct:")
        return when {
            key == "server" -> state.server
            id != null -> rooms[id]?.name ?: threads[key]?.name ?: "#$id"
            else -> members[uid]?.name ?: threads[key]?.name ?: uid
        }
    }

    val title = stringResource(when (scope) {
        ChatScope.Server -> R.string.chat_server_to
        is ChatScope.Room -> R.string.chat_room_to
        is ChatScope.Direct -> R.string.chat_direct_to
    }, name(destination))
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val safeArea = WindowInsets.safeDrawing
    val focusManager = LocalFocusManager.current
    val window = LocalWindowInfo.current
    val availableWidth = window.containerSize.width -
        safeArea.getLeft(density, direction) - safeArea.getRight(density, direction)
    val compact = availableWidth < with(density) { connectionSplitMinimumWidth.roundToPx() }
    var menu by remember { mutableStateOf(false) }
    val account = state.serverKey to state.identityUid
    var searching by rememberSaveable(account, destination) { mutableStateOf(false) }
    var query by rememberSaveable(account, destination) { mutableStateOf("") }
    var highlightedMessage by rememberSaveable(account, destination) { mutableStateOf<String?>(null) }
    LaunchedEffect(targetMessage) {
        if (targetMessage != null) {
            menu = false
            searching = false
            query = ""
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                val destinationLabel = stringResource(R.string.chat_destination)
                val destinationState = stringResource(R.string.chat_destination_status, title, model.chatUnreadCount)
                TextButton(onClick = { focusManager.clearFocus(); menu = true }, modifier = Modifier.semantics {
                    contentDescription = destinationLabel
                    stateDescription = destinationState
                }) {
                    Text(title, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (compact && model.chatUnreadCount > 0) {
                        Badge(Modifier.padding(start = 6.dp)) { Text(model.chatUnreadCount.toString()) }
                    }
                    Icon(painterResource(R.drawable.ic_home_expand), null)
                }
                if (compact && menu) {
                    ConversationSheet(
                        current = current?.draftKey(), destination = destination, threads = threads,
                        name = ::name, canStart = !state.reconnecting && state.currentRoom != null,
                        dismiss = { menu = false },
                        startPrivateChat = { menu = false; startPrivateChat() },
                        select = { menu = false; select(it) },
                    )
                }
                if (!compact) DropdownMenu(expanded = menu, onDismissRequest = { menu = false },
                    modifier = Modifier.heightIn(max = 360.dp)) {
                    @Composable fun entry(key: String?, label: String) {
                        val destinationKey = key ?: current?.draftKey()
                        val isCurrent = destinationKey == destination
                        val count = threads[destinationKey]?.unread ?: 0
                        DropdownMenuItem(text = {
                            Text(if (count > 0) stringResource(R.string.chat_unread_label, label, count) else label,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }, leadingIcon = { RadioButton(selected = isCurrent, onClick = null) },
                            modifier = Modifier.semantics { selected = isCurrent },
                            onClick = { menu = false; select(key) })
                    }
                    entry(null, stringResource(R.string.chat_current))
                    entry("server", stringResource(R.string.server))
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_start_private)) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_private_chat), contentDescription = null) },
                        enabled = !state.reconnecting && state.currentRoom != null,
                        onClick = { menu = false; startPrivateChat() },
                    )
                    listOf("channel:" to R.string.chat_rooms, "direct:" to R.string.chat_directs).forEach { (prefix, heading) ->
                        val keys = threads.keys.filter { it.startsWith(prefix) && it != current?.draftKey() }.sortedBy { name(it).lowercase() }
                        if (keys.isNotEmpty()) {
                            HorizontalDivider()
                            Text(stringResource(heading), Modifier.padding(start = 12.dp, top = 8.dp), style = MaterialTheme.typography.labelMedium)
                            keys.forEach { entry(it, name(it)) }
                        }
                    }
                }
            }
            IconButton(onClick = { searching = !searching; query = "" }) {
                Icon(painterResource(R.drawable.ic_chat_search),
                    stringResource(if (searching) R.string.chat_close_search else R.string.chat_search))
            }
        }
        if (searching) {
            val focus = remember { FocusRequester() }
            OutlinedTextField(query, { query = it }, singleLine = true,
                label = { Text(stringResource(R.string.chat_search)) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus))
            LaunchedEffect(focus) { focus.requestFocus() }
        }
        val history = thread?.messages.orEmpty()
        val lines = remember(history, searching, query) {
            val term = query.trim().searchForm()
            if (!searching || term.isEmpty()) history else history.filter {
                term in it.sender.searchForm() || term in it.text.searchForm()
            }
        }
        key(account, destination) {
            // Keep the transcript anchor alive when search temporarily replaces the list.
            val transcript = rememberLazyListState()
            val scroll = if (searching && query.isNotBlank()) {
                key(query.trim()) { rememberLazyListState() }
            } else transcript
            val coroutine = rememberCoroutineScope()
            val targetIndex = if (targetMessage == null) -1 else lines.asReversed().indexOfFirst { it.id == targetMessage }
            LaunchedEffect(targetMessage, targetIndex, searching) {
                if (!searching && targetIndex >= 0) {
                    scroll.scrollToItem(targetIndex)
                    highlightedMessage = targetMessage
                    onTargetOpened()
                }
            }
            val tolerance = with(density) { 24.dp.roundToPx() }
            val atEnd by remember(transcript, tolerance) {
                derivedStateOf { transcript.firstVisibleItemIndex == 0 && transcript.firstVisibleItemScrollOffset < tolerance }
            }
            val reading = readingConversation(window.isWindowFocused, atEnd, searching, menu, state.reconnecting, targetMessage)
            DisposableEffect(model, destination, reading) {
                if (reading) model.enterChat(destination)
                onDispose { model.leaveChat(destination) }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (lines.isEmpty()) {
                    val empty = if (searching && query.isNotBlank()) R.string.chat_no_matches else R.string.phone_chat_no_messages
                    Text(stringResource(empty), Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else LazyColumn(state = scroll, reverseLayout = true, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
                    items(lines.asReversed(), key = { it.id }) { line ->
                        val time = remember(line.receivedAtMillis) {
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(line.receivedAtMillis))
                        }
                        val highlight = if (line.id == highlightedMessage) {
                            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer)
                        } else Modifier
                        Column(highlight) {
                            Text("${if (line.outgoing) stringResource(R.string.you) else line.sender}  ·  $time",
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SelectionContainer { ChatMessageText(line.text) }
                        }
                    }
                }
                if (!atEnd && lines.isNotEmpty() && !searching) {
                    FilledTonalButton(onClick = { coroutine.launch { scroll.animateScrollToItem(0) } },
                        modifier = Modifier.align(Alignment.BottomEnd)) { Text(stringResource(R.string.jump_to_latest)) }
                }
            }
        }
        if ((!compact || !searching) && !canSend && !state.reconnecting) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val room = rooms[roomId]
                Text(stringResource(when {
                    directUid != null -> R.string.chat_peer_offline
                    room != null -> R.string.chat_outside_room
                    else -> R.string.chat_cannot_send
                }), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!directUid.isNullOrBlank() && !state.serverKey.isNullOrBlank() && state.identityUid.isNotBlank()) {
                    TextButton(onClick = {
                        writeOffline(OfflineMessageRecipient(directUid, name(destination), state.serverKey, state.identityUid))
                    }) { Text(stringResource(R.string.write_offline_message)) }
                } else if (room != null) {
                    TextButton(onClick = { openRoom(room) }) { Text(stringResource(R.string.open_room_details)) }
                }
            }
        }
        if (!compact || !searching) {
            key(account, destination) {
                val draft = model.draftsFor(scope)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = draft, onValueChange = { model.editDraft(scope, it) },
                        label = { Text(stringResource(R.string.message)) }, maxLines = 4, modifier = Modifier.weight(1f))
                    Button(enabled = canSend && draft.isNotBlank() && !model.isSending(scope),
                        onClick = { model.send(scope, draft) }) { Text(stringResource(R.string.send)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationSheet(
    current: String?, destination: String, threads: Map<String, ChatHistoryThread>,
    name: (String) -> String, canStart: Boolean, dismiss: () -> Unit,
    startPrivateChat: () -> Unit, select: (String?) -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    val term = search.trim().searchForm()
    val labels = mapOf(current to stringResource(R.string.chat_current), "server" to stringResource(R.string.server))
    fun matches(key: String) = term.isEmpty() || term in name(key).searchForm() ||
        term in labels[key].orEmpty().searchForm()
    val pinned = listOfNotNull(current, "server").filter(::matches)
    val saved = threads.recentConversations(current, name, ::matches)
    val groups = listOf(
        null to pinned,
        R.string.chat_directs to saved.filter { it.startsWith("direct:") },
        R.string.phone_chat_other_rooms to saved.filter { it.startsWith("channel:") },
    )
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text(stringResource(R.string.phone_chat_conversations), Modifier.padding(horizontal = 20.dp),
            style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(search, { search = it }, singleLine = true,
            label = { Text(stringResource(R.string.phone_chat_search)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            item {
                TextButton(onClick = startPrivateChat, enabled = canStart, modifier = Modifier.padding(horizontal = 12.dp)) {
                    Icon(painterResource(R.drawable.ic_private_chat), null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.chat_start_private))
                }
            }
            if (pinned.isEmpty() && saved.isEmpty()) {
                item { Text(stringResource(R.string.phone_chat_empty), Modifier.padding(20.dp)) }
            }
            groups.forEach { (heading, keys) ->
                if (keys.isNotEmpty() && heading != null) {
                    item {
                        Text(stringResource(heading), Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                items(keys, key = { it }) { key ->
                    val thread = threads[key]
                    val last = thread?.messages?.lastOrNull()
                    val unread = thread?.unread ?: 0
                    val active = key == destination
                    ListItem(
                        modifier = Modifier.clickable { select(key.takeUnless { it == current }) }
                            .semantics { selected = active },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        leadingContent = { RadioButton(selected = active, onClick = null) },
                        overlineContent = labels[key]?.let { label -> { Text(label) } },
                        headlineContent = { Text(name(key), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = last?.let { line -> {
                            Text("${line.sender} · ${line.text}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } },
                        trailingContent = if (unread > 0) { { Badge { Text(unread.toString()) } } } else null,
                    )
                }
            }
        }
    }
}

private val combiningMarks = Regex("\\p{M}+")
internal fun String.searchForm() = Normalizer.normalize(this, Normalizer.Form.NFD).replace(combiningMarks, "").lowercase()
