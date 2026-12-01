package org.opents.android

import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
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
    private val hub by viewModels<ConnectionHub>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) intent.dataString?.let(hub::receiveInvite)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            val colors = when {
                Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(this)
                Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(this)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = colors) { OpenTS(hub) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.dataString?.let(hub::receiveInvite)
    }

    override fun onStart() {
        super.onStart()
        hub.setVisible(true)
    }

    override fun onStop() {
        hub.setVisible(false)
        super.onStop()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenTS(hub: ConnectionHub) {
    val selected = hub.selected
    val model = selected.model
    val tabState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val updates: UpdateModel = viewModel()
    val app = LocalContext.current.applicationContext
    LaunchedEffect(hub, app) {
        val service = Intent(app, VoiceSessionService::class.java)
        snapshotFlow { hub.tabs.any { it.model.active } }.collect { connected ->
            if (connected) {
                try {
                    app.startForegroundService(service)
                } catch (failure: IllegalStateException) {
                    android.util.Log.w("OpenTS", "Could not start the voice foreground service.", failure)
                }
            } else {
                app.stopService(service)
            }
        }
    }
    var showUpdates by rememberSaveable { mutableStateOf(false) }
    var showContacts by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember(selected.id) { SnackbarHostState() }
    LaunchedEffect(selected.id, model.error, model.active) {
        if (model.active) model.error?.let { snackbar.showSnackbar(it) }
    }
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(model.snapshot?.server?.ifBlank { "OpenTS" } ?: "OpenTS",
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    },
                    actions = {
                        if (model.active) TextButton(onClick = model::disconnect) { Text(stringResource(R.string.disconnect)) }
                        else TextButton(onClick = { showUpdates = true }) { Text(stringResource(R.string.updates)) }
                        TextButton(onClick = hub::add) { Text(stringResource(R.string.new_connection)) }
                    },
                )
                if (hub.tabs.size > 1) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        hub.tabs.forEach { tab ->
                            val label = tab.model.snapshot?.server?.takeIf { it.isNotBlank() }
                                ?: tab.model.login.address.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.connection_tab, hub.tabs.indexOf(tab) + 1)
                            FilterChip(selected = tab.id == selected.id, onClick = { hub.select(tab.id) }, label = {
                                Text(label, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }, modifier = Modifier.widthIn(max = 188.dp))
                        }
                        TextButton(onClick = {
                            hub.closeSelected()
                            tabState.removeState(selected.id)
                        }) { Text(stringResource(R.string.close_tab)) }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            tabState.SaveableStateProvider(selected.id) {
                if (model.active) Connected(model) { showContacts = true } else Connections(model) { showContacts = true }
            }
        }
    }
    if (showUpdates) UpdatesDialog(updates) { showUpdates = false }
    if (showContacts) ContactsDialog(model) { showContacts = false }
    model.poke?.let { poke ->
        AlertDialog(
            onDismissRequest = model::dismissPoke,
            title = { Text(poke.sender) },
            text = { Text(poke.message.ifBlank { stringResource(R.string.poked_you) }) },
            confirmButton = { TextButton(onClick = model::dismissPoke) { Text(stringResource(R.string.close)) } },
        )
    }
}

@Composable
private fun Connections(model: ConnectionModel, contacts: () -> Unit) {
    val login = model.login
    var advanced by rememberSaveable { mutableStateOf(false) }
    var bookmarkIndex by rememberSaveable { mutableIntStateOf(-1) }
    var bookmarkName by rememberSaveable { mutableStateOf("") }
    var bookmarkFolder by rememberSaveable { mutableStateOf("") }
    var editingBookmark by rememberSaveable { mutableStateOf(false) }
    var showIdentities by rememberSaveable { mutableStateOf(false) }
    var showMicrophone by rememberSaveable { mutableStateOf(false) }
    var showNotifications by rememberSaveable { mutableStateOf(false) }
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
        Text(stringResource(R.string.connect_to_server), style = MaterialTheme.typography.headlineSmall)
        model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Field(stringResource(R.string.address), login.address) { model.login = login.copy(address = it) }
        Field(stringResource(R.string.nickname), login.nickname) { model.login = login.copy(nickname = it) }
        TextButton(onClick = { advanced = !advanced }) { Text(stringResource(R.string.connection_options)) }
        if (advanced) {
            Field(stringResource(R.string.server_password), login.password, secret = true) { model.login = login.copy(password = it) }
            Field(stringResource(R.string.default_channel), login.channel) { model.login = login.copy(channel = it) }
            Field(stringResource(R.string.channel_password), login.channelPassword, secret = true) { model.login = login.copy(channelPassword = it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = model::connect, enabled = login.address.isNotBlank() &&
                (login.nickname.isNotBlank() || login.address.trim().startsWith("ts3server://", true) ||
                    login.address.trim().startsWith("tsserver://", true))) {
                Text(stringResource(R.string.connect))
            }
            OutlinedButton(onClick = { editingBookmark = true }, enabled = login.address.isNotBlank()) {
                Text(if (bookmarkIndex < 0) stringResource(R.string.save_bookmark) else stringResource(R.string.edit_bookmark))
            }
        }
        HorizontalDivider()
        Text(stringResource(R.string.bookmarks), style = MaterialTheme.typography.titleMedium)
        if (model.bookmarks.isEmpty()) Text(stringResource(R.string.empty_bookmarks))
        model.bookmarks.withIndex().groupBy { it.value.folder }.toSortedMap().forEach { (folder, entries) ->
            if (folder.isNotEmpty()) Text(folder, style = MaterialTheme.typography.titleSmall)
            entries.forEach { (index, bookmark) ->
                Row {
                    TextButton(onClick = {
                        model.login = bookmark.login
                        bookmarkIndex = index
                        bookmarkName = bookmark.name
                        bookmarkFolder = bookmark.folder
                    }, modifier = Modifier.weight(1f)) { Text(bookmark.name) }
                    TextButton(onClick = {
                        model.saveBookmarks(model.bookmarks.filterIndexed { position, _ -> position != index })
                        bookmarkIndex = -1
                        bookmarkName = ""
                        bookmarkFolder = ""
                    }) { Text(stringResource(R.string.remove)) }
                }
            }
        }
        if (bookmarkIndex >= 0) TextButton(onClick = {
            bookmarkIndex = -1
            bookmarkName = ""
            bookmarkFolder = ""
        }) { Text(stringResource(R.string.save_new_bookmark)) }
        TextButton(onClick = { showIdentities = true }) { Text(stringResource(R.string.my_identities)) }
        TextButton(onClick = { showMicrophone = true }) { Text(stringResource(R.string.test_microphone)) }
        TextButton(onClick = contacts) { Text(stringResource(R.string.contacts)) }
        TextButton(onClick = { showNotifications = true }) { Text(stringResource(R.string.notifications)) }
    }
    if (showNotifications) NotificationSettings { showNotifications = false }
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
            title = { Text(stringResource(R.string.microphone_test)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.check_input_level))
                    LinearProgressIndicator(progress = { model.microphoneLevel })
                    if (model.echoCancellation != EchoCancellation.IDLE) Text(stringResource(model.echoCancellation.label))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (model.testingMicrophone) model.stopMicrophoneTest()
                    else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED) model.startMicrophoneTest()
                    else permission.launch(Manifest.permission.RECORD_AUDIO)
                }) { Text(if (model.testingMicrophone) stringResource(R.string.stop) else stringResource(R.string.start)) }
            },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
        )
    }
    if (showIdentities) {
        AlertDialog(
            onDismissRequest = { showIdentities = false },
            title = { Text(stringResource(R.string.my_identities)) },
            text = {
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    model.identityUids.forEach { uid ->
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected = uid == model.identityUid, onClick = { model.selectIdentity(uid) })
                            Text(uid, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(stringResource(R.string.export_identity_warning))
                    TextButton(enabled = model.identityUid != null,
                        onClick = { exportIdentity.launch("OpenTS-identity.ini") }) { Text(stringResource(R.string.export_identity)) }
                }
            },
            confirmButton = {
                TextButton(onClick = { importIdentity.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.import_identity)) }
            },
            dismissButton = { TextButton(onClick = { showIdentities = false }) { Text(stringResource(R.string.close)) } },
        )
    }
    if (editingBookmark) {
        AlertDialog(
            onDismissRequest = { editingBookmark = false },
            title = { Text(stringResource(R.string.bookmark)) },
            text = {
                Column {
                    Field(stringResource(R.string.name), bookmarkName) { bookmarkName = it }
                    Field(stringResource(R.string.bookmark_folder), bookmarkFolder) { bookmarkFolder = it }
                }
            },
            confirmButton = {
                TextButton(enabled = bookmarkName.isNotBlank(), onClick = {
                    val entries = model.bookmarks.toMutableList()
                    val bookmark = Bookmark(bookmarkName.trim(), login, bookmarkFolder.trim())
                    if (bookmarkIndex in entries.indices) entries[bookmarkIndex] = bookmark
                    else entries.add(bookmark)
                    model.saveBookmarks(entries)
                    editingBookmark = false
                    bookmarkIndex = -1
                    bookmarkName = ""
                    bookmarkFolder = ""
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { editingBookmark = false }) { Text(stringResource(R.string.cancel)) } },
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
            Text(if (state?.reconnecting == true) stringResource(R.string.reconnecting) else stringResource(R.string.connecting))
        }
        return
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val hasWhisperTargets = model.whisperChannels.isNotEmpty() || model.whisperMembers.isNotEmpty()
    var directUid by rememberSaveable { mutableStateOf<String?>(null) }
    var directName by rememberSaveable { mutableStateOf("") }
    val direct = state.rooms.asSequence().flatMap { it.memberDetails.asSequence() }
        .firstOrNull { directUid != null && it.uid == directUid }
        ?.let { ChatScope.Direct(it.clientId, checkNotNull(it.uid)) }
    var files by remember(state.audioGeneration, state.reconnecting) {
        mutableStateOf<Pair<Room, String>?>(null)
    }
    var channelEdit by remember(state.audioGeneration, state.reconnecting) { mutableStateOf<ChannelEditorTarget?>(null) }
    var playbackMember by remember { mutableStateOf<uniffi.opents_core.RoomMember?>(null) }
    val context = LocalContext.current
    var showNotificationSettings by rememberSaveable { mutableStateOf(false) }
    var confirmClearWhispers by remember { mutableStateOf(false) }
    var showTemporaryPasswords by remember { mutableStateOf(false) }
    var showTalkRequest by remember { mutableStateOf(false) }
    var showOfflineMessages by remember { mutableStateOf(false) }
    var showPrivilegeKey by rememberSaveable { mutableStateOf(false) }
    var showRecordings by rememberSaveable { mutableStateOf(false) }
    var showAudioDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showAudioSettings by rememberSaveable { mutableStateOf(false) }
    var showProfile by rememberSaveable { mutableStateOf(false) }
    var newNickname by rememberSaveable { mutableStateOf("") }
    var awayReason by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        if (state.reconnecting) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(R.string.reconnecting), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf(stringResource(R.string.channels), stringResource(R.string.chat), stringResource(R.string.whispers)).forEachIndexed { index, name ->
                FilterChip(selected = tab == index, onClick = { tab = index }, label = { Text(name) })
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                0 -> Column {
                    TextButton(enabled = !state.reconnecting, onClick = {
                        channelEdit = ChannelEditorTarget(null, ChannelEditorAction.CREATE)
                    }) { Text(stringResource(R.string.create_channel)) }
                    Channels(model, state) { selected = it.id.toString() }
                }
                1 -> Chat(model, state, direct, directUid, directName)
                2 -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                    item {
                        TextButton(onClick = model::toggleWhispersBlocked) {
                            Text(if (model.whispersBlocked) stringResource(R.string.allow_whispers) else stringResource(R.string.block_whispers))
                        }
                    }
                    if (model.whispers.isNotEmpty()) item {
                        TextButton(onClick = { confirmClearWhispers = true }) {
                            Text(stringResource(R.string.clear_whisper_history))
                        }
                    }
                    if (model.whispers.isEmpty()) item { Text(stringResource(R.string.no_whispers)) }
                    items(model.whispers.asReversed()) { event ->
                        ListItem(
                            headlineContent = { Text(if (event.outgoing) stringResource(R.string.sent_whisper) else stringResource(R.string.received_whisper)) },
                            supportingContent = { Text((event.members + event.channels).joinToString()) },
                        )
                    }
                }
            }
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            if (model.recordingVoice) Text(stringResource(R.string.voice_recording_active))
            if (model.echoCancellation != EchoCancellation.IDLE) {
                Text(stringResource(model.echoCancellation.label), style = MaterialTheme.typography.labelMedium)
            }
            if (hasWhisperTargets) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    val targets = (model.whisperChannels.values + model.whisperMembers.values).joinToString()
                    Text(stringResource(R.string.whisper_targets, targets), Modifier.weight(1f),
                        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    TextButton(onClick = model::clearWhisperTargets) { Text(stringResource(R.string.clear)) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { showProfile = true }, enabled = !state.reconnecting) { Text(stringResource(R.string.status)) }
                OutlinedButton(onClick = model::toggleOutput) {
                    Text(if (model.outputMuted) stringResource(R.string.unmute_output) else stringResource(R.string.mute_output))
                }
                if (model.transmissionMode == TransmissionMode.PUSH_TO_TALK || hasWhisperTargets) {
                    PushToTalk(model, hasWhisperTargets)
                } else {
                    val available = !state.reconnecting && state.rooms.any {
                        it.id == state.currentChannel && it.audioSupported
                    }
                    ToggleMicrophone(model, available)
                }
            }
        }
    }
    channelEdit?.let { target -> ChannelEditor(model, state, target) { channelEdit = null } }
    files?.let { (room, password) ->
        ChannelFiles("${room.name} files", { model.channelFiles(room.id, password) }) { files = null }
    }
    playbackMember?.let { selectedMember ->
        val latest = state.rooms.asSequence().flatMap { it.memberDetails.asSequence() }
            .firstOrNull { it.clientId == selectedMember.clientId && it.uid == selectedMember.uid }
        if (latest != null) MemberPlayback(model, latest) { playbackMember = null }
    }
    if (confirmClearWhispers) AlertDialog(
        onDismissRequest = { confirmClearWhispers = false },
        title = { Text(stringResource(R.string.clear_whisper_history)) },
        confirmButton = {
            TextButton(onClick = {
                model.clearWhisperHistory()
                confirmClearWhispers = false
            }) { Text(stringResource(R.string.clear)) }
        },
        dismissButton = {
            TextButton(onClick = { confirmClearWhispers = false }) { Text(stringResource(R.string.cancel)) }
        },
    )
    if (showTemporaryPasswords && !state.reconnecting) {
        key(state.audioGeneration) {
            TemporaryPasswords(model, state.currentChannel) { showTemporaryPasswords = false }
        }
    }
    if (showTalkRequest) {
        var reason by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showTalkRequest = false },
            title = { Text(stringResource(R.string.talk_power)) },
            text = { Field(stringResource(R.string.reason), reason) { reason = it } },
            confirmButton = {
                TextButton(enabled = reason.isNotBlank() && !state.reconnecting, onClick = {
                    model.requestTalkPower(reason)
                    showTalkRequest = false
                }) { Text(stringResource(R.string.request_talk_power)) }
            },
            dismissButton = {
                TextButton(enabled = !state.reconnecting, onClick = {
                    model.requestTalkPower(null)
                    showTalkRequest = false
                }) { Text(stringResource(R.string.cancel_talk_power_request)) }
            },
        )
    }
    if (showNotificationSettings) NotificationSettings { showNotificationSettings = false }
    if (showOfflineMessages && !state.reconnecting) {
        key(state.audioGeneration) { OfflineMessages(model) { showOfflineMessages = false } }
    }
    if (showRecordings) RecordingControls(model) { showRecordings = false }
    if (showAudioDiagnostics) AudioDiagnostics(model) { showAudioDiagnostics = false }
    if (showAudioSettings) {
        AlertDialog(
            onDismissRequest = { showAudioSettings = false },
            title = { Text(stringResource(R.string.transmission_mode)) },
            text = {
                Column {
                    TransmissionMode.entries.forEach { mode ->
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected = model.transmissionMode == mode,
                                onClick = { model.changeTransmissionMode(mode) })
                            Text(stringResource(mode.label))
                        }
                    }
                    if (model.transmissionMode == TransmissionMode.VOICE_ACTIVATION) {
                        Text("Threshold: ${model.voiceThreshold.toInt()} dBFS")
                        Slider(value = model.voiceThreshold, onValueChange = model::changeVoiceThreshold,
                            valueRange = -65f..-12f)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAudioSettings = false }) { Text(stringResource(R.string.close)) } },
        )
    }
    if (showPrivilegeKey) {
        var key by remember(model.privilegeKey) { mutableStateOf(model.privilegeKey) }
        AlertDialog(
            onDismissRequest = { showPrivilegeKey = false },
            title = { Text(stringResource(R.string.privilege_key)) },
            text = { Field(stringResource(R.string.privilege_key), key, secret = true) { key = it } },
            confirmButton = {
                TextButton(enabled = key.isNotBlank() && !state.reconnecting, onClick = {
                    model.redeemPrivilegeKey(key)
                    showPrivilegeKey = false
                }) { Text(stringResource(R.string.redeem)) }
            },
            dismissButton = {
                TextButton(onClick = { showPrivilegeKey = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (showProfile) {
        AlertDialog(
            onDismissRequest = { showProfile = false },
            title = { Text(stringResource(R.string.my_status)) },
            text = {
                Column(Modifier.heightIn(max = 390.dp).verticalScroll(rememberScrollState())) {
                    Field(stringResource(R.string.new_nickname), newNickname) { newNickname = it }
                    TextButton(enabled = newNickname.isNotBlank(), onClick = {
                        model.updateNickname(newNickname)
                        showProfile = false
                    }) { Text(stringResource(R.string.change_nickname)) }
                    Field(stringResource(R.string.away_message), awayReason) { awayReason = it }
                    TextButton(onClick = { model.updateAway(awayReason); showProfile = false }) { Text(stringResource(R.string.set_away)) }
                    TextButton(onClick = { model.updateAway(null); showProfile = false }) { Text(stringResource(R.string.clear_away)) }
                    TextButton(onClick = { showProfile = false; contacts() }) { Text(stringResource(R.string.contacts)) }
                    TextButton(onClick = { showProfile = false; showRecordings = true }) {
                        Text(stringResource(R.string.voice_recordings))
                    }
                    TextButton(onClick = { showProfile = false; showAudioDiagnostics = true }) {
                        Text(stringResource(R.string.voice_diagnostics))
                    }
                    TextButton(onClick = { showProfile = false; showAudioSettings = true }) { Text(stringResource(R.string.transmission_mode)) }
                    TextButton(onClick = { showProfile = false; showNotificationSettings = true }) {
                        Text(stringResource(R.string.notifications))
                    }
                    TextButton(onClick = { showProfile = false; showTemporaryPasswords = true }) {
                        Text(stringResource(R.string.temporary_passwords))
                    }
                    TextButton(onClick = { showProfile = false; showTalkRequest = true }) {
                        Text(stringResource(R.string.talk_power))
                    }
                    TextButton(onClick = { showProfile = false; showOfflineMessages = true }) {
                        Text(stringResource(R.string.offline_messages))
                    }
                    TextButton(onClick = { showProfile = false; showPrivilegeKey = true }) { Text(stringResource(R.string.privilege_key)) }
                    serverInviteUrl(model.login.address)?.let { invite ->
                        TextButton(onClick = { shareInvite(context, invite) }) { Text(stringResource(R.string.share_invite)) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showProfile = false }) { Text(stringResource(R.string.close)) } },
        )
    }
    state.rooms.firstOrNull { it.id.toString() == selected }?.let { room ->
        ChannelDialog(model, room, !state.reconnecting, { selected = null },
            details = { member -> playbackMember = member; selected = null },
            join = { model.join(room.id, it) },
            edit = { action -> channelEdit = ChannelEditorTarget(room, action); selected = null },
            subscription = { model.setSubscription(room, it) },
            poke = model::sendPoke,
            share = serverInviteUrl(model.login.address, room.id)?.let { invite -> { shareInvite(context, invite) } },
            files = { password ->
                files = room to password
                selected = null
            },
            whisper = model::toggleWhisperTarget,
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
private fun Channels(model: ConnectionModel, state: Snapshot, select: (Room) -> Unit) {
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
                if (room.iconId != 0u) {
                    Box(Modifier.padding(end = 8.dp)) {
                        ServerArtwork(model.artworkKey(room.iconId), 18.dp, null) { model.icon(room.iconId) }
                    }
                }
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
    join: suspend (String) -> String?,
    edit: (ChannelEditorAction) -> Unit,
    details: (uniffi.opents_core.RoomMember) -> Unit,
    subscription: (Boolean) -> Unit,
    poke: (UShort, String, String) -> Unit,
    files: (String) -> Unit,
    share: (() -> Unit)?,
    whisper: (ULong?, String?, String) -> Unit,
    chat: (UShort, String, String) -> Unit,
) {
    var password by remember(room.id) { mutableStateOf("") }
    var joining by remember(room.id) { mutableStateOf(false) }
    var joinError by remember(room.id) { mutableStateOf<String?>(null) }
    val coroutine = rememberCoroutineScope()
    var pokeTarget by remember { mutableStateOf<uniffi.opents_core.RoomMember?>(null) }
    var pokeMessage by remember { mutableStateOf("") }
    if (pokeTarget != null) {
        val member = checkNotNull(pokeTarget)
        AlertDialog(
            onDismissRequest = { pokeTarget = null },
            title = { Text("Poke ${member.name}") },
            text = { Field(stringResource(R.string.message), pokeMessage) { pokeMessage = it } },
            confirmButton = { TextButton(enabled = online, onClick = {
                member.uid?.let { poke(member.clientId, it, pokeMessage) }
                pokeTarget = null
            }) { Text(stringResource(R.string.send)) } },
            dismissButton = { TextButton(onClick = { pokeTarget = null }) { Text(stringResource(R.string.cancel)) } },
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
                joinError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (joining) LinearProgressIndicator()
                room.memberDetails.forEach { member ->
                    HorizontalDivider()
                    TextButton(onClick = { details(member) }) {
                        Text(member.name, style = MaterialTheme.typography.titleSmall)
                    }
                    member.awayMessage?.let { Text(it) }
                    val uid = member.uid
                    if (uid != null && !member.isSelf) {
                        FlowRow {
                            TextButton(onClick = { chat(member.clientId, uid, member.name) }) { Text(stringResource(R.string.chat)) }
                            TextButton(enabled = online, onClick = { whisper(null, uid, member.name) }) { Text(stringResource(if (uid in model.whisperMembers) R.string.remove_whisper_target else R.string.whisper))
                            }
                            TextButton(enabled = online, onClick = { pokeMessage = ""; pokeTarget = member }) { Text(stringResource(R.string.poke)) }
                            TextButton(onClick = { model.toggleFriend(uid, member.name) }) {
                                Text(if (uid in model.friends) stringResource(R.string.remove_contact) else stringResource(R.string.add_contact))
                            }
                            TextButton(onClick = { model.toggleBlocked(uid) }) {
                                Text(if (uid in model.blockedUids) stringResource(R.string.unblock) else stringResource(R.string.block))
                            }
                        }
                    }
                }
                FlowRow {
                    TextButton(enabled = online && !joining, onClick = { edit(ChannelEditorAction.EDIT) }) {
                        Text(stringResource(R.string.edit_channel))
                    }
                    TextButton(enabled = online && !joining, onClick = { edit(ChannelEditorAction.CREATE) }) {
                        Text(stringResource(R.string.create_subchannel))
                    }
                    TextButton(enabled = online && !joining, onClick = { edit(ChannelEditorAction.MOVE) }) {
                        Text(stringResource(R.string.move_channel))
                    }
                    TextButton(enabled = online && !joining, onClick = { edit(ChannelEditorAction.DELETE) }) {
                        Text(stringResource(R.string.delete_channel))
                    }
                }
                if (room.passwordRequired) Field(stringResource(R.string.channel_password), password, secret = true) { password = it }
                TextButton(enabled = online, onClick = { whisper(room.id, null, room.name) }) { Text(stringResource(if (room.id in model.whisperChannels) R.string.remove_whisper_target else R.string.whisper_to_channel))
                }
                share?.let {
                    TextButton(onClick = it) { Text(stringResource(R.string.share_invite)) }
                }
                TextButton(enabled = online, onClick = { files(password) }) { Text(stringResource(R.string.channel_files)) }
                TextButton(enabled = online, onClick = { subscription(false) }) {
                    Text(if (room.subscribed) stringResource(R.string.unsubscribe) else stringResource(R.string.subscribe))
                }
                TextButton(enabled = online, onClick = { subscription(true) }) {
                    Text(if (room.subscribed) stringResource(R.string.unsubscribe_subtree) else stringResource(R.string.subscribe_subtree))
                }

            }
        },
        confirmButton = {
            TextButton(enabled = online && !joining, onClick = {
                joining = true
                joinError = null
                coroutine.launch {
                    try {
                        joinError = join(password)
                        if (joinError == null) close()
                    } catch (failure: kotlinx.coroutines.CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        joinError = failure.localizedMessage ?: "Unable to join the channel."
                    } finally {
                        joining = false
                    }
                }
            }) { Text(stringResource(R.string.join)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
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
            listOf(stringResource(R.string.channel), stringResource(R.string.server), directName).take(if (directUid == null) 2 else 3).forEachIndexed { index, name ->
                FilterChip(selected = target == index, onClick = { target = index }, label = {
                    Text(name, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }, modifier = if (index == 2) Modifier.weight(1f, fill = false) else Modifier)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll) {
            items(messages, key = { it.id.toString() }) { line ->
                ListItem(headlineContent = { Text(line.text) },
                    supportingContent = { Text(if (line.outgoing) stringResource(R.string.you) else line.sender) })
            }
        }
        if (!atEnd && messages.isNotEmpty()) {
            TextButton(onClick = { coroutine.launch { scroll.animateScrollToItem(messages.lastIndex) } }) {
                Text(stringResource(R.string.jump_to_latest))
            }
        }
        if (target == 2 && direct == null) Text(stringResource(R.string.member_unavailable))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { model.editDraft(scope, it) },
                label = { Text(stringResource(R.string.message)) },
                modifier = Modifier.weight(1f),
                maxLines = 4,
            )
            Button(enabled = scope != null && !state.reconnecting && draft.isNotBlank() && !model.isSending(scope) &&
                (target != 2 || direct != null), onClick = {
                scope?.let { model.send(it, draft) }
            }) { Text(stringResource(R.string.send)) }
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
    }) { Text(if (model.sharingMicrophone) stringResource(R.string.mute_microphone) else stringResource(R.string.enable_microphone)) }
}

@Composable
private fun PushToTalk(model: ConnectionModel, whisper: Boolean) {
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
        modifier = Modifier.border(1.dp, color.outline, shape).pointerInput(allowed, whisper, model.whisperChannels, model.whisperMembers) {
            if (!allowed) return@pointerInput
            detectTapGestures(onPress = {
                if (!hasPermission()) {
                    permission.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                    model.beginTalk(whisper)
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
                    else if (hasPermission()) model.beginTalk(whisper)
                    else permission.launch(Manifest.permission.RECORD_AUDIO)
                    true
                }
            }
        },
    ) {
        Text(when {
            model.sharingMicrophone -> stringResource(R.string.talking)
            current?.audioSupported == false -> stringResource(R.string.unsupported_codec)
            whisper -> stringResource(R.string.hold_to_whisper)
            else -> stringResource(R.string.hold_to_talk)
        }, Modifier.padding(12.dp))
    }
}

@Composable
internal fun Field(label: String, value: String, secret: Boolean = false, edit: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = edit, label = { Text(label) },
        modifier = Modifier.fillMaxWidth(), singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}

private fun shareInvite(context: android.content.Context, invite: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, invite)
    context.startActivity(Intent.createChooser(send, null))
}
