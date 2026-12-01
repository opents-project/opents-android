package org.opents.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import uniffi.opents_core.ChatScope
import uniffi.opents_core.Room
import uniffi.opents_core.Snapshot

class MainActivity : ComponentActivity() {
    private val connection by viewModels<ConnectionModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme { OpenTS(connection) } }
    }

    override fun onStart() {
        super.onStart()
        connection.setVisible(true)
    }

    override fun onStop() {
        connection.setVisible(false)
        super.onStop()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenTS(model: ConnectionModel) {
    val updates: UpdateModel = viewModel()
    var showUpdates by rememberSaveable { mutableStateOf(false) }
    var showContacts by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model.error, model.active) {
        if (model.active) model.error?.let { snackbar.showSnackbar(it) }
    }
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = { Text(model.snapshot?.server?.ifBlank { "OpenTS" } ?: "OpenTS") },
                actions = {
                    if (model.active) TextButton(onClick = model::disconnect) { Text("Disconnect") }
                    else TextButton(onClick = { showUpdates = true }) { Text("Updates") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (model.active) Connected(model) { showContacts = true } else Connections(model) { showContacts = true }
        }
    }
    if (showUpdates) UpdatesDialog(updates) { showUpdates = false }
    if (showContacts) ContactsDialog(model) { showContacts = false }
    model.poke?.let { poke ->
        AlertDialog(
            onDismissRequest = model::dismissPoke,
            title = { Text(poke.sender) },
            text = { Text(poke.message.ifBlank { "Poked you" }) },
            confirmButton = { TextButton(onClick = model::dismissPoke) { Text("Close") } },
        )
    }
}

@Composable
private fun Connections(model: ConnectionModel, contacts: () -> Unit) {
    val login = model.login
    var advanced by rememberSaveable { mutableStateOf(false) }
    var bookmarkIndex by rememberSaveable { mutableIntStateOf(-1) }
    var bookmarkName by rememberSaveable { mutableStateOf("") }
    var editingBookmark by rememberSaveable { mutableStateOf(false) }
    var showIdentities by rememberSaveable { mutableStateOf(false) }
    var showMicrophone by rememberSaveable { mutableStateOf(false) }
    val importIdentity = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(model::importIdentity)
    }
    val exportIdentity = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
        it?.let(model::exportIdentity)
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Connect to TeamSpeak", style = MaterialTheme.typography.headlineSmall)
        model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Field("Address or server nickname", login.address) { model.login = login.copy(address = it) }
        Field("Nickname", login.nickname) { model.login = login.copy(nickname = it) }
        TextButton(onClick = { advanced = !advanced }) { Text("Connection options") }
        if (advanced) {
            Field("Server password", login.password, secret = true) { model.login = login.copy(password = it) }
            Field("Default channel", login.channel) { model.login = login.copy(channel = it) }
            Field("Channel password", login.channelPassword, secret = true) { model.login = login.copy(channelPassword = it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = model::connect, enabled = login.address.isNotBlank() && login.nickname.isNotBlank()) {
                Text("Connect")
            }
            OutlinedButton(onClick = { editingBookmark = true }, enabled = login.address.isNotBlank()) {
                Text(if (bookmarkIndex < 0) "Save bookmark" else "Edit bookmark")
            }
        }
        HorizontalDivider()
        Text("Bookmarks", style = MaterialTheme.typography.titleMedium)
        if (model.bookmarks.isEmpty()) Text("Your saved servers will appear here.")
        model.bookmarks.forEachIndexed { index, bookmark ->
            Row {
                TextButton(onClick = {
                    model.login = bookmark.login
                    bookmarkIndex = index
                    bookmarkName = bookmark.name
                }, modifier = Modifier.weight(1f)) { Text(bookmark.name) }
                TextButton(onClick = {
                    model.saveBookmarks(model.bookmarks.filterIndexed { position, _ -> position != index })
                    bookmarkIndex = -1
                    bookmarkName = ""
                }) { Text("Remove") }
            }
        }
        if (bookmarkIndex >= 0) TextButton(onClick = {
            bookmarkIndex = -1
            bookmarkName = ""
        }) { Text("Save as new bookmark") }
        TextButton(onClick = { showIdentities = true }) { Text("My identities") }
        TextButton(onClick = { showMicrophone = true }) { Text("Test microphone") }
        TextButton(onClick = contacts) { Text("Contacts") }
    }
    if (showMicrophone) {
        val context = LocalContext.current
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) model.startMicrophoneTest()
        }
        val close = {
            model.stopMicrophoneTest()
            showMicrophone = false
        }
        AlertDialog(
            onDismissRequest = close,
            title = { Text("Microphone test") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Speak to check the input level.")
                    LinearProgressIndicator(progress = { model.microphoneLevel })
                    if (model.echoCancellation != EchoCancellation.IDLE) Text(model.echoCancellation.label)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (model.testingMicrophone) model.stopMicrophoneTest()
                    else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED) model.startMicrophoneTest()
                    else permission.launch(Manifest.permission.RECORD_AUDIO)
                }) { Text(if (model.testingMicrophone) "Stop" else "Start") }
            },
            dismissButton = { TextButton(onClick = close) { Text("Close") } },
        )
    }
    if (showIdentities) {
        AlertDialog(
            onDismissRequest = { showIdentities = false },
            title = { Text("My identities") },
            text = {
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    model.identityUids.forEach { uid ->
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected = uid == model.identityUid, onClick = { model.selectIdentity(uid) })
                            Text(uid, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("Keep exported identity files private. They contain your TeamSpeak private key.")
                    TextButton(enabled = model.identityUid != null,
                        onClick = { exportIdentity.launch("OpenTS-identity.ini") }) { Text("Export selected") }
                }
            },
            confirmButton = {
                TextButton(onClick = { importIdentity.launch(arrayOf("*/*")) }) { Text("Import INI") }
            },
            dismissButton = { TextButton(onClick = { showIdentities = false }) { Text("Close") } },
        )
    }
    if (editingBookmark) {
        AlertDialog(
            onDismissRequest = { editingBookmark = false },
            title = { Text("Bookmark") },
            text = { Field("Name", bookmarkName) { bookmarkName = it } },
            confirmButton = {
                TextButton(enabled = bookmarkName.isNotBlank(), onClick = {
                    val entries = model.bookmarks.toMutableList()
                    val bookmark = Bookmark(bookmarkName.trim(), login)
                    if (bookmarkIndex in entries.indices) entries[bookmarkIndex] = bookmark
                    else entries.add(bookmark)
                    model.saveBookmarks(entries)
                    editingBookmark = false
                    bookmarkIndex = -1
                    bookmarkName = ""
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingBookmark = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Connected(model: ConnectionModel, contacts: () -> Unit) {
    val state = model.snapshot
    if (state == null || (state.currentChannel == null && state.rooms.isEmpty())) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator()
            Text(if (state?.reconnecting == true) "Reconnecting…" else "Connecting…")
        }
        return
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var whisperChannel by rememberSaveable { mutableStateOf<String?>(null) }
    var whisperUid by rememberSaveable { mutableStateOf<String?>(null) }
    var whisperName by rememberSaveable { mutableStateOf<String?>(null) }
    var directUid by rememberSaveable { mutableStateOf<String?>(null) }
    var directName by rememberSaveable { mutableStateOf("") }
    val direct = state.rooms.asSequence().flatMap { it.memberDetails.asSequence() }
        .firstOrNull { directUid != null && it.uid == directUid }
        ?.let { ChatScope.Direct(it.clientId, checkNotNull(it.uid)) }
    var files by remember(state.audioGeneration, state.reconnecting) {
        mutableStateOf<Pair<Room, String>?>(null)
    }
    var playbackMember by remember { mutableStateOf<uniffi.opents_core.RoomMember?>(null) }
    var showAudioSettings by rememberSaveable { mutableStateOf(false) }
    var showProfile by rememberSaveable { mutableStateOf(false) }
    var newNickname by rememberSaveable { mutableStateOf("") }
    var awayReason by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        if (state.reconnecting) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Reconnecting…", Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf("Channels", "Chat", "Whispers").forEachIndexed { index, name ->
                FilterChip(selected = tab == index, onClick = { tab = index }, label = { Text(name) })
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                0 -> Channels(state) { selected = it.id.toString() }
                1 -> Chat(model, state, direct, directUid, directName)
                2 -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                    item {
                        TextButton(onClick = model::toggleWhispersBlocked) {
                            Text(if (model.whispersBlocked) "Allow incoming whispers" else "Block incoming whispers")
                        }
                    }
                    if (model.whispers.isEmpty()) item { Text("No whisper activity") }
                    items(model.whispers.asReversed()) { event ->
                        ListItem(
                            headlineContent = { Text(if (event.outgoing) "Sent whisper" else "Received whisper") },
                            supportingContent = { Text((event.members + event.channels).joinToString()) },
                        )
                    }
                }
            }
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            whisperName?.let {
                Row {
                    Text("Whisper to $it", Modifier.weight(1f))
                    TextButton(onClick = {
                        model.endTalk()
                        whisperChannel = null
                        whisperUid = null
                        whisperName = null
                    }) { Text("Clear") }
                }
            }
            if (model.echoCancellation != EchoCancellation.IDLE) {
                Text(model.echoCancellation.label, style = MaterialTheme.typography.labelMedium)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { showProfile = true }, enabled = !state.reconnecting) { Text("Status") }
                OutlinedButton(onClick = model::toggleOutput) {
                    Text(if (model.outputMuted) "Unmute output" else "Mute output")
                }
                if (model.transmissionMode == TransmissionMode.PUSH_TO_TALK || whisperName != null) {
                    PushToTalk(model, whisperChannel?.toULongOrNull(), whisperUid)
                } else {
                    val available = !state.reconnecting && state.rooms.any {
                        it.id == state.currentChannel && it.audioSupported
                    }
                    ToggleMicrophone(model, available)
                }
            }
        }
    }
    files?.let { (room, password) ->
        ChannelFiles("${room.name} files", { model.channelFiles(room.id, password) }) { files = null }
    }
    playbackMember?.let { selectedMember ->
        val latest = state.rooms.asSequence().flatMap { it.memberDetails.asSequence() }
            .firstOrNull { it.clientId == selectedMember.clientId && it.uid == selectedMember.uid }
        if (latest != null) MemberPlayback(model, latest) { playbackMember = null }
    }
    if (showAudioSettings) {
        AlertDialog(
            onDismissRequest = { showAudioSettings = false },
            title = { Text("Transmission mode") },
            text = {
                Column {
                    TransmissionMode.entries.forEach { mode ->
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected = model.transmissionMode == mode,
                                onClick = { model.changeTransmissionMode(mode) })
                            Text(mode.label)
                        }
                    }
                    if (model.transmissionMode == TransmissionMode.VOICE_ACTIVATION) {
                        Text("Threshold: ${model.voiceThreshold.toInt()} dBFS")
                        Slider(value = model.voiceThreshold, onValueChange = model::changeVoiceThreshold,
                            valueRange = -65f..-12f)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAudioSettings = false }) { Text("Close") } },
        )
    }
    if (showProfile) {
        AlertDialog(
            onDismissRequest = { showProfile = false },
            title = { Text("My status") },
            text = {
                Column {
                    Field("New nickname", newNickname) { newNickname = it }
                    TextButton(enabled = newNickname.isNotBlank(), onClick = {
                        model.updateNickname(newNickname)
                        showProfile = false
                    }) { Text("Change nickname") }
                    Field("Away message", awayReason) { awayReason = it }
                    TextButton(onClick = { model.updateAway(awayReason); showProfile = false }) { Text("Set away") }
                    TextButton(onClick = { model.updateAway(null); showProfile = false }) { Text("Clear away") }
                    TextButton(onClick = { showProfile = false; contacts() }) { Text("Contacts") }
                    TextButton(onClick = { showProfile = false; showAudioSettings = true }) { Text("Transmission mode") }
                }
            },
            confirmButton = { TextButton(onClick = { showProfile = false }) { Text("Close") } },
        )
    }
    state.rooms.firstOrNull { it.id.toString() == selected }?.let { room ->
        ChannelDialog(model, room, !state.reconnecting, { selected = null },
            details = { member -> playbackMember = member; selected = null },
            join = { model.join(room.id, it); selected = null },
            subscription = { model.setSubscription(room, it) },
            poke = model::sendPoke,
            files = { password ->
                files = room to password
                selected = null
            },
            whisper = { channel, uid, name ->
                model.endTalk()
                whisperChannel = channel?.toString()
                whisperUid = uid
                whisperName = name
                selected = null
            },
            chat = { _, uid, name ->
                directUid = uid
                directName = name
                selected = null
                tab = 1
            },
        )
    }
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

@Composable
private fun Channels(state: Snapshot, select: (Room) -> Unit) {
    val rooms = remember(state.rooms) { orderedRooms(state.rooms) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val currentIndex = rooms.indexOfFirst { it.first.id == state.currentChannel }
    LaunchedEffect(state.currentChannel, currentIndex >= 0) {
        if (currentIndex >= 0) list.scrollToItem(currentIndex)
    }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(vertical = 4.dp)) {
        items(rooms, key = { (room, _) -> room.id.toString() }) { (room, depth) ->
            val current = state.currentChannel == room.id
            TextButton(onClick = { select(room) },
                modifier = Modifier.fillMaxWidth().padding(start = (depth.coerceAtMost(8) * 14).dp)) {
                Text(room.name, Modifier.weight(1f))
                Text(if (room.subscribed) room.members.size.toString() else "—")
                if (current) Text("  Joined")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelDialog(
    model: ConnectionModel,
    room: Room,
    online: Boolean,
    close: () -> Unit,
    join: (String) -> Unit,
    details: (uniffi.opents_core.RoomMember) -> Unit,
    subscription: (Boolean) -> Unit,
    poke: (UShort, String, String) -> Unit,
    files: (String) -> Unit,
    whisper: (ULong?, String?, String) -> Unit,
    chat: (UShort, String, String) -> Unit,
) {
    var password by remember(room.id) { mutableStateOf("") }
    var pokeTarget by remember { mutableStateOf<uniffi.opents_core.RoomMember?>(null) }
    var pokeMessage by remember { mutableStateOf("") }
    if (pokeTarget != null) {
        val member = checkNotNull(pokeTarget)
        AlertDialog(
            onDismissRequest = { pokeTarget = null },
            title = { Text("Poke ${member.name}") },
            text = { Field("Message", pokeMessage) { pokeMessage = it } },
            confirmButton = { TextButton(enabled = online, onClick = {
                member.uid?.let { poke(member.clientId, it, pokeMessage) }
                pokeTarget = null
            }) { Text("Send") } },
            dismissButton = { TextButton(onClick = { pokeTarget = null }) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(room.name) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(listOf(room.kind, room.codec, room.topic).filterNotNull().joinToString(" · "))
                room.description?.takeIf { it.isNotBlank() }?.let { Text(it) }
                if (room.passwordRequired) Field("Channel password", password, secret = true) { password = it }
                TextButton(enabled = online, onClick = { whisper(room.id, null, room.name) }) { Text("Whisper to channel") }
                TextButton(enabled = online, onClick = { files(password) }) { Text("Channel files") }
                TextButton(enabled = online, onClick = { subscription(false) }) {
                    Text(if (room.subscribed) "Unsubscribe" else "Subscribe")
                }
                TextButton(enabled = online, onClick = { subscription(true) }) {
                    Text(if (room.subscribed) "Unsubscribe subtree" else "Subscribe subtree")
                }
                room.memberDetails.forEach { member ->
                    HorizontalDivider()
                    TextButton(onClick = { details(member) }) {
                        Text(member.name, style = MaterialTheme.typography.titleSmall)
                    }
                    member.awayMessage?.let { Text(it) }
                    val uid = member.uid
                    if (uid != null && !member.isSelf) {
                        FlowRow {
                            TextButton(onClick = { chat(member.clientId, uid, member.name) }) { Text("Chat") }
                            TextButton(enabled = online, onClick = { whisper(null, uid, member.name) }) { Text("Whisper") }
                            TextButton(enabled = online, onClick = { pokeMessage = ""; pokeTarget = member }) { Text("Poke") }
                            TextButton(onClick = { model.toggleFriend(uid, member.name) }) {
                                Text(if (uid in model.friends) "Remove contact" else "Add contact")
                            }
                            TextButton(onClick = { model.toggleBlocked(uid) }) {
                                Text(if (uid in model.blockedUids) "Unblock" else "Block")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { join(password) }, enabled = online) { Text("Join") } },
        dismissButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
private fun Chat(
    model: ConnectionModel, state: Snapshot, direct: ChatScope.Direct?, directUid: String?, directName: String,
) {
    var target by rememberSaveable(directUid) { mutableIntStateOf(if (directUid == null) 0 else 2) }
    val scope = when (target) {
        0 -> state.currentChannel?.let { ChatScope.Channel(it) }
        1 -> ChatScope.Server
        else -> direct ?: directUid?.let { ChatScope.Direct(0u, it) }
    }
    val key = scope?.draftKey()
    val draft = model.draftsFor(scope)
    val messages = model.messages.filter { it.scope.draftKey() == key }
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val coroutine = rememberCoroutineScope()
    var readyToScroll by remember(key) { mutableStateOf(false) }
    val atEnd by remember { derivedStateOf { !scroll.canScrollForward } }
    LaunchedEffect(key, messages.size) {
        if (messages.isNotEmpty() && (!readyToScroll || atEnd)) {
            scroll.scrollToItem(messages.lastIndex)
            readyToScroll = true
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Channel", "Server", directName).take(if (directUid == null) 2 else 3).forEachIndexed { index, name ->
                FilterChip(selected = target == index, onClick = { target = index }, label = {
                    Text(name, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }, modifier = if (index == 2) Modifier.weight(1f, fill = false) else Modifier)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll) {
            items(messages, key = { it.id.toString() }) { line ->
                ListItem(headlineContent = { Text(line.text) },
                    supportingContent = { Text(if (line.outgoing) "You" else line.sender) })
            }
        }
        if (!atEnd && messages.isNotEmpty()) {
            TextButton(onClick = { coroutine.launch { scroll.animateScrollToItem(messages.lastIndex) } }) {
                Text("Jump to latest")
            }
        }
        if (target == 2 && direct == null) Text("Member is currently unavailable.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { model.editDraft(scope, it) },
                label = { Text("Message") },
                modifier = Modifier.weight(1f),
                maxLines = 4,
            )
            Button(enabled = scope != null && !state.reconnecting && draft.isNotBlank() && !model.isSending(scope) &&
                (target != 2 || direct != null), onClick = {
                scope?.let { model.send(it, draft) }
            }) { Text("Send") }
        }
    }
}

@Composable
private fun ToggleMicrophone(model: ConnectionModel, available: Boolean) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) model.beginTalk()
    }
    Button(enabled = available, onClick = {
        when {
            model.sharingMicrophone -> model.endTalk()
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ->
                model.beginTalk()
            else -> permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }) { Text(if (model.sharingMicrophone) "Mute microphone" else "Enable microphone") }
}

@Composable
private fun PushToTalk(model: ConnectionModel, channel: ULong?, uid: String?) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val snapshot = model.snapshot
    val current = snapshot?.rooms?.firstOrNull { it.id == snapshot.currentChannel }
    val allowed = snapshot?.reconnecting == false && current?.audioSupported == true
    val hasPermission = { context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val shape = MaterialTheme.shapes.large
    val color = MaterialTheme.colorScheme
    Surface(
        shape = shape,
        color = if (model.sharingMicrophone) color.primary else color.primaryContainer,
        modifier = Modifier.border(1.dp, color.outline, shape).pointerInput(allowed, channel, uid) {
            if (!allowed) return@pointerInput
            detectTapGestures(onPress = {
                if (!hasPermission()) {
                    permission.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                    model.beginTalk(channel, uid)
                    try {
                        tryAwaitRelease()
                    } finally {
                        model.endTalk()
                    }
                }
            })
        }.semantics {
            onClick(label = if (model.sharingMicrophone) "Stop talking" else "Start talking") {
                if (!allowed) false
                else {
                    if (model.sharingMicrophone) model.endTalk()
                    else if (hasPermission()) model.beginTalk(channel, uid)
                    else permission.launch(Manifest.permission.RECORD_AUDIO)
                    true
                }
            }
        },
    ) {
        Text(when {
            model.sharingMicrophone -> "Talking"
            current?.audioSupported == false -> "Unsupported codec"
            else -> "Hold to talk"
        }, Modifier.padding(12.dp))
    }
}

@Composable
private fun Field(label: String, value: String, secret: Boolean = false, edit: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = edit, label = { Text(label) },
        modifier = Modifier.fillMaxWidth(), singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}
