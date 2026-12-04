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
            val brandColors = if (dark) colors.copy(
                primary = Color(0xFF9BC7FF), onPrimary = Color(0xFF00325D),
                secondaryContainer = Color(0xFF213B55), onSecondaryContainer = Color(0xFFBCDBFF),
                surface = Color(0xFF14181D), surfaceContainerLow = Color(0xFF101418),
                surfaceContainerLowest = Color(0xFF1C2229),
            ) else colors.copy(
                primary = Color(0xFF1464AB), onPrimary = Color.White,
                secondaryContainer = Color(0xFFE0EEFC), onSecondaryContainer = Color(0xFF235A88),
                surface = Color(0xFFFCFDFF), surfaceContainerLow = Color(0xFFF3F6FA),
                surfaceContainerLowest = Color.White,
            )
            MaterialTheme(colorScheme = brandColors) { OpenTS(hub) }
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
        hub.selected.model.pauseTransientVoice()
        super.onPause()
    }

    override fun onStop() {
        hub.setVisible(false)
        super.onStop()
    }
}

private enum class ServerPanel {
    PROFILE, NICKNAME, INBOX, PRIVATE_CHAT, TALK,
    SHOW_CURRENT_CHANNEL, TEMPORARY_PASSWORDS, PRIVILEGE_KEY, SERVER_INVITE,
    TREE_EXPAND, TREE_COLLAPSE, TREE_CREATE,
}

private enum class ConnectedMenu { MAIN, CHANNEL_ACTIONS, BOOKMARKS, SERVER }

private val channelManagementActions = listOf(
    R.string.edit_channel to ChannelEditorAction.EDIT,
    R.string.create_subchannel to ChannelEditorAction.CREATE,
    R.string.move_channel to ChannelEditorAction.MOVE,
    R.string.delete_channel to ChannelEditorAction.DELETE,
)

private fun ChannelTreeAction.panel() = when (this) {
    ChannelTreeAction.EXPAND_ALL -> ServerPanel.TREE_EXPAND
    ChannelTreeAction.COLLAPSE_ALL -> ServerPanel.TREE_COLLAPSE
    ChannelTreeAction.CREATE -> ServerPanel.TREE_CREATE
}

@Composable
private fun ConnectedMenuItem(label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(stringResource(label)) }, enabled = enabled, onClick = onClick)
}

@Composable
private fun ConnectedMenuBack(onClick: () -> Unit) {
    ConnectedMenuItem(R.string.connected_menu_back, onClick = onClick)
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
        val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
        OpenTSContent(hub, split, showChannelActionsInToolbar = maxWidth >= (390 * fontScale).dp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenTSContent(hub: ConnectionHub, split: ConnectionSplit?, showChannelActionsInToolbar: Boolean) {
    val wide = split != null
    val selected = hub.selected
    val model = selected.model
    val tabState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val updates: UpdateModel = viewModel()
    VoiceSessionNotifications(hub)
    var showUpdates by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var requestedPanel by rememberSaveable(selected.id) { mutableStateOf<ServerPanel?>(null) }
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
    val awayTarget = model.awayTarget
    var awayEditor by remember(awayTarget) { mutableStateOf(false) }
    var showContacts by rememberSaveable { mutableStateOf(false) }
    var showClientDiagnostics by rememberSaveable { mutableStateOf(false) }
    var manageConnectedBookmarks by remember(selected.id, model.active) { mutableStateOf(false) }
    var currentServerBookmark by remember(selected.id, model.active) { mutableStateOf<Bookmark?>(null) }
    val openTalkRequest = hub.openTalkRequest
    LaunchedEffect(openTalkRequest, selected.id) {
        if (openTalkRequest != null && hub.consumeOpenTalkRequest(openTalkRequest)) {
            showSettings = false
            showUpdates = false
            showContacts = false
            showClientDiagnostics = false
            awayEditor = false
            manageConnectedBookmarks = false
            currentServerBookmark = null
            hub.dismissConnectionDraft()
            requestedPanel = ServerPanel.TALK
        }
    }
    val event = hub.notificationEvent
    val connectedEvent = event?.takeIf { model.active && it.connection == model.notificationConnection }
    val chatEvent = connectedEvent?.takeIf {
        it.kind == NotificationKind.CHAT && model.chatThreads[it.chatKey]?.messages?.any { message ->
            message.id == it.chatMessageId
        } == true
    }
    val talkEvent = connectedEvent?.takeIf { it.kind == NotificationKind.TALK_GROUP }
    val snackbar = remember(selected.id) { SnackbarHostState() }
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
                    ConnectionTabRow(tab, index, selected.id == tab.id,
                        select = { hub.select(tab.id) }, close = { closeTab(tab.id) })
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
            Column {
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
                        val ready = state?.currentChannel != null && !state.reconnecting
                        val isAway = state?.selfMember()?.awayMessage != null
                        val hasChannelTree = state?.currentChannel != null || state?.rooms?.isNotEmpty() == true
                        fun openPanel(panel: ServerPanel) {
                            menu = null
                            requestedPanel = panel
                        }
                        if (state?.currentChannel != null) {
                            IconButton(enabled = ready, onClick = { requestedPanel = ServerPanel.PRIVATE_CHAT }) {
                                HomeIcon(R.drawable.ic_private_chat, stringResource(R.string.chat_directs))
                            }
                        }
                        if (wide) IconButton(onClick = hub::openConnectionDraft) {
                            HomeIcon(R.drawable.ic_home_add, stringResource(R.string.new_connection))
                        }
                        if (hasChannelTree && showChannelActionsInToolbar) {
                            ChannelTreeMenu(state?.reconnecting == true) { openPanel(it.panel()) }
                        }
                        if (state?.currentChannel != null) {
                            IconButton(enabled = awayTarget != null && !model.updatingAway, onClick = {
                                awayTarget?.let { target ->
                                    when {
                                        isAway -> model.updateAway(target, null)
                                        model.awayPreferences.promptsForReason -> awayEditor = true
                                        else -> model.updateAway(target, model.lastAwayReason(target))
                                    }
                                }
                            }) {
                                HomeIcon(
                                    if (isAway) R.drawable.ic_tree_away else R.drawable.ic_away_available,
                                    stringResource(if (isAway) R.string.clear_away else R.string.set_away),
                                )
                            }
                        }
                        Box {
                            IconButton(onClick = { menu = ConnectedMenu.MAIN }) {
                                HomeIcon(R.drawable.ic_home_more, stringResource(R.string.home_more))
                            }
                            DropdownMenu(menu != null, onDismissRequest = { menu = null }) {
                                when (menu) {
                                    ConnectedMenu.MAIN -> {
                                        ConnectedMenuItem(R.string.tree_locate, enabled = state?.currentChannel != null) {
                                            openPanel(ServerPanel.SHOW_CURRENT_CHANNEL)
                                        }
                                        if (hasChannelTree && !showChannelActionsInToolbar) {
                                            ConnectedMenuItem(R.string.tree_options) { menu = ConnectedMenu.CHANNEL_ACTIONS }
                                        }
                                        HorizontalDivider()
                                        ConnectedMenuItem(R.string.bookmarks) { menu = ConnectedMenu.BOOKMARKS }
                                        ConnectedMenuItem(R.string.manage_bookmarks) {
                                            menu = null
                                            manageConnectedBookmarks = true
                                        }
                                        ConnectedMenuItem(R.string.save_current_connection_bookmark, enabled = ready) {
                                            menu = null
                                            currentServerBookmark = model.currentConnectionBookmark()
                                        }
                                        HorizontalDivider()
                                        ConnectedMenuItem(R.string.change_nickname, enabled = ready) {
                                            openPanel(ServerPanel.NICKNAME)
                                        }
                                        ConnectedMenuItem(R.string.my_status, enabled = state?.currentChannel != null) {
                                            openPanel(ServerPanel.PROFILE)
                                        }
                                        ConnectedMenuItem(R.string.contacts) {
                                            menu = null
                                            showContacts = true
                                        }
                                        ConnectedMenuItem(R.string.offline_messages, enabled = ready) { openPanel(ServerPanel.INBOX) }
                                        HorizontalDivider()
                                        ConnectedMenuItem(R.string.server_management) { menu = ConnectedMenu.SERVER }
                                        ConnectedMenuItem(R.string.app_settings) {
                                            menu = null
                                            showSettings = true
                                        }
                                        ConnectedMenuItem(R.string.client_diagnostics) {
                                            menu = null
                                            showClientDiagnostics = true
                                        }
                                    }
                                    ConnectedMenu.CHANNEL_ACTIONS -> {
                                        ConnectedMenuBack { menu = ConnectedMenu.MAIN }
                                        ChannelTreeAction.entries.forEach { action ->
                                            ConnectedMenuItem(action.label, enabled = action != ChannelTreeAction.CREATE || ready) {
                                                openPanel(action.panel())
                                            }
                                        }
                                    }
                                    ConnectedMenu.BOOKMARKS -> {
                                        ConnectedMenuBack { menu = ConnectedMenu.MAIN }
                                        if (model.bookmarks.isEmpty()) ConnectedMenuItem(R.string.empty_bookmarks, enabled = false) {}
                                        model.bookmarks.forEach { bookmark ->
                                            DropdownMenuItem(text = { Text(bookmark.name) }, onClick = {
                                                menu = null
                                                hub.connectBookmark(bookmark)
                                            })
                                        }
                                    }
                                    ConnectedMenu.SERVER -> {
                                        ConnectedMenuBack { menu = ConnectedMenu.MAIN }
                                        ConnectedMenuItem(R.string.privilege_key, enabled = ready) { openPanel(ServerPanel.PRIVILEGE_KEY) }
                                        ConnectedMenuItem(R.string.temporary_passwords, enabled = ready) {
                                            openPanel(ServerPanel.TEMPORARY_PASSWORDS)
                                        }
                                        ConnectedMenuItem(R.string.share_invite, enabled = ready) { openPanel(ServerPanel.SERVER_INVITE) }
                                        ConnectedMenuItem(R.string.disconnect) {
                                            menu = null
                                            closeTab(selected.id)
                                        }
                                    }
                                    null -> Unit
                                }
                            }
                        }
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            tabState.SaveableStateProvider(selected.id) {
                if (model.active) {
                    Connected(model, split, connectionRows, hub.tabs.size > 1, { closeTab(selected.id) }, requestedPanel, { requestedPanel = null },
                        chatEvent ?: talkEvent, hub::dismissNotification, hub.tabs.map { it.model }) { showContacts = true }
                } else Connections(
                    model, { showContacts = true }, { showUpdates = true }, hub::openConnectionDraft, connectionRows, split,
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
    hub.connectionDraft?.let { draft ->
        key(draft) {
            NewConnectionDraft(draft, model.bookmarkLibrary, wide, hub::dismissConnectionDraft, suggestedBookmarkName,
                saveBookmark = { bookmark -> model.updateBookmarks { it.save(bookmark, null) } })
        }
    }
    if (awayTarget != null && awayEditor) {
        AwayReasonDialog(model.lastAwayReason(awayTarget), onCancel = { awayEditor = false }) { reason, skip ->
            awayEditor = false
            model.updateAway(awayTarget, reason, skipFuturePrompt = skip)
        }
    }
    if (manageConnectedBookmarks) {
        BookmarkManagement(model, close = { manageConnectedBookmarks = false })
    }
    currentServerBookmark?.let { bookmark ->
        BookmarkEditor(model, bookmark, close = { currentServerBookmark = null }) { edited ->
            model.updateBookmarks { it.save(edited, null) }
            currentServerBookmark = null
        }
    }
    if (showUpdates) UpdatesDialog(updates) { showUpdates = false }
    if (showSettings) SettingsScreen(model) { showSettings = false }
    if (showContacts) ContactsDialog(model) { showContacts = false }
    if (showClientDiagnostics) ClientDiagnosticsScreen(model.clientDiagnostics) { showClientDiagnostics = false }
    if (event != null && event != chatEvent && event != talkEvent) {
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
    model.poke?.takeIf { event == null }?.let { poke ->
        AlertDialog(
            onDismissRequest = model::dismissPoke,
            title = { Text(poke.sender) },
            text = { Text(poke.message.ifBlank { stringResource(R.string.poked_you) }) },
            confirmButton = { TextButton(onClick = model::dismissPoke) { Text(stringResource(R.string.close)) } },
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
                            Text(listOfNotNull(number, confirmation.nickname, confirmation.channel).joinToString(" · "))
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
private fun connectionTabLabel(tab: ConnectionTab, index: Int): String =
    tab.model.snapshot?.server?.takeIf(String::isNotBlank)
        ?: tab.model.connectingAddress.takeIf(String::isNotBlank)
        ?: stringResource(R.string.connection_tab, index + 1)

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
    val labels = tabs.mapIndexed { index, tab -> connectionTabLabel(tab, index) }
    Box {
        TextButton(onClick = { open = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text(labels[tabs.indexOf(current)], Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            HomeIcon(R.drawable.ic_home_expand)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.width(320.dp)) {
            if (showsSwitcher) {
                tabs.forEachIndexed { index, tab ->
                    val model = tab.model
                    val state = model.snapshot
                    val selected = tab.id == current.id
                    val label = labels[index]
                    val displayLabel = if (labels.count { it == label } > 1) {
                        val uid = state?.identityUid?.takeIf(String::isNotBlank)
                        val identity = uid?.let { model.identityAliases[it] ?: it.takeLast(8) }
                        val indexed = stringResource(R.string.connection_duplicate_label, index + 1, label)
                        if (identity == null) indexed else "$indexed · $identity"
                    } else label
                    val currentChannel = state?.currentChannel
                    val status = when {
                        state?.reconnecting == true -> stringResource(R.string.reconnecting)
                        currentChannel != null -> state.rooms.firstOrNull { it.id == currentChannel }
                            ?.name?.takeIf { it.isNotBlank() }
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
                            onClick = { open = false; select(tab.id) },
                        )
                        if (model.active) {
                            ConnectionAudioButtons(model, enabled = state?.currentChannel != null && !state.reconnecting,
                                server = displayLabel)
                        }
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
private fun ConnectionTabRow(
    tab: ConnectionTab, index: Int, selected: Boolean,
    select: () -> Unit, close: () -> Unit,
) {
    val connection = tab.model
    val state = connection.snapshot
    val serverLabel = connectionTabLabel(tab, index)
    val uid = state?.identityUid?.takeIf(String::isNotBlank)
    val identity = uid?.let { connection.identityAliases[it] ?: it.takeLast(8) }
    val label = if (identity == null) serverLabel else "$serverLabel · $identity"
    var menu by remember { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.medium, color = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f)
                .selectable(selected, role = Role.Tab, onClick = select)
                .heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 8.dp),
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (connection.active) {
                ConnectionAudioButtons(connection, enabled = state?.currentChannel != null && !state.reconnecting, server = label)
            }
            if (connection.active) Box {
                IconButton(onClick = { menu = true }) {
                    HomeIcon(R.drawable.ic_home_more, stringResource(R.string.connection_audio_action, label,
                        stringResource(R.string.home_more)))
                }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.disconnect)) },
                        onClick = { menu = false; close() })
                }
            }
        }
    }
}

@Composable
private fun Connections(
    model: ConnectionModel,
    contacts: () -> Unit,
    updates: () -> Unit,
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
    var bookmarkId by rememberSaveable { mutableStateOf<String?>(null) }
    var managingBookmarks by rememberSaveable { mutableStateOf(false) }
    var bookmarkName by rememberSaveable { mutableStateOf("") }
    var bookmarkFolder by rememberSaveable { mutableStateOf("") }
    var editingBookmark by rememberSaveable { mutableStateOf(false) }
    var showIdentities by rememberSaveable { mutableStateOf(false) }
    var showMicrophone by rememberSaveable { mutableStateOf(false) }
    val importIdentity = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(model::importIdentity)
    }
    var exportIdentityUid by rememberSaveable { mutableStateOf<String?>(null) }
    val exportIdentity = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let { model.exportIdentity(it, exportIdentityUid) }
    }
    fun newBookmarkConnection() {
        bookmarkId = null
        bookmarkName = ""
        bookmarkFolder = ""
        advanced = false
        model.showConnectionForm = true
    }
    val editBookmark: (Bookmark) -> Unit = { bookmark ->
        bookmarkId = bookmark.id
        bookmarkName = bookmark.name
        bookmarkFolder = bookmark.folder
        model.login = bookmark.login
        model.showConnectionForm = true
    }
    ConnectionLanding(model, split, formTitle = if (bookmarkId != null) R.string.edit_bookmark else R.string.new_connection,
        newConnection = newConnection, tabs = tabs, compactTitle = compactTitle,
        multipleConnections = multipleConnections,
        manageBookmarks = { managingBookmarks = true; model.showConnectionForm = false },
        testMicrophone = { showMicrophone = true },
        editFailedConnection = {
            bookmarkId = null
            bookmarkName = ""
            bookmarkFolder = ""
            advanced = true
            model.editFailedConnection()
        },
        tools = listOf(
            R.string.my_identities to { showIdentities = true }, R.string.contacts to contacts,
            R.string.client_diagnostics to diagnostics,
            R.string.app_settings to settings,
            R.string.updates to updates,
        ),
        connectBookmark = connectBookmark,
    ) {
        ConnectionLoginFields(model, login, advanced, { advanced = !advanced },
            update = { model.login = it }, selectIdentity = model::selectIdentity, connect = { connectLogin(login) })
        TextButton(onClick = {
            if (bookmarkId == null) bookmarkName = suggestedBookmarkName(login.address)
            editingBookmark = true
        }, enabled = login.address.isNotBlank(),
            modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(stringResource(if (bookmarkId == null) R.string.save_bookmark else R.string.edit_bookmark))
        }
        if (bookmarkId != null) TextButton(onClick = {
            bookmarkId = null
            bookmarkName = suggestedBookmarkName(login.address)
            bookmarkFolder = ""
            editingBookmark = true
        }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(stringResource(R.string.save_new_bookmark)) }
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
    if (managingBookmarks && !model.showConnectionForm) {
        BookmarkManagement(
            model = model,
            close = { managingBookmarks = false },
            add = { model.login = model.newLogin(); newBookmarkConnection() },
            edit = editBookmark,
        )
    }
    if (editingBookmark) {
        BookmarkDetailsDialog(bookmarkName, bookmarkFolder, { bookmarkName = it }, { bookmarkFolder = it },
            close = { editingBookmark = false },
            save = {
                val bookmark = Bookmark(bookmarkName.trim(), login, bookmarkFolder.trim())
                val existingId = bookmarkId
                model.updateBookmarks { it.save(bookmark, existingId) }
                model.showConnectionForm = false
                editingBookmark = false
                bookmarkId = null
                bookmarkName = ""
                bookmarkFolder = ""
            })
    }
}

@Composable
private fun ConnectionLoginFields(
    model: ConnectionModel,
    login: Login,
    advanced: Boolean,
    toggleAdvanced: () -> Unit,
    update: (Login) -> Unit,
    selectIdentity: (String?) -> Unit,
    connect: () -> Unit,
) {
    Field(stringResource(R.string.address), login.address) { update(login.copy(address = it)) }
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
    if (advanced || missingIdentity) {
        Field(stringResource(R.string.server_password), login.password, secret = true) { update(login.copy(password = it)) }
        Field(stringResource(R.string.default_channel), login.channel) { update(login.copy(channel = it)) }
        Field(stringResource(R.string.channel_password), login.channelPassword, secret = true) { update(login.copy(channelPassword = it)) }
        IdentityPicker(model, login.identityUid, selectIdentity)
    }
    Button(onClick = connect, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
        enabled = login.address.isNotBlank() && (login.nickname.isNotBlank() ||
            login.address.trim().startsWith("ts3server://", true) || login.address.trim().startsWith("tsserver://", true))) {
        Text(stringResource(R.string.connect))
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
    var savingBookmark by remember { mutableStateOf(false) }
    var bookmarkName by remember { mutableStateOf("") }
    var bookmarkFolder by remember { mutableStateOf("") }
    val content: @Composable () -> Unit = {
        val failure = model.connectionFailure
        if (model.active) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator()
                Text(model.connectingAddress, style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.connecting))
                TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
            }
        } else if (failure != null) {
            ConnectionFailureContent(model, failure, edit = {
                advanced = true
                model.editFailedConnection()
            }, cancel = close)
        } else if (model.showConnectionForm) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.new_connection), style = MaterialTheme.typography.headlineSmall)
                model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                ConnectionLoginFields(model, login, advanced, { advanced = !advanced }, update,
                    selectIdentity = model::selectIdentity, connect = model::connect)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = login.address.isNotBlank(), onClick = {
                        bookmarkName = suggestedBookmarkName(login.address)
                        bookmarkFolder = ""
                        savingBookmark = true
                    }) { Text(stringResource(R.string.save_bookmark)) }
                    TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
                }
            }
        } else {
            NewConnectionChoices(library, login.address, { update(login.copy(address = it)) },
                choose = { bookmark ->
                    update(model.bookmarkLogin(bookmark))
                    model.connect()
                },
                continueManually = { model.showConnectionForm = true },
                close = close,
            )
        }
    }
    if (wide) {
        androidx.compose.ui.window.Dialog(onDismissRequest = close) {
            Surface(shape = MaterialTheme.shapes.extraLarge, content = content)
        }
    } else {
        ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            content()
        }
    }
    if (savingBookmark) {
        BookmarkDetailsDialog(bookmarkName, bookmarkFolder, { bookmarkName = it }, { bookmarkFolder = it },
            close = { savingBookmark = false },
            save = {
                saveBookmark(Bookmark(bookmarkName.trim(), login, bookmarkFolder.trim()))
                close()
            })
    }
}

@Composable
private fun NewConnectionChoices(
    library: BookmarkLibrary,
    address: String,
    updateAddress: (String) -> Unit,
    choose: (Bookmark) -> Unit,
    continueManually: () -> Unit,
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
        Field(stringResource(R.string.enter_server_address), address, edit = updateAddress)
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
    ListItem(
        modifier = Modifier.clickable { choose(bookmark) },
        headlineContent = { Text(bookmark.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            val address = bookmark.login.address.substringBefore('?').substringBefore('#').substringAfterLast('@')
            Text(address, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = { HomeIcon(R.drawable.ic_home_server) },
    )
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
    multipleConnections: Boolean,
    disconnect: () -> Unit, panel: ServerPanel?, onPanelOpened: () -> Unit, event: NotificationEvent?, onNotificationOpened: () -> Unit,
    models: List<ConnectionModel>, contacts: () -> Unit,
) {
    val wide = split != null
    val state = model.snapshot
    if (state == null || (state.currentChannel == null && state.rooms.isEmpty())) {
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
    var tab by rememberSaveable("channels_and_chat") { mutableIntStateOf(0) }
    val chatAlongside = split != null && split.detailWidth >= 740.dp
    var locateRequest by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable(state.serverKey, state.identityUid, state.audioGeneration) { mutableStateOf<String?>(null) }
    var chatSelection by rememberSaveable(state.serverKey, state.identityUid) { mutableStateOf<String?>(null) }
    var files by remember(model, state.serverKey, state.identityUid, state.audioGeneration, state.reconnecting) {
        mutableStateOf<Pair<Room, String>?>(null)
    }
    var quickJoin by remember(state.audioGeneration) { mutableStateOf<ULong?>(null) }
    var channelEdit by remember(state.audioGeneration, state.reconnecting) { mutableStateOf<ChannelEditorTarget?>(null) }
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
    var showTemporaryPasswords by remember { mutableStateOf(false) }
    var showTalkRequest by remember { mutableStateOf(false) }
    var offlineRecipient by rememberSaveable(state.serverKey, state.identityUid, stateSaver = OfflineMessageRecipient.saver) {
        mutableStateOf<OfflineMessageRecipient?>(null)
    }
    var showOfflineMessages by rememberSaveable(state.serverKey, state.identityUid) { mutableStateOf(false) }
    var showPrivilegeKey by rememberSaveable { mutableStateOf(false) }
    var showRecordings by rememberSaveable { mutableStateOf(false) }
    var showAudioDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showThreshold by rememberSaveable { mutableStateOf(false) }
    var showProfile by rememberSaveable { mutableStateOf(false) }
    var showPrivateChat by remember(state.serverKey, state.audioGeneration, state.reconnecting) { mutableStateOf(false) }
    var nicknameDraft by remember(model, state.audioGeneration, state.reconnecting) {
        mutableStateOf<String?>(null)
    }
    fun showCurrentChannel() {
        tab = 0
        selected = null
        memberKey = null
        privateChatOrigin = null
        locateRequest++
    }
    val treeAction = when (panel) {
        ServerPanel.TREE_EXPAND -> ChannelTreeAction.EXPAND_ALL
        ServerPanel.TREE_COLLAPSE -> ChannelTreeAction.COLLAPSE_ALL
        ServerPanel.TREE_CREATE -> ChannelTreeAction.CREATE
        else -> null
    }
    LaunchedEffect(panel) {
        if (treeAction != null) {
            if (!wide) tab = 0
            return@LaunchedEffect
        }
        when (panel) {
            ServerPanel.PROFILE -> showProfile = true
            ServerPanel.NICKNAME -> nicknameDraft = state.selfMember()?.name?.takeUnless { state.reconnecting }
            ServerPanel.INBOX -> showOfflineMessages = true
            ServerPanel.PRIVATE_CHAT -> showPrivateChat = true
            ServerPanel.TALK -> {
                memberKey = null
                privateChatOrigin = null
                files = null
                quickJoin = null
                channelEdit = null
                offlineRecipient = null
                showTemporaryPasswords = false
                showTalkRequest = false
                showOfflineMessages = false
                showPrivilegeKey = false
                showRecordings = false
                showAudioDiagnostics = false
                showThreshold = false
                showProfile = false
                showPrivateChat = false
                nicknameDraft = null
                tab = 2
            }
            ServerPanel.SHOW_CURRENT_CHANNEL -> showCurrentChannel()
            ServerPanel.TEMPORARY_PASSWORDS -> showTemporaryPasswords = true
            ServerPanel.PRIVILEGE_KEY -> showPrivilegeKey = true
            ServerPanel.SERVER_INVITE -> serverInviteUrl(model.login.address)?.let { shareInvite(context, it) }
            ServerPanel.TREE_EXPAND, ServerPanel.TREE_COLLAPSE, ServerPanel.TREE_CREATE, null -> return@LaunchedEffect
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
        }
    }
    var newNickname by rememberSaveable { mutableStateOf("") }
    fun showChannel(room: Room) {
        memberKey = null
        selected = room.id.toString()
        privateChatOrigin = null
        if (!(tab == 1 && chatAlongside)) tab = 0
    }
    fun liveSnapshot(): Snapshot? = model.snapshot?.takeIf {
        !it.reconnecting && it.currentChannel != null && it.audioGeneration == state.audioGeneration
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
        ChannelBrowser(model, state, locateRequest, sidebarConnections = connectionRows.takeIf { wide && multipleConnections },
            treeAction = treeAction, onTreeActionHandled = onPanelOpened,
            openChannel = ::showChannel,
            joinChannel = { room ->
                val live = liveSnapshot()
                val target = live?.rooms?.firstOrNull { it.id == room.id }
                if (live != null && target != null && target.id != live.currentChannel) {
                    quickJoin = target.id.takeUnless { target.passwordRequired }
                    showChannel(target)
                }
            },
            copyChannelInvite = { room ->
                if (liveSnapshot()?.currentChannel == room.id) {
                    serverInviteUrl(model.login.address, room.id)?.let { invite ->
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.tree_copy_channel_invite), invite))
                    }
                }
            },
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
            createChannel = { channelEdit = ChannelEditorTarget(null, ChannelEditorAction.CREATE) },
        )
    }
    val detail: @Composable () -> Unit = {
        val currentMember = member
        val displayedRoom = room ?: if (wide) state.rooms.firstOrNull { it.id == state.currentChannel } else null
        if (currentMember != null) key(memberKey) {
            MemberPlayback(model, currentMember, inline = wide, onChat = ::openMemberChat, onWriteOffline = { recipient ->
                memberKey = null
                offlineRecipient = recipient
            }) { memberKey = null }
        } else if (displayedRoom != null) {
            ChannelDialog(
                model = model,
                snapshot = state,
                inline = wide,
                room = displayedRoom,
                online = !state.reconnecting,
                joined = displayedRoom.id == state.currentChannel,
                close = { selected = null },
                details = { member -> memberKey = memberKeyOf(member); if (!wide) selected = null },
                join = { model.join(displayedRoom.id, it) },
                quickJoin = quickJoin == displayedRoom.id,
                consumeQuickJoin = { quickJoin = null },
                onJoined = { joinedChannel ->
                    if (!wide && selected == joinedChannel.toString()) {
                        selected = null
                        memberKey = null
                        privateChatOrigin = null
                        tab = 0
                        locateRequest++
                    }
                },
                edit = { action ->
                    channelEdit = ChannelEditorTarget(displayedRoom, action)
                    if (!wide) selected = null
                },
                subscription = { model.setSubscription(displayedRoom, it) },
                share = serverInviteUrl(model.login.address, displayedRoom.id)?.let { invite -> { shareInvite(context, invite) } },
                files = { password ->
                    files = displayedRoom to password
                    if (!wide) selected = null
                },
            )
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (state.reconnecting) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(R.string.reconnecting), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        Row(Modifier.weight(1f).fillMaxWidth()) {
            if (split != null) {
                Column(Modifier.width(split.sidebarWidth).fillMaxHeight()) {
                    tree()
                }
                ConnectionSplitHandle(split)
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                PrimaryTabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.surface) {
                    listOf(if (wide) R.string.connection_detail else R.string.channels, R.string.chat, R.string.talk_tab).forEachIndexed { index, label ->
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
                                    event?.takeIf { it.kind == NotificationKind.CHAT && it.chatKey == chatSelection }?.chatMessageId,
                                    onNotificationOpened) { chatSelection = it }
                            }
                        }
                        2 -> TalkGroupPanel(model, models)
                    }
                }
            }
        }
        if (!wide && tab == 0 && (member != null || room != null)) detail()
        ConnectedVoiceBar(
            model = model,
            snapshot = state,
            locateChannel = ::showCurrentChannel,
            showThreshold = { showThreshold = true },
            showRecordings = { showRecordings = true },
            showDiagnostics = { showAudioDiagnostics = true },
        )
    }
    channelEdit?.let { target -> ChannelEditor(model, state, target) { channelEdit = null } }
    files?.let { (room, password) ->
        val server = state.serverKey
        if (server != null && state.identityUid.isNotEmpty()) {
            ChannelFiles(stringResource(R.string.channel_files_title, room.name), server, state.identityUid, room.id,
                createJob = { model.channelFiles(room.id, password) },
                isCurrent = {
                    model.snapshot?.let {
                        !it.reconnecting && it.currentChannel != null && it.serverKey == server &&
                            it.identityUid == state.identityUid && it.audioGeneration == state.audioGeneration
                    } == true
                },
                readQuota = { model.readChannelFileQuota(server, state.identityUid, state.audioGeneration) },
            ) { files = null }
        }
    }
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
                    TextButton(onClick = { showProfile = false; contacts() }) { Text(stringResource(R.string.contacts)) }
                    TextButton(onClick = { showProfile = false; showRecordings = true }) {
                        Text(stringResource(R.string.voice_recordings))
                    }
                    TextButton(onClick = { showProfile = false; showAudioDiagnostics = true }) {
                        Text(stringResource(R.string.voice_diagnostics))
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

}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ChannelDialog(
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
    edit: (ChannelEditorAction) -> Unit,
    details: (uniffi.opents_core.RoomMember) -> Unit,
    subscription: (Boolean) -> Unit,
    files: (String) -> Unit,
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
                joinError = OperationIssue(R.string.channel_join_failed, details = failure.javaClass.simpleName)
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

    ServerDetails(inline, stringResource(R.string.channel_details_pane, room.name), close) {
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
                        stringResource(R.string.channel_joined),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            Box {
                IconButton(onClick = { showMenu = true }, enabled = online && !joining) {
                    Icon(painterResource(R.drawable.ic_home_more), stringResource(R.string.channel_manage))
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    channelManagementActions.forEach { (label, action) ->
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
                    Text(stringResource(R.string.channel_topic_value, it), style = MaterialTheme.typography.bodySmall)
                }
                room.description?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                }
                if (room.passwordRequired) {
                    Spacer(Modifier.height(12.dp))
                    Field(stringResource(R.string.channel_password), password, secret = true) { password = it }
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
                        Text(stringResource(R.string.channel_files))
                    }
                    OutlinedButton(enabled = online && !joining, onClick = { subscription(false) }) {
                        Text(stringResource(if (room.subscribed) R.string.unsubscribe else R.string.subscribe))
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = online && !joining, onClick = { subscription(true) }) {
                        Text(stringResource(if (room.subscribed) R.string.unsubscribe_subtree else R.string.subscribe_subtree))
                    }
                    share?.let { TextButton(onClick = it) { Text(stringResource(R.string.share_invite)) } }
                }
            }
            if (room.memberDetails.isNotEmpty()) item {
                HorizontalDivider(Modifier.padding(top = 8.dp, bottom = 12.dp))
                Text(stringResource(R.string.channel_members), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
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

private fun shareInvite(context: android.content.Context, invite: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, invite)
    context.startActivity(Intent.createChooser(send, null))
}
