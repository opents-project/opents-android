package org.opents.android

import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import uniffi.opents_core.ChatScope
import uniffi.opents_core.Room
import uniffi.opents_core.RoomMember
import uniffi.opents_core.Snapshot

class MainActivity : ComponentActivity() {
    private val hub by viewModels<ConnectionHub>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null || intent.action == ClientNotifications.EVENT_ACTION) {
            receiveIntent(intent)
        }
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
        receiveIntent(intent)
    }

    private fun receiveIntent(intent: Intent) {
        when (intent.action) {
            ClientNotifications.EVENT_ACTION ->
                ClientNotifications(application).receive(intent)?.let(hub::receiveNotification)
            VoiceSessionService.OPEN_CONNECTION -> intent.voiceNotificationTarget()?.let(hub::openVoiceNotification)
            VoiceSessionService.OPEN_TALK -> intent.voiceNotificationTarget()?.let(hub::openTalkFromNotification)
            VoiceSessionService.CONFIRM_DISCONNECT_CONNECTION -> intent.voiceDisconnectRequest()?.let(hub::askVoiceDisconnect)
            else -> intent.dataString?.let(hub::receiveInvite)
        }
    }

    override fun onStart() {
        super.onStart()
        hub.setVisible(true)
    }

    override fun onResume() {
        super.onResume()
        (application as OpenTsApplication).voiceActivityResumed = true
        hub.selected.model.resumeForegroundVoice()
    }

    override fun onPause() {
        (application as OpenTsApplication).voiceActivityResumed = false
        hub.selected.model.pauseTransientVoice(keepMicrophonePermissionRequest = true)
        super.onPause()
    }

    override fun onStop() {
        hub.setVisible(false)
        super.onStop()
    }
}

private enum class ServerPanel {
    MY_IDENTITY, NICKNAME, INBOX, TALK, TALK_POWER_REQUEST,
    ADMIN, TEMPORARY_PASSWORDS, PRIVILEGE_KEY,
}

private enum class ConnectedMenu { MAIN, BOOKMARKS, SWITCH_BOOKMARK, PROFILE, INVITE, ADMIN }

private val roomManagementActions = listOf(
    R.string.edit_room to RoomEditorAction.EDIT,
    R.string.create_subroom to RoomEditorAction.CREATE,
    R.string.move_room to RoomEditorAction.MOVE,
    R.string.delete_room to RoomEditorAction.DELETE,
)

@Composable
private fun ConnectionMenuBookmarks(library: BookmarkLibrary, back: () -> Unit, connect: (Bookmark) -> Unit) {
    var selectedFolder by remember { mutableStateOf<String?>(null) }
    val choices = library.connectionChoices()
    val folder = selectedFolder?.takeIf { it in choices.folders }
    ConnectedMenuBack { if (folder == null) back() else selectedFolder = null }
    if (folder != null) {
        choices.members(folder).forEach { BookmarkMenuItem(it, connect) }
    } else {
        if (choices.root.isEmpty()) ConnectedMenuItem(R.string.empty_bookmarks, R.drawable.ic_menu_bookmark, enabled = false) {}
        for (row in choices.root) when (row) {
            is BookmarkRow.Server -> BookmarkMenuItem(row.bookmark, connect)
            is BookmarkRow.Folder -> DropdownMenuItem(
                text = { Text(row.name) },
                leadingIcon = { HomeIcon(R.drawable.ic_bookmark_folder) },
                trailingIcon = { HomeIcon(R.drawable.ic_menu_chevron) },
                onClick = { selectedFolder = row.name },
            )
        }
    }
}

@Composable
private fun BookmarkMenuItem(bookmark: Bookmark, connect: (Bookmark) -> Unit) {
    DropdownMenuItem(
        text = { Text(bookmark.name) },
        leadingIcon = { HomeIcon(R.drawable.ic_menu_bookmark) },
        onClick = { connect(bookmark) },
    )
}

@Composable
private fun ConnectedMenuItem(
    label: Int, icon: Int, enabled: Boolean = true, opensSubmenu: Boolean = false,
    destructive: Boolean = false, onClick: () -> Unit,
) {
    val colors = if (destructive) {
        val error = MaterialTheme.colorScheme.error
        MenuDefaults.itemColors(textColor = error, leadingIconColor = error)
    } else MenuDefaults.itemColors()
    val submenu = if (opensSubmenu) stringResource(R.string.connected_submenu) else null
    DropdownMenuItem(
        modifier = if (submenu != null) Modifier.semantics { stateDescription = submenu } else Modifier,
        text = { Text(stringResource(label)) },
        leadingIcon = { Icon(painterResource(icon), contentDescription = null) },
        trailingIcon = if (opensSubmenu) {
            { Icon(painterResource(R.drawable.ic_menu_chevron), contentDescription = null) }
        } else null,
        enabled = enabled,
        colors = colors,
        onClick = onClick,
    )
}

@Composable
private fun ConnectedMenuBack(onClick: () -> Unit) {
    ConnectedMenuItem(R.string.connected_menu_back, R.drawable.ic_mail_back, onClick = onClick)
    HorizontalDivider()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenTS(hub: ConnectionHub) {
    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        val split = if (maxWidth >= connectionSplitMinimumWidth) {
            ConnectionSplit(maxWidth, { hub.sidebarFraction }, hub::resizeSidebar, hub::saveSidebarWidth)
        } else null
        val keyboard = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current)
        val shortInput = keyboard > 0 && maxHeight - with(androidx.compose.ui.platform.LocalDensity.current) {
            keyboard.toDp()
        } < 280.dp
        OpenTSContent(hub, split, shortInput)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenTSContent(hub: ConnectionHub, split: ConnectionSplit?, shortInput: Boolean) {
    val wide = split != null
    val selected = hub.selected
    val model = selected.model
    val context = LocalContext.current
    val tabState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val updates: UpdateModel = viewModel()
    VoiceSessionNotifications(hub)
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var requestedPanel by rememberSaveable(selected.id) { mutableStateOf<ServerPanel?>(null) }
    var talkFullScreen by rememberSaveable(selected.id, model.active) { mutableStateOf(false) }
    model.hostMessagePrompt?.takeUnless { it in model.hostMessagePreferences }?.let { prompt ->
        var ignore by remember(prompt.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.host_message)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(prompt.server, style = MaterialTheme.typography.labelLarge)
                    Text(prompt.message, Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()))
                    Row(
                        Modifier.fillMaxWidth().toggleable(
                            value = ignore, role = Role.Checkbox, onValueChange = { ignore = it },
                        ).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Checkbox(checked = ignore, onCheckedChange = null)
                        Text(stringResource(R.string.ignore_host_message))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { model.acknowledgeHostMessage(prompt, ignore) }) {
                    Text(stringResource(R.string.confirm_host_message))
                }
            },
        )
    }
    var awayEditor by remember { mutableStateOf(false) }
    var showContacts by rememberSaveable { mutableStateOf(false) }
    var showClientDiagnostics by rememberSaveable { mutableStateOf(false) }
    var manageConnectedBookmarks by rememberSaveable(selected.id, model.active) { mutableStateOf(false) }
    val openTalkRequest = hub.openTalkRequest
    LaunchedEffect(openTalkRequest, selected.id) {
        if (openTalkRequest != null && hub.consumeOpenTalkRequest(openTalkRequest)) {
            showSettings = false
            showContacts = false
            showClientDiagnostics = false
            awayEditor = false
            manageConnectedBookmarks = false
            hub.dismissConnectionDraft()
            requestedPanel = ServerPanel.TALK
        }
    }
    val event = hub.notificationEvent
    val connectedEvent = event?.takeIf { model.active && it.connection == model.notificationConnection }
    val chatEvent = connectedEvent?.takeIf {
        it.kind.isChat && model.chatThreads[it.chatKey]?.messages?.any { message ->
            message.id == it.chatMessageId
        } == true
    }
    val pokeReply = connectedEvent?.takeIf { it.kind == NotificationKind.POKE && it.chatKey != null }
    val talkEvent = connectedEvent?.takeIf { it.kind == NotificationKind.TALK_GROUP }
    val snackbar = remember(selected.id) { SnackbarHostState() }
    val app = context.applicationContext as OpenTsApplication
    val endedConnection = hub.endedConnection
    LaunchedEffect(endedConnection, snackbar) {
        if (endedConnection != null) {
            val (id, message) = endedConnection
            tabState.removeState(id)
            if (message != null) snackbar.showSnackbar(message)
            hub.dismissEndedConnection(id)
        }
    }
    LaunchedEffect(selected.id, model.error, model.errorSequence, model.active) {
        if (model.active) model.error?.let { snackbar.showSnackbar(it) }
    }
    val voiceError = model.voiceErrorLabel?.let { stringResource(it) }
    LaunchedEffect(selected.id, voiceError) {
        if (voiceError != null) snackbar.showSnackbar(voiceError)
    }
    fun closeTab(id: Long) {
        hub.close(id)
        tabState.removeState(id)
    }
    val connectionRows: @Composable () -> Unit = {
        if (wide && hub.tabs.size > 1) {
            hub.tabs.forEachIndexed { index, tab ->
                key(tab.id) {
                    ConnectionTabRow(connectionSwitcherLabel(hub.tabs, index), selected.id == tab.id, tab.model.chatUnreadCount) {
                        hub.select(tab.id)
                    }
                }
            }
        }
    }
    val serverMenu: @Composable () -> Unit = {
        CompactConnectionMenu(hub.tabs, selected, hub::select, hub::openConnectionDraft) {
            closeTab(selected.id)
        }
    }
    val suggestedBookmarkName: (String) -> String = { address ->
        val endpoint = parseServerInvite(address)?.login?.address
            ?: address.trim().substringBefore('?').substringBefore('#')
        hub.tabs.firstNotNullOfOrNull { tab ->
            tab.model.currentConnectionBookmark()?.takeIf {
                it.login.address.equals(endpoint, ignoreCase = true)
            }?.name
        } ?: endpoint
    }
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            if (!talkFullScreen && !(model.active && shortInput)) Column {
                if (model.active) TopAppBar(
                    title = {
                        if (wide) {
                            Text(connectionTabLabel(selected, hub.tabs.indexOf(selected)),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else serverMenu()
                    },
                    actions = {
                        var menu by remember(selected.id) { mutableStateOf<ConnectedMenu?>(null) }
                        val state = model.snapshot
                        val ready = state?.currentRoom != null && !state.reconnecting
                        val self = state?.selfMember()
                        val currentRoom = state?.rooms?.firstOrNull { it.id == state.currentRoom }
                        val address = model.login.address
                        val serverInvite = if (ready) serverInviteUrl(address) else null
                        fun openPanel(panel: ServerPanel) {
                            menu = null
                            requestedPanel = panel
                        }
                        if (wide) IconButton(onClick = hub::openConnectionDraft) {
                            HomeIcon(R.drawable.ic_home_add, stringResource(R.string.new_connection))
                        }
                        // Keep the title and action targets stationary when a poke arrives.
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { PokeButton(hub.pokes) }
                        val away = model.manuallyAway
                        IconButton(onClick = {
                            when {
                                away -> model.updateAway(null)
                                model.awayPreferences.promptsForReason -> awayEditor = true
                                else -> model.updateAway(model.lastAwayReason())
                            }
                        }) {
                            HomeIcon(
                                if (away) R.drawable.ic_tree_away else R.drawable.ic_away_available,
                                stringResource(if (away) R.string.clear_away else R.string.set_away),
                            )
                        }
                        Box {
                            IconButton(onClick = { menu = ConnectedMenu.MAIN }) {
                                HomeIcon(R.drawable.ic_home_more, stringResource(R.string.home_more))
                            }
                            DropdownMenu(menu != null, onDismissRequest = { menu = null }) {
                                when (menu) {
                                    ConnectedMenu.MAIN -> {
                                        ConnectedMenuItem(R.string.bookmarks, R.drawable.ic_menu_bookmark, opensSubmenu = true) {
                                            menu = ConnectedMenu.BOOKMARKS
                                        }
                                        ConnectedMenuItem(R.string.connected_profile, R.drawable.ic_menu_identity, opensSubmenu = true) {
                                            menu = ConnectedMenu.PROFILE
                                        }
                                        if (serverInvite != null) {
                                            ConnectedMenuItem(R.string.invite, R.drawable.ic_menu_link, opensSubmenu = true) {
                                                menu = ConnectedMenu.INVITE
                                            }
                                        }
                                        ConnectedMenuItem(R.string.server_management, R.drawable.ic_home_server, enabled = ready, opensSubmenu = true) {
                                            menu = ConnectedMenu.ADMIN
                                        }
                                        HorizontalDivider()
                                        ConnectedMenuItem(R.string.home_local_contacts, R.drawable.ic_menu_contacts) {
                                            menu = null
                                            showContacts = true
                                        }
                                        ConnectedMenuItem(R.string.connected_offline_messages, R.drawable.ic_menu_envelope, enabled = ready) {
                                            openPanel(ServerPanel.INBOX)
                                        }
                                        HorizontalDivider()
                                        ConnectedMenuItem(R.string.app_settings, R.drawable.ic_menu_settings) {
                                            menu = null
                                            showSettings = true
                                        }
                                        ConnectedMenuItem(R.string.client_diagnostics, R.drawable.ic_menu_diagnostics) {
                                            menu = null
                                            showClientDiagnostics = true
                                        }
                                        if (wide) {
                                            HorizontalDivider()
                                            ConnectedMenuItem(R.string.disconnect, R.drawable.ic_menu_disconnect, destructive = true) {
                                                menu = null
                                                closeTab(selected.id)
                                            }
                                        }
                                    }
                                    ConnectedMenu.BOOKMARKS -> {
                                        ConnectedMenuBack { menu = ConnectedMenu.MAIN }
                                        ConnectedMenuItem(R.string.home_bookmark_management, R.drawable.ic_bookmark_reorder) {
                                            menu = null
                                            manageConnectedBookmarks = true
                                        }
                                        ConnectedMenuItem(R.string.save_current_connection_bookmark, R.drawable.ic_menu_bookmark_add, enabled = ready) {
                                            menu = null
                                            model.currentConnectionBookmark()?.let { model.openBookmarkEditor(it, create = true) }
                                        }
                                        ConnectedMenuItem(R.string.connected_switch_bookmark, R.drawable.ic_menu_bookmark, opensSubmenu = true) {
                                            menu = ConnectedMenu.SWITCH_BOOKMARK
                                        }
                                    }
                                    ConnectedMenu.PROFILE -> {
                                        ConnectedMenuBack { menu = ConnectedMenu.MAIN }
                                        ConnectedMenuItem(R.string.change_nickname, R.drawable.ic_mail_compose, enabled = ready && self != null) {
                                            openPanel(ServerPanel.NICKNAME)
                                        }
                                        ConnectedMenuItem(R.string.my_identity, R.drawable.ic_menu_identity, enabled = state?.currentRoom != null) {
                                            openPanel(ServerPanel.MY_IDENTITY)
                                        }
                                        if (ready && self != null && currentRoom?.audioSupported == true) {
                                            if (self.talkPowerRequest != null) {
                                                ConnectedMenuItem(R.string.cancel_talk_power_request, R.drawable.ic_tree_request) {
                                                    menu = null
                                                    model.requestTalkPower(null)
                                                }
                                            } else if (!currentRoom.mayTransmit()) {
                                                ConnectedMenuItem(R.string.request_talk_power, R.drawable.ic_tree_request) {
                                                    openPanel(ServerPanel.TALK_POWER_REQUEST)
                                                }
                                            }
                                        }
                                    }
                                    ConnectedMenu.ADMIN -> {
                                        ConnectedMenuBack { menu = ConnectedMenu.MAIN }
                                        ConnectedMenuItem(R.string.connected_admin_tools, R.drawable.ic_home_server, enabled = ready) {
                                            openPanel(ServerPanel.ADMIN)
                                        }
                                        ConnectedMenuItem(R.string.use_privilege_key, R.drawable.ic_menu_key, enabled = ready) {
                                            openPanel(ServerPanel.PRIVILEGE_KEY)
                                        }
                                        ConnectedMenuItem(R.string.temporary_server_passwords, R.drawable.ic_menu_clock, enabled = ready) {
                                            openPanel(ServerPanel.TEMPORARY_PASSWORDS)
                                        }
                                    }
                                    ConnectedMenu.INVITE -> {
                                        ConnectedMenuBack { menu = ConnectedMenu.MAIN }
                                        if (serverInvite == null) {
                                            Text(stringResource(R.string.operation_connection_unavailable), Modifier.padding(16.dp))
                                        } else {
                                            ConnectedMenuItem(R.string.copy_server_invite, R.drawable.ic_menu_link) {
                                                menu = null
                                                copyPublicText(context, R.string.copy_server_invite, serverInvite)
                                            }
                                            if (currentRoom != null) {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.copy_room_invite_named, currentRoom.name),
                                                        maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                                    leadingIcon = { HomeIcon(R.drawable.ic_menu_link) },
                                                    onClick = {
                                                        menu = null
                                                        copyRoomInvite(context, model, state, currentRoom, global = true)
                                                    },
                                                )
                                            }
                                            ConnectedMenuItem(R.string.share_server_invite, R.drawable.ic_diagnostics_share) {
                                                menu = null
                                                shareInvite(context, serverInvite)
                                            }
                                        }
                                    }
                                    ConnectedMenu.SWITCH_BOOKMARK -> {
                                        ConnectionMenuBookmarks(model.bookmarkLibrary, back = { menu = ConnectedMenu.BOOKMARKS }) { bookmark ->
                                            menu = null
                                            hub.connectBookmark(bookmark)
                                        }
                                    }
                                    null -> Unit
                                }
                            }
                        }
                    },
                )
                if (model.active && app.showVoiceServiceWarning) {
                    VoiceServiceWarning(app::dismissVoiceServiceWarning)
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            tabState.SaveableStateProvider(selected.id) {
                if (model.active) {
                    Connected(model, split, connectionRows, hub.tabs.size > 1, shortInput, { closeTab(selected.id) }, requestedPanel, { requestedPanel = null },
                        chatEvent ?: pokeReply ?: talkEvent, hub::dismissNotification, hub.tabs.map { it.model },
                        talkFullScreen, { expanded ->
                            if (expanded) {
                                model.setVoiceControlsVisible(false)
                                model.endTalk()
                            } else if (talkFullScreen) {
                                val notice = when (model.transmissionMode) {
                                    TransmissionMode.VOICE_ACTIVATION -> R.string.talk_return_automatic
                                    TransmissionMode.CONTINUOUS -> R.string.talk_return_continuous
                                    else -> null
                                }
                                if (notice != null) android.widget.Toast.makeText(context, notice,
                                    android.widget.Toast.LENGTH_SHORT).show()
                            }
                            talkFullScreen = expanded
                        }) {
                        if (hub.windowVisible) PokeBanner(hub)
                    }
                } else Connections(
                    model, { showContacts = true }, hub::openConnectionDraft, connectionRows, split,
                    multipleConnections = hub.tabs.size > 1,
                    compactTitle = serverMenu.takeIf { !wide && hub.tabs.size > 1 },
                    diagnostics = { showClientDiagnostics = true },
                    settings = { showSettings = true },
                    connectBookmark = hub::connectBookmark,
                    connectLogin = hub::connectLogin,
                    suggestedBookmarkName = suggestedBookmarkName,
                )
            }
        }
    }
    model.reconnectPrompt?.takeUnless { it.background || hub.connectionDraft != null }?.let { prompt ->
        key(prompt) {
            ConnectionDialog(wide, { prompt.background = true }) {
                ConnectionProgress(model.connectingAddress, cancel = {
                    if (hub.selectedId == selected.id && model.reconnectPrompt === prompt && !prompt.background) {
                        closeTab(selected.id)
                    }
                }, prompt = prompt)
            }
        }
    }
    PokeSheet(hub)
    hub.connectionDraft?.let { draft ->
        key(draft) {
            NewConnectionDraft(draft, model.bookmarkLibrary, wide, hub::dismissConnectionDraft, suggestedBookmarkName,
                saveBookmark = { bookmark -> model.updateBookmarks { it.save(bookmark, null) } })
        }
    }
    if (awayEditor) {
        AwayReasonDialog(model.lastAwayReason(), onCancel = { awayEditor = false }) { reason, skip ->
            awayEditor = false
            model.updateAway(reason, skipFuturePrompt = skip)
        }
    }
    if (manageConnectedBookmarks) {
        BookmarkManagement(model, close = { manageConnectedBookmarks = false })
    }
    model.bookmarkEdit?.let { edit ->
        key(edit.original.id) { BookmarkEditor(model, edit) }
    }
    if (showSettings) SettingsScreen(model, updates) { showSettings = false }
    if (showContacts) ContactsDialog(model) { showContacts = false }
    if (showClientDiagnostics) ClientDiagnosticsScreen(model.clientDiagnostics) { showClientDiagnostics = false }
    if (event != null && event != chatEvent && event != pokeReply && event != talkEvent) {
        AlertDialog(
            onDismissRequest = hub::dismissNotification,
            title = { Text(event.heading.ifBlank { stringResource(event.kind.title) }) },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (event.server.isNotBlank()) Text(event.server, style = MaterialTheme.typography.labelMedium)
                    Text(event.message.ifBlank {
                        stringResource(if (event.kind == NotificationKind.POKE) R.string.poked_you else event.kind.title)
                    })
                }
            },
            confirmButton = { TextButton(onClick = hub::dismissNotification) { Text(stringResource(R.string.close)) } },
        )
    }
    hub.voiceDisconnectConfirmation?.let { confirmation ->
        AlertDialog(
            onDismissRequest = { hub.dismissVoiceDisconnect(confirmation.request) },
            title = { Text(stringResource(R.string.confirm_voice_disconnect, confirmation.server)) },
            text = if (confirmation.duplicateServer || confirmation.otherConnectedCount > 0) {
                {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (confirmation.duplicateServer) {
                            val number = stringResource(R.string.connection_tab, confirmation.connectionNumber)
                            Text(listOfNotNull(number, confirmation.nickname, confirmation.room).joinToString(" · "))
                        }
                        val others = confirmation.otherConnectedCount
                        if (others > 0) {
                            Text(pluralStringResource(R.plurals.voice_disconnect_other_connections, others, others))
                        }
                    }
                }
            } else null,
            confirmButton = {
                TextButton(onClick = { hub.confirmVoiceDisconnect(confirmation.request) }) {
                    Text(stringResource(R.string.disconnect), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { hub.dismissVoiceDisconnect(confirmation.request) }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun VoiceServiceWarning(dismiss: () -> Unit) {
    val context = LocalContext.current
    var settingsUnavailable by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (settingsUnavailable) R.string.background_settings_unavailable
                    else R.string.background_voice_unavailable),
                modifier = Modifier.weight(1f).padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
            )
            IconButton(onClick = {
                val settings = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", context.packageName, null))
                try {
                    context.startActivity(settings)
                } catch (_: android.content.ActivityNotFoundException) {
                    settingsUnavailable = true
                } catch (_: SecurityException) {
                    settingsUnavailable = true
                }
            }) {
                HomeIcon(R.drawable.ic_menu_settings, stringResource(R.string.microphone_test_settings))
            }
            IconButton(onClick = dismiss) {
                HomeIcon(R.drawable.ic_search_clear, stringResource(R.string.close))
            }
        }
    }
}

@Composable
private fun connectionTabLabel(tab: ConnectionTab, index: Int): String =
    tab.model.snapshot?.server?.takeIf(String::isNotBlank)
        ?: tab.model.connectingAddress.takeIf(String::isNotBlank)
        ?: stringResource(R.string.connection_tab, index + 1)

@Composable
internal fun connectionSwitcherLabel(tabs: List<ConnectionTab>, index: Int): String {
    val tab = tabs[index]
    val label = connectionTabLabel(tab, index)
    val duplicate = tabs.withIndex().any { (otherIndex, other) ->
        otherIndex != index && connectionTabLabel(other, otherIndex) == label
    }
    if (!duplicate) return label
    val uid = tab.model.snapshot?.identityUid?.takeIf(String::isNotBlank)
    val identity = uid?.let { tab.model.identityAliases[it] ?: it.takeLast(8) }
    val indexed = stringResource(R.string.connection_duplicate_label, index + 1, label)
    return if (identity == null) indexed else "$indexed · $identity"
}

private fun ConnectionModel.connectionSubtitle(): String? {
    val state = snapshot ?: return null
    val room = state.rooms.firstOrNull { it.id == state.currentRoom }?.name
    val profile = identityAliases[state.identityUid]?.takeIf { it.isNotBlank() } ?: state.selfMember()?.name
    return listOfNotNull(room, profile).filter(String::isNotBlank).joinToString(" · ").ifBlank { null }
}

@Composable
private fun CompactConnectionMenu(
    tabs: List<ConnectionTab>,
    current: ConnectionTab,
    select: (Long) -> Unit,
    add: () -> Unit,
    disconnect: () -> Unit,
) {
    var open by remember(current.id) { mutableStateOf(false) }
    val showsSwitcher = tabs.size > 1
    val label = connectionTabLabel(current, tabs.indexOf(current))
    val repeated = tabs.withIndex().any { (i, tab) -> current != tab && label == connectionTabLabel(tab, i) }
    val title = if (repeated) stringResource(R.string.connection_duplicate_label, tabs.indexOf(current) + 1, label) else label
    Box {
        TextButton(onClick = { open = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Column(Modifier.weight(1f, fill = false)) {
                Text(title, style = if (showsSwitcher) MaterialTheme.typography.titleMedium
                    else MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (showsSwitcher) current.model.connectionSubtitle()?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, overflow = TextOverflow.Ellipsis)
                }
            }
            HomeIcon(R.drawable.ic_home_expand)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.width(320.dp)) {
            if (showsSwitcher) {
                tabs.forEachIndexed { index, tab ->
                    val model = tab.model
                    val state = model.snapshot
                    val selected = tab.id == current.id
                    val displayLabel = connectionSwitcherLabel(tabs, index)
                    val currentRoom = state?.currentRoom
                    val status = when {
                        state?.reconnecting == true -> stringResource(R.string.reconnecting)
                        currentRoom != null -> model.connectionSubtitle()
                        model.active -> stringResource(R.string.connecting)
                        model.connectionFailure != null -> stringResource(R.string.diagnostics_connection_failed)
                        else -> null
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        DropdownMenuItem(
                            modifier = Modifier.weight(1f).semantics { this.selected = selected },
                            text = {
                                Column {
                                    Text(displayLabel, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        color = if (selected) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                                    status?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            },
                            trailingIcon = if (model.chatUnreadCount > 0) {
                                { Badge { Text(model.chatUnreadCount.toString()) } }
                            } else null,
                            onClick = { open = false; select(tab.id) },
                        )

                    }
                }
                HorizontalDivider()
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.new_connection)) },
                leadingIcon = { HomeIcon(R.drawable.ic_home_add) }, onClick = { open = false; add() })
            if (current.model.active) DropdownMenuItem(
                text = { Text(stringResource(if (showsSwitcher) R.string.disconnect_current_connection else R.string.disconnect)) },
                onClick = { open = false; disconnect() },
            )
        }
    }
}

@Composable
private fun ConnectionTabRow(label: String, selected: Boolean, unread: Int, select: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().selectable(selected, role = Role.Tab, onClick = select)
            .heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (unread > 0) Badge { Text(unread.toString()) }
        }
    }
}

@Composable
private fun Connections(
    model: ConnectionModel,
    contacts: () -> Unit,
    newConnection: () -> Unit,
    tabs: @Composable () -> Unit,
    split: ConnectionSplit?,
    multipleConnections: Boolean,
    compactTitle: (@Composable () -> Unit)?,
    diagnostics: () -> Unit,
    settings: () -> Unit,
    connectBookmark: (Bookmark) -> Unit,
    connectLogin: (Login) -> Unit,
    suggestedBookmarkName: (String) -> String,
) {
    val login = model.login
    var advanced by rememberSaveable { mutableStateOf(false) }
    var managingBookmarks by rememberSaveable { mutableStateOf(false) }
    var showIdentities by rememberSaveable { mutableStateOf(false) }
    var showMicrophone by rememberSaveable { mutableStateOf(false) }
    val importIdentity = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(model::importIdentity)
    }
    var exportIdentityUid by rememberSaveable { mutableStateOf<String?>(null) }
    val exportIdentity = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let { model.exportIdentity(it, exportIdentityUid) }
    }
    ConnectionLanding(model, split,
        newConnection = newConnection, tabs = tabs, compactTitle = compactTitle,
        multipleConnections = multipleConnections,
        openAudioSettings = { showMicrophone = true },
        editFailedConnection = {
            advanced = true
            model.editFailedConnection()
        },
        settings = settings,
        manageBookmarks = { managingBookmarks = true; model.showConnectionForm = false },
        identities = { showIdentities = true },
        contacts = contacts,
        diagnostics = diagnostics,
        connectBookmark = connectBookmark,
    ) {
        ConnectionLoginFields(model, advanced, { advanced = !advanced },
            connect = { connectLogin(login) }, suggestedBookmarkName = suggestedBookmarkName,
            save = { bookmark ->
                model.updateBookmarks { it.save(bookmark, null) }
                model.showConnectionForm = false
            })
    }
    if (showMicrophone) MicrophoneTestScreen(model) { showMicrophone = false }
    if (showIdentities) {
        AlertDialog(
            onDismissRequest = { showIdentities = false },
            title = { Text(stringResource(R.string.my_identities)) },
            text = {
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    IdentityPicker(model)
                    val uid = (model.login.identityUid ?: model.defaultIdentityUid)?.takeIf {
                        it == model.defaultIdentityUid || it in model.identityUids
                    }
                    if (uid != null) {
                        val saved = model.identityAliases[uid].orEmpty()
                        var alias by rememberSaveable(uid, saved) { mutableStateOf(saved) }
                        SelectionContainer {
                            Text(stringResource(R.string.identity_uid_value, uid), style = MaterialTheme.typography.bodySmall)
                        }
                        Field(stringResource(R.string.identity_alias), alias) { alias = it }
                        TextButton(enabled = alias.trim() != saved, onClick = { model.renameIdentity(uid, alias) }) {
                            Text(stringResource(R.string.save_identity_alias))
                        }
                    }
                    Text(stringResource(R.string.export_identity_warning))
                    TextButton(enabled = uid != null, onClick = {
                        exportIdentityUid = model.login.identityUid
                        exportIdentity.launch("OpenTS-identity.ini")
                    }) { Text(stringResource(R.string.export_identity)) }
                }
            },
            confirmButton = {
                TextButton(onClick = { importIdentity.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.import_identity)) }
            },
            dismissButton = { TextButton(onClick = { showIdentities = false }) { Text(stringResource(R.string.close)) } },
        )
    }
    if (managingBookmarks) BookmarkManagement(model, close = { managingBookmarks = false })
}

@Composable
private fun ConnectionLoginFields(
    model: ConnectionModel,
    advanced: Boolean,
    toggleAdvanced: () -> Unit,
    connect: () -> Unit,
    suggestedBookmarkName: (String) -> String,
    save: (Bookmark) -> Unit,
    close: (() -> Unit)? = null,
) {
    val login = model.login
    val update: (Login) -> Unit = { model.login = it }
    val focus = remember { FocusRequester() }
    var saving by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    val link = login.address.requiresInviteParsing
    LaunchedEffect(Unit) {
        if (login.address.isBlank()) focus.requestFocus()
    }
    OutlinedTextField(login.address, {
        model.editConnectionAddress(it)
        saving = false
    }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text(stringResource(R.string.address_or_invite)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true)
    if (link) {
        Button(onClick = { model.prepareConnection() }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.continue_connection))
        }
        if (close != null) TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
        return
    }
    Field(stringResource(R.string.nickname), login.nickname,
        hint = if (login.nickname.hasShortNickname()) stringResource(R.string.connection_nickname_hint) else null,
    ) { update(login.copy(nickname = it)) }
    val identity = login.identityUid
    val missingIdentity = identity != null && identity != model.defaultIdentityUid && identity !in model.identityUids
    TextButton(onClick = toggleAdvanced) {
        Text(stringResource(R.string.connection_options))
        if (!advanced && !missingIdentity && identity != null && identity != model.defaultIdentityUid) {
            Text(model.identityAliases[identity] ?: identity, Modifier.weight(1f, fill = false), maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        HomeIcon(R.drawable.ic_home_expand)
    }
    if (!advanced && !missingIdentity && login.room.isNotBlank()) {
        Text(stringResource(R.string.chat_room_to, login.room), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (advanced || missingIdentity) {
        Field(stringResource(R.string.server_password), login.password, secret = true) { update(login.copy(password = it)) }
        Field(stringResource(R.string.default_room), login.room) { update(login.copy(room = it)) }
        Field(stringResource(R.string.room_password), login.roomPassword, secret = true) { update(login.copy(roomPassword = it)) }
        IdentityPicker(model, login.identityUid, model::selectIdentity)
    }
    if (saving) {
        Field(stringResource(R.string.name), name) { name = it }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { saving = false }) { Text(stringResource(R.string.cancel)) }
            Button(onClick = { save(Bookmark(name.trim(), login.copy(address = login.address.trim()))) },
                enabled = name.isNotBlank() && login.address.isNotBlank()) { Text(stringResource(R.string.save)) }
        }
    } else {
        Button(onClick = connect, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
            enabled = login.address.isNotBlank() && login.nickname.isNotBlank()) {
            Text(stringResource(R.string.connect))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = {
                name = suggestedBookmarkName(login.address)
                saving = true
            }, enabled = login.address.isNotBlank()) { Text(stringResource(R.string.save_bookmark)) }
            if (close != null) TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewConnectionDraft(
    model: ConnectionModel,
    library: BookmarkLibrary,
    wide: Boolean,
    close: () -> Unit,
    suggestedBookmarkName: (String) -> String,
    saveBookmark: (Bookmark) -> Unit,
) {
    val login = model.login
    val update: (Login) -> Unit = { model.login = it }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val content: @Composable () -> Unit = {
        val failure = model.connectionFailure
        if (model.active) {
            ConnectionProgress(model.connectingAddress, close)
        } else if (failure != null) {
            ConnectionFailureContent(model, failure, edit = {
                advanced = true
                model.editFailedConnection()
            }, cancel = close)
        } else if (model.showConnectionForm || library.connectionChoices().bookmarks.isEmpty()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.new_connection), style = MaterialTheme.typography.headlineSmall)
                model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                ConnectionLoginFields(model, advanced, { advanced = !advanced }, connect = model::connect,
                    suggestedBookmarkName = suggestedBookmarkName, close = close,
                    save = { bookmark -> saveBookmark(bookmark); close() })
            }
        } else {
            NewConnectionChoices(library, login.address, model::editConnectionAddress,
                choose = { bookmark ->
                    update(model.bookmarkLogin(bookmark))
                    model.connect()
                },
                continueManually = { model.prepareConnection() },
                error = model.error,
                close = close,
            )
        }
    }
    ConnectionDialog(wide, close, content)
}

internal fun retryStatusLabel(offline: Boolean, retryInSeconds: UInt): Int = when {
    offline -> R.string.reconnect_offline
    retryInSeconds == 0u -> R.string.reconnect_attempting
    else -> R.string.reconnect_next
}

@Composable
private fun ConnectionProgress(address: String, cancel: () -> Unit, prompt: ReconnectPrompt? = null) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator()
        Text(address, style = MaterialTheme.typography.titleLarge)
        Text(stringResource(if (prompt == null) R.string.connecting else R.string.reconnecting))
        prompt?.progress?.let { progress ->
            Text(stringResource(R.string.reconnect_elapsed, progress.elapsedSeconds.toLong()))
            val label = retryStatusLabel(progress.offline, progress.retryInSeconds)
            Text(if (label == R.string.reconnect_next) stringResource(label, progress.retryInSeconds.toLong())
                else stringResource(label))
        }
        Row {
            TextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) }
            if (prompt != null) {
                TextButton(onClick = { prompt.background = true }) { Text(stringResource(R.string.continue_in_background)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectionDialog(wide: Boolean, close: () -> Unit, content: @Composable () -> Unit) {
    if (wide) {
        androidx.compose.ui.window.Dialog(onDismissRequest = close) {
            Surface(shape = MaterialTheme.shapes.extraLarge, content = content)
        }
    } else {
        ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            content()
        }
    }
}

@Composable
private fun NewConnectionChoices(
    library: BookmarkLibrary,
    address: String,
    updateAddress: (String) -> Unit,
    choose: (Bookmark) -> Unit,
    continueManually: () -> Unit,
    error: String?,
    close: () -> Unit,
) {
    val choices = library.connectionChoices()
    val rows = choices.root
    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.new_connection), style = MaterialTheme.typography.headlineSmall)
        if (rows.isNotEmpty()) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 320.dp)) {
                for (entry in rows) when (entry) {
                    is BookmarkRow.Server -> {
                        item(entry.key) { NewConnectionBookmark(entry.bookmark, choose) }
                    }
                    is BookmarkRow.Folder -> {
                        item(entry.key) { BookmarkGroupHeader(entry.name) }
                        items(choices.members(entry.name), key = { it.id }) { NewConnectionBookmark(it, choose) }
                    }
                }
            }
            HorizontalDivider()
        }
        Field(stringResource(R.string.address_or_invite), address, edit = updateAddress)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
            Button(onClick = continueManually, enabled = address.isNotBlank()) {
                Text(stringResource(R.string.continue_connection))
            }
        }
    }
}

@Composable
private fun NewConnectionBookmark(bookmark: Bookmark, choose: (Bookmark) -> Unit) {
    BookmarkListItem(bookmark, Modifier.clickable { choose(bookmark) })
}

@Composable
internal fun IdentityPicker(
    model: ConnectionModel,
    selected: String? = model.login.identityUid,
    select: (String?) -> Unit = model::selectIdentity,
) {
    var expanded by remember { mutableStateOf(false) }
    val available = selected == null || selected == model.defaultIdentityUid || selected in model.identityUids
    val defaultName = stringResource(R.string.opents_default_identity)
    fun label(uid: String?): String {
        val effectiveUid = uid ?: model.defaultIdentityUid
        return effectiveUid?.let { model.identityAliases[it] } ?: uid ?: defaultName
    }

    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.connection_identity), style = MaterialTheme.typography.labelLarge)
        Box(Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(label(selected), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                val options = listOf(null) + model.identityUids +
                    listOfNotNull(selected?.takeIf { it == model.defaultIdentityUid && it !in model.identityUids })
                for (uid in options) {
                    DropdownMenuItem(
                        text = { Text(label(uid)) },
                        leadingIcon = { RadioButton(selected = selected == uid, onClick = null) },
                        onClick = { select(uid); expanded = false },
                    )
                }
            }
        }
        if (!available) {
            Text(stringResource(R.string.selected_identity_unavailable), color = MaterialTheme.colorScheme.error)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun Connected(
    model: ConnectionModel, split: ConnectionSplit?, connectionRows: @Composable () -> Unit,
    multipleConnections: Boolean, shortInput: Boolean,
    disconnect: () -> Unit, panel: ServerPanel?, onPanelOpened: () -> Unit, event: NotificationEvent?, onNotificationOpened: () -> Unit,
    models: List<ConnectionModel>, talkFullScreen: Boolean, setTalkFullScreen: (Boolean) -> Unit,
    pokeBanner: @Composable () -> Unit,
) {
    val wide = split != null
    val state = model.snapshot
    if (state == null || (state.currentRoom == null && state.rooms.isEmpty())) {
        LaunchedEffect(talkFullScreen) { if (talkFullScreen) setTalkFullScreen(false) }
        BackHandler(onBack = disconnect)
        Row(Modifier.fillMaxSize()) {
            if (split != null) {
                Column(Modifier.width(split.sidebarWidth).verticalScroll(rememberScrollState())) { connectionRows() }
                ConnectionSplitHandle(split)
            }
            Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
                CircularProgressIndicator()
                Text(model.connectingAddress, style = MaterialTheme.typography.titleLarge)
                Text(if (state?.reconnecting == true) stringResource(R.string.reconnecting) else stringResource(R.string.connecting))
                TextButton(onClick = disconnect) { Text(stringResource(R.string.cancel)) }
            }
        }
        return
    }
    var tab by rememberSaveable("rooms_and_chat") { mutableIntStateOf(0) }
    val fullScreenTalk = talkFullScreen && tab == 2
    BackHandler(enabled = fullScreenTalk) { setTalkFullScreen(false) }
    LaunchedEffect(tab, talkFullScreen) {
        if (talkFullScreen && tab != 2) setTalkFullScreen(false)
    }
    val chatAlongside = split != null && split.detailWidth >= 740.dp
    var locateRequest by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable(state.serverKey, state.identityUid, state.audioGeneration) { mutableStateOf<String?>(null) }
    var chatSelection by rememberSaveable(state.serverKey, state.identityUid) { mutableStateOf<String?>(null) }
    var files by remember(model, state.serverKey, state.identityUid, state.audioGeneration, state.reconnecting) {
        mutableStateOf<Pair<Room, String>?>(null)
    }
    var quickJoin by remember(state.audioGeneration) { mutableStateOf<ULong?>(null) }
    var roomEdit by remember(state.audioGeneration, state.reconnecting) { mutableStateOf<RoomEditorTarget?>(null) }
    var memberKey by rememberSaveable(state.serverKey, state.identityUid, state.audioGeneration, state.reconnecting) {
        mutableStateOf<String?>(null)
    }
    var privateChatOrigin by rememberSaveable(state.serverKey, state.identityUid, state.audioGeneration, state.reconnecting) {
        mutableStateOf<String?>(null)
    }
    fun memberKeyOf(member: uniffi.opents_core.RoomMember) = "${member.clientId}:${member.databaseId}:${member.uid.orEmpty()}"
    val member = memberKey?.let { key -> state.rooms.asSequence().flatMap { it.memberDetails.asSequence() }.firstOrNull { memberKeyOf(it) == key } }
    val keyboardVisible = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    BackHandler(enabled = tab == 1 && privateChatOrigin != null && !keyboardVisible) {
        memberKey = privateChatOrigin
        privateChatOrigin = null
        tab = 0
    }
    val room = state.rooms.firstOrNull { it.id.toString() == selected }
    LaunchedEffect(memberKey, member == null, selected, room == null) {
        if (member == null) memberKey = null
        if (room == null) selected = null
    }
    val context = LocalContext.current
    var admin by remember(model, state.audioGeneration, state.reconnecting) { mutableStateOf<ServerAdminTarget?>(null) }
    var showTemporaryPasswords by remember { mutableStateOf(false) }
    var showTalkRequest by remember(state.serverKey, state.audioGeneration, state.currentRoom, state.reconnecting) {
        mutableStateOf(false)
    }
    var offlineRecipient by rememberSaveable(state.serverKey, state.identityUid, stateSaver = OfflineMessageRecipient.saver) {
        mutableStateOf<OfflineMessageRecipient?>(null)
    }
    var showOfflineMessages by rememberSaveable(state.serverKey, state.identityUid) { mutableStateOf(false) }
    var showPrivilegeKey by rememberSaveable { mutableStateOf(false) }
    var showRecordings by rememberSaveable { mutableStateOf(false) }
    var showAudioDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showThreshold by rememberSaveable { mutableStateOf(false) }
    var showMyIdentity by remember(state.serverKey, state.identityUid) { mutableStateOf(false) }
    var showPrivateChat by remember(state.serverKey, state.audioGeneration, state.reconnecting) { mutableStateOf(false) }
    var nicknameDraft by remember(model, state.audioGeneration, state.reconnecting) {
        mutableStateOf<String?>(null)
    }
    fun showCurrentRoom() {
        tab = 0
        selected = null
        memberKey = null
        privateChatOrigin = null
        locateRequest++
    }
    fun liveSnapshot(): Snapshot? = model.snapshot?.takeIf {
        !it.reconnecting && it.currentRoom != null && it.audioGeneration == state.audioGeneration
    }
    LaunchedEffect(panel) {
        if (panel != null && panel != ServerPanel.TALK && talkFullScreen) setTalkFullScreen(false)
        when (panel) {
            ServerPanel.MY_IDENTITY -> showMyIdentity = true
            ServerPanel.TALK_POWER_REQUEST -> showTalkRequest = true
            ServerPanel.NICKNAME -> nicknameDraft = state.selfMember()?.name?.takeUnless { state.reconnecting }
            ServerPanel.INBOX -> showOfflineMessages = true
            ServerPanel.TALK -> {
                memberKey = null
                privateChatOrigin = null
                files = null
                quickJoin = null
                roomEdit = null
                offlineRecipient = null
                admin = null
                showTemporaryPasswords = false
                showTalkRequest = false
                showOfflineMessages = false
                showPrivilegeKey = false
                showRecordings = false
                showAudioDiagnostics = false
                showThreshold = false
                showMyIdentity = false
                showPrivateChat = false
                nicknameDraft = null
                tab = 2
            }
            ServerPanel.ADMIN -> admin = model.serverAdminTarget()
            ServerPanel.TEMPORARY_PASSWORDS -> showTemporaryPasswords = true
            ServerPanel.PRIVILEGE_KEY -> showPrivilegeKey = true
            null -> return@LaunchedEffect
        }
        onPanelOpened()
    }
    LaunchedEffect(event) {
        if (event == null) return@LaunchedEffect
        privateChatOrigin = null
        if (event.kind == NotificationKind.TALK_GROUP) {
            tab = 2
            onNotificationOpened()
        } else {
            chatSelection = event.chatKey
            tab = 1
            if (event.kind == NotificationKind.POKE) onNotificationOpened()
        }
    }
    fun showRoom(room: Room) {
        memberKey = null
        selected = room.id.toString()
        privateChatOrigin = null
        if (!(tab == 1 && chatAlongside)) tab = 0
    }
    fun liveMember(recipient: RoomMember): RoomMember? = liveSnapshot()?.rooms
        ?.asSequence()?.flatMap { it.memberDetails.asSequence() }
        ?.firstOrNull { memberKeyOf(it) == memberKeyOf(recipient) }
    fun openMemberChat(recipient: RoomMember) {
        val current = liveMember(recipient)?.takeUnless { it.isSelf } ?: return
        val uid = current.uid?.takeIf { it.isNotBlank() } ?: return
        val destination = ChatScope.Direct(current.clientId, uid).draftKey()
        model.nameChat(destination, current.name)
        chatSelection = destination
        privateChatOrigin = memberKeyOf(current)
        // Preserve the member as the return destination when entering from the tree.
        selected = null
        memberKey = privateChatOrigin
        tab = 1
    }
    val tree: @Composable () -> Unit = {
        RoomBrowser(model, state, locateRequest, sidebarConnections = connectionRows.takeIf { wide && multipleConnections },
            locateRoom = ::showCurrentRoom,
            openRoom = ::showRoom,
            joinRoom = { room ->
                val live = liveSnapshot()
                val target = live?.rooms?.firstOrNull { it.id == room.id }
                if (live != null && target != null && target.id != live.currentRoom) {
                    quickJoin = target.id.takeUnless { target.passwordRequired }
                    showRoom(target)
                }
            },
            copyRoomInvite = { room -> copyRoomInvite(context, model, state, room) },
            openMemberChat = ::openMemberChat,
            editNickname = { recipient ->
                liveMember(recipient)?.takeIf { it.isSelf }?.let { nicknameDraft = it.name }
            },
            openMember = {
                selected = null
                memberKey = memberKeyOf(it)
                privateChatOrigin = null
                if (!(tab == 1 && chatAlongside)) tab = 0
            },
            createRoom = { roomEdit = RoomEditorTarget(null, RoomEditorAction.CREATE) },
        )
    }
    val detail: @Composable () -> Unit = {
        val currentMember = member
        val displayedRoom = room ?: if (wide) state.rooms.firstOrNull { it.id == state.currentRoom } else null
        if (currentMember != null) key(memberKey) {
            MemberPlayback(model, currentMember, inline = wide, onChat = ::openMemberChat, onWriteOffline = { recipient ->
                memberKey = null
                offlineRecipient = recipient
            }) { memberKey = null }
        } else if (displayedRoom != null) {
            RoomDialog(
                model = model,
                snapshot = state,
                inline = wide,
                room = displayedRoom,
                online = !state.reconnecting,
                joined = displayedRoom.id == state.currentRoom,
                close = { selected = null },
                details = { member -> memberKey = memberKeyOf(member); if (!wide) selected = null },
                join = { model.join(displayedRoom.id, it) },
                quickJoin = quickJoin == displayedRoom.id,
                consumeQuickJoin = { quickJoin = null },
                onJoined = { joinedRoom ->
                    if (!wide && selected == joinedRoom.toString()) {
                        selected = null
                        memberKey = null
                        privateChatOrigin = null
                        tab = 0
                        locateRequest++
                    }
                },
                edit = { action ->
                    roomEdit = RoomEditorTarget(displayedRoom, action)
                    if (!wide) selected = null
                },
                subscription = { model.setSubscription(displayedRoom, it) },
                copyInvite = { copyRoomInvite(context, model, state, displayedRoom) },
                share = serverInviteUrl(model.login.address, displayedRoom.id)?.let { invite -> { shareInvite(context, invite) } },
                files = { password ->
                    files = displayedRoom to password
                    if (!wide) selected = null
                },
            )
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (state.reconnecting && !fullScreenTalk) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(R.string.reconnecting), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        Row(Modifier.weight(1f).fillMaxWidth()) {
            if (!fullScreenTalk && split != null) {
                Column(Modifier.width(split.sidebarWidth).fillMaxHeight()) {
                    tree()
                }
                ConnectionSplitHandle(split)
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                if (!fullScreenTalk && (wide || !shortInput)) PrimaryTabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.surface) {
                    listOf(if (wide) R.string.connection_detail else R.string.rooms, R.string.chat, R.string.talk_tab).forEachIndexed { index, label ->
                        Tab(selected = index == tab, onClick = { if (tab != index) privateChatOrigin = null; tab = index }, text = {
                            val unread = if (index == 1) model.chatUnreadCount else 0
                            Text(if (unread == 0) stringResource(label) else stringResource(R.string.chat_unread_label, stringResource(label), unread))
                        })
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (tab) {
                        0 -> if (wide) detail() else tree()
                        1 -> Row(Modifier.fillMaxSize()) {
                            if (chatAlongside) {
                                Box(Modifier.weight(1f).fillMaxHeight()) { detail() }
                                VerticalDivider()
                            }
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                ChatScreen(model, state, chatSelection,
                                    event?.takeIf { it.kind.isChat && it.chatKey == chatSelection }?.chatMessageId,
                                    onTargetOpened = onNotificationOpened,
                                    startPrivateChat = { showPrivateChat = true },
                                    openRoom = ::showRoom,
                                    writeOffline = { offlineRecipient = it },
                                    select = { chatSelection = it },
                                )
                            }
                        }
                        2 -> TalkGroupPanel(model, models, fullScreenTalk) {
                            setTalkFullScreen(!fullScreenTalk)
                        }
                    }
                    if (!talkFullScreen) Box(Modifier.align(Alignment.TopCenter)) { pokeBanner() }
                }
            }
        }
        if (!wide && tab == 0 && (member != null || room != null)) detail()
        ConnectedVoiceBar(
            model = model,
            snapshot = state,
            shown = !fullScreenTalk,
            locateRoom = ::showCurrentRoom,
            requestTalkPower = { showTalkRequest = true },
            showThreshold = { showThreshold = true },
            showRecordings = { showRecordings = true },
            showDiagnostics = { showAudioDiagnostics = true },
        )
    }
    roomEdit?.let { target -> RoomEditor(model, state, target) { roomEdit = null } }
    files?.let { (room, password) ->
        val server = state.serverKey
        if (server != null && state.identityUid.isNotEmpty()) {
            RoomFiles(stringResource(R.string.room_files_title, room.name), server, state.identityUid, room.id,
                createJob = { model.roomFiles(room.id, password) },
                isCurrent = {
                    model.snapshot?.let {
                        !it.reconnecting && it.currentRoom != null && it.serverKey == server &&
                            it.identityUid == state.identityUid && it.audioGeneration == state.audioGeneration
                    } == true
                },
                readQuota = { model.readRoomFileQuota(server, state.identityUid, state.audioGeneration) },
            ) { files = null }
        }
    }
    admin?.let { target ->
        if (state.currentRoom != null) ServerManagement(target) { admin = null }
        else LaunchedEffect(target) { admin = null }
    }
    if (showTemporaryPasswords && !state.reconnecting) {
        key(state.audioGeneration) {
            TemporaryPasswords(model, state.currentRoom) { showTemporaryPasswords = false }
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
                TextButton(onClick = { showTalkRequest = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    offlineRecipient?.let { recipient ->
        OfflineMessages(model, directRecipient = recipient) { offlineRecipient = null }
    }
    if (showOfflineMessages) {
        OfflineMessages(model) { showOfflineMessages = false }
    }
    if (showRecordings) RecordingControls(model) { showRecordings = false }
    if (showAudioDiagnostics) AudioDiagnostics(model) { showAudioDiagnostics = false }
    if (showThreshold && model.transmissionMode == TransmissionMode.VOICE_ACTIVATION) ActivationThresholdSheet(model) { showThreshold = false }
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
    if (showPrivateChat && !state.reconnecting) {
        PrivateChatPicker(state, onCancel = { showPrivateChat = false }) { recipient ->
            val uid = recipient.uid ?: return@PrivateChatPicker
            val destination = ChatScope.Direct(recipient.clientId, uid).draftKey()
            model.nameChat(destination, recipient.name)
            chatSelection = destination
            privateChatOrigin = null
            tab = 1
            showPrivateChat = false
        }
    }
    nicknameDraft?.let { nickname ->
        AlertDialog(
            onDismissRequest = { nicknameDraft = null },
            title = { Text(stringResource(R.string.change_nickname)) },
            text = { Field(stringResource(R.string.new_nickname), nickname) { nicknameDraft = it } },
            confirmButton = {
                TextButton(enabled = nickname.isNotBlank(), onClick = {
                    if (liveSnapshot()?.selfMember() != null) model.updateNickname(nickname.trim())
                    nicknameDraft = null
                }) { Text(stringResource(R.string.change_nickname)) }
            },
            dismissButton = {
                TextButton(onClick = { nicknameDraft = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (showMyIdentity) {
        MyIdentityDialog(liveSnapshot()?.publicIdentityUid(), onClose = { showMyIdentity = false })
    }

}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RoomDialog(
    model: ConnectionModel,
    snapshot: Snapshot,
    inline: Boolean,
    room: Room,
    online: Boolean,
    joined: Boolean,
    close: () -> Unit,
    join: suspend (String) -> OperationIssue?,
    quickJoin: Boolean,
    consumeQuickJoin: () -> Unit,
    onJoined: (ULong) -> Unit,
    edit: (RoomEditorAction) -> Unit,
    details: (uniffi.opents_core.RoomMember) -> Unit,
    subscription: (Boolean) -> Unit,
    files: (String) -> Unit,
    copyInvite: () -> Unit,
    share: (() -> Unit)?,
) {
    var password by remember(room.id) { mutableStateOf("") }
    var joining by remember(room.id) { mutableStateOf(false) }
    var joinError by remember(room.id) { mutableStateOf<OperationIssue?>(null) }
    var showMenu by remember(room.id) { mutableStateOf(false) }
    val coroutine = rememberCoroutineScope()
    val currentOnJoined by rememberUpdatedState(onJoined)

    fun beginJoin() {
        if (!online || joined || joining) return
        joining = true
        joinError = null
        coroutine.launch {
            try {
                joinError = join(password)
                if (joinError == null) currentOnJoined(room.id)
            } catch (failure: kotlinx.coroutines.CancellationException) {
                throw failure
            } catch (failure: Exception) {
                joinError = OperationIssue(R.string.room_join_failed, details = failure.javaClass.simpleName)
            } finally {
                joining = false
            }
        }
    }

    LaunchedEffect(room.id, quickJoin) {
        if (quickJoin) {
            consumeQuickJoin()
            if (!room.passwordRequired) beginJoin()
        }
    }

    ServerDetails(inline, stringResource(R.string.room_details_pane, room.name), close) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    room.name,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                )
                if (joined) {
                    Text(
                        stringResource(R.string.room_joined),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            Box {
                IconButton(onClick = { showMenu = true }, enabled = online && !joining) {
                    Icon(painterResource(R.drawable.ic_home_more), stringResource(R.string.room_manage))
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    roomManagementActions.forEach { (label, action) ->
                        DropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            enabled = online && !joining,
                            onClick = {
                                showMenu = false
                                edit(action)
                            },
                        )
                    }
                }
            }
            if (!inline) TextButton(onClick = close) { Text(stringResource(R.string.close)) }
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp),
        ) {
            item {
                val lifetime = when (room.kind) {
                    "Temporary" -> stringResource(R.string.temporary)
                    "SemiPermanent" -> stringResource(R.string.semi_permanent)
                    "Permanent" -> stringResource(R.string.permanent)
                    else -> room.kind
                }
                val codec = when (room.codec) {
                    "OpusVoice" -> "Opus Voice"
                    "OpusMusic" -> "Opus Music"
                    else -> room.codec
                }
                Text(listOf(lifetime, codec).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall)
                room.topic?.takeIf { it.isNotBlank() }?.let {
                    Text(stringResource(R.string.room_topic_value, it), style = MaterialTheme.typography.bodySmall)
                }
                room.description?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                }
                if (room.passwordRequired) {
                    Spacer(Modifier.height(12.dp))
                    Field(stringResource(R.string.room_password), password, secret = true) { password = it }
                }
                joinError?.let {
                    Text(
                        it.message(),
                        Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (joining) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                FlowRow(
                    Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!joined) {
                        Button(enabled = online && !joining, onClick = ::beginJoin) { Text(stringResource(R.string.join)) }
                    }
                    OutlinedButton(enabled = online && !joining, onClick = { files(password) }) {
                        Text(stringResource(R.string.room_files))
                    }
                    OutlinedButton(enabled = online && !joining, onClick = { subscription(false) }) {
                        Text(stringResource(if (room.subscribed) R.string.unsubscribe else R.string.subscribe))
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = online && !joining, onClick = { subscription(true) }) {
                        Text(stringResource(if (room.subscribed) R.string.unsubscribe_subtree else R.string.subscribe_subtree))
                    }
                    share?.let {
                        TextButton(enabled = online, onClick = copyInvite) {
                            Text(stringResource(R.string.copy_room_invite_named, room.name))
                        }
                        TextButton(enabled = online, onClick = it) { Text(stringResource(R.string.share_invite)) }
                    }
                }
            }
            if (room.memberDetails.isNotEmpty()) item {
                HorizontalDivider(Modifier.padding(top = 8.dp, bottom = 12.dp))
                Text(stringResource(R.string.room_members), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
            }
            items(room.memberDetails, key = { it.clientId.toString() }) { member ->
                val away = member.awayMessage?.takeIf { it.isNotBlank() }
                val supporting: (@Composable () -> Unit)? = if (away == null) null else {
                    { Text(away, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
                }
                ListItem(
                    modifier = Modifier.clickable(
                        onClickLabel = stringResource(R.string.open_member_details),
                        role = Role.Button,
                        onClick = { details(member) },
                    ),
                    headlineContent = { Text(member.name) },
                    supportingContent = supporting,
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }
    }
}

@Composable
internal fun Field(label: String, value: String, secret: Boolean = false, hint: String? = null, edit: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = edit, label = { Text(label) },
        supportingText = hint?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth(), singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}

internal fun copyPublicText(context: android.content.Context, label: Int, value: String) {
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText(context.getString(label), value))
}

private fun copyRoomInvite(
    context: android.content.Context, model: ConnectionModel, shown: Snapshot, room: Room, global: Boolean = false,
) {
    val current = model.snapshot ?: return
    if (current.audioGeneration != shown.audioGeneration || current.serverKey != shown.serverKey) return
    val target = current.roomInviteTarget(if (global) null else room.id)
    if (target != room.id) return
    val invite = serverInviteUrl(model.login.address, target) ?: return
    copyPublicText(context, R.string.tree_copy_room_invite, invite)
    android.widget.Toast.makeText(context, context.getString(R.string.copied_room_invite, room.name),
        android.widget.Toast.LENGTH_SHORT).show()
}

private fun shareInvite(context: android.content.Context, invite: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, invite)
    context.startActivity(Intent.createChooser(send, null))
}
