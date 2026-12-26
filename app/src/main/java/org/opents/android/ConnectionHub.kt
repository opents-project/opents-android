package org.opents.android

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import uniffi.opents_core.ChatScope

class ConnectionTab internal constructor(
    val id: Long,
    val model: ConnectionModel,
    internal val store: ViewModelStore,
)

class ConnectionHub(application: Application) : AndroidViewModel(application) {
    internal val pokes = PokeInbox(ClientNotifications(application)::cancelPoke)
    private val factory = viewModelFactory {
        initializer { ConnectionModel(application, pokes) }
    }
    private var generation = 0L
    internal var windowVisible by mutableStateOf(false)
        private set
    private val layoutPreferences = application.getSharedPreferences("connection_layout", Context.MODE_PRIVATE)
    internal var sidebarFraction by mutableFloatStateOf(layoutPreferences.getFloat("sidebar_fraction", 0f))
        private set

    internal fun resizeSidebar(fraction: Float) {
        sidebarFraction = fraction
    }

    internal fun saveSidebarWidth() {
        layoutPreferences.edit().putFloat("sidebar_fraction", sidebarFraction).apply()
    }

    var tabs by mutableStateOf(listOf(create()))
        private set
    private var homeTabId: Long? = tabs.first().id
    var selectedId by mutableStateOf(tabs.first().id)
        private set
    val selected get() = tabs.first { it.id == selectedId }

    private var draftTab by mutableStateOf<ConnectionTab?>(null)
    val connectionDraft get() = draftTab?.model
    private var draftMonitor: Job? = null
    private val connectionMonitors = mutableMapOf<Long, Job>()
    var endedConnection by mutableStateOf<Pair<Long, String?>?>(null)
        private set

    fun openConnectionDraft() {
        if (draftTab != null) return
        val draft = create()
        draft.model.beginConnectionDraft()
        draftTab = draft
        draftMonitor = viewModelScope.launch {
            snapshotFlow {
                draft.model.active && draft.model.snapshot?.let {
                    it.currentRoom != null && !it.reconnecting && it.error == null
                } == true
            }.first { it }
            if (draftTab !== draft) return@launch
            val idle = tabs.firstOrNull { it.id == homeTabId }
            homeTabId = null
            tabs = tabs + draft
            select(draft.id)
            draft.model.promoteConnectionDraft()
            connectionMonitors[draft.id] = viewModelScope.launch {
                snapshotFlow { draft.model.active }.first { active -> !active }
                val error = draft.model.error
                close(draft.id)
                endedConnection = draft.id to error
            }
            draftTab = null
            draftMonitor = null
            if (idle != null) {
                tabs = tabs - idle
                idle.store.clear()
            }
        }
    }

    fun dismissConnectionDraft() {
        draftMonitor?.cancel()
        draftMonitor = null
        draftTab?.store?.clear()
        draftTab = null
    }

    fun connectBookmark(bookmark: Bookmark) {
        connectLogin(selected.model.bookmarkLogin(bookmark))
    }

    fun connectLogin(login: Login) {
        if (draftTab != null) return
        openConnectionDraft()
        val draft = connectionDraft ?: return
        draft.login = login
        draft.connect()
    }

    fun select(id: Long) {
        if (id == selectedId) return
        pendingVoiceDisconnect = null
        val tab = tabs.firstOrNull { it.id == id } ?: return
        selected.model.setVisible(false)
        selectedId = tab.id
        tab.model.refreshLocalData()
        tab.model.setVisible(windowVisible, selected = true)
    }

    fun close(id: Long) {
        val closing = tabs.firstOrNull { it.id == id } ?: return
        connectionMonitors.remove(id)?.cancel()
        if (selectedId == id) {
            if (tabs.size == 1) {
                val home = create()
                homeTabId = home.id
                tabs = tabs + home
            }
            val index = tabs.indexOf(closing)
            select(tabs[if (index > 0) index - 1 else 1].id)
        }
        tabs = tabs - closing
        closing.store.clear()
    }

    fun dismissEndedConnection(id: Long) {
        if (endedConnection?.first == id) endedConnection = null
    }

    fun setVisible(isVisible: Boolean) {
        windowVisible = isVisible
        selected.model.setVisible(windowVisible, selected = true)
    }

    fun receiveInvite(link: String) {
        dismissConnectionDraft()
        openConnectionDraft()
        connectionDraft?.receiveInvite(link)
    }

    internal var openTalkRequest by mutableStateOf<VoiceNotificationTarget?>(null)
        private set

    internal var notificationEvent by mutableStateOf<NotificationEvent?>(null)
        private set

    internal fun voiceSessionStatus(): VoiceSessionStatus? {
        val active = tabs.filter { it.model.active }
        if (active.isEmpty()) return null
        val app = getApplication<OpenTsApplication>()
        val mute = app.localVoiceMute
        val hasTalkChannels = app.talkGroups.groups.hasTalkTargets()
        val connections = active.sortedByDescending { it.id == selectedId }.map { tab ->
            val model = tab.model
            val snapshot = model.snapshot
            val room = snapshot?.rooms?.firstOrNull { it.id == snapshot.currentRoom }
            val ready = snapshot?.currentRoom != null && !snapshot.reconnecting && snapshot.error == null
            VoiceConnectionStatus(
                target = tab.voiceTarget(),
                server = snapshot?.server.orEmpty(),
                room = room?.name,
                reconnecting = snapshot?.reconnecting == true,
                connected = ready,
                connectedAtMillis = tab.model.voiceConnectedAtMillis,
                hasTalkChannels = hasTalkChannels,
                audioGeneration = snapshot?.audioGeneration ?: 0u,
                mute = mute.intent,
                muteRevision = mute.revision,
                voiceLabel = if (!ready) null else voiceStatusLabel(
                    room, model.transmissionMode, mute.intent,
                    away = model.manuallyAway || snapshot.confirmedTalkAway,
                    playback = model.playbackEnabled,
                    input = model.microphoneAvailable && model.talkAudio?.canCapture == true,
                    paused = model.calibrating || model.talkGroups.held ||
                        (model.transmissionMode != TransmissionMode.PUSH_TO_TALK && !model.sharingMicrophone),
                ),
            )
        }
        return VoiceSessionStatus(connections)
    }

    private fun ConnectionTab.voiceTarget() = VoiceNotificationTarget(id, model.notificationConnection)

    private fun findVoiceNotificationTab(target: VoiceNotificationTarget): ConnectionTab? = tabs.firstOrNull {
        it.model.active && it.voiceTarget() == target
    }

    private var pendingVoiceDisconnect by mutableStateOf<VoiceDisconnectRequest?>(null)

    internal val voiceDisconnectConfirmation: VoiceDisconnectConfirmation?
        get() {
            val request = pendingVoiceDisconnect ?: return null
            val tab = findVoiceNotificationTab(request.target) ?: return null
            val state = tab.model.snapshot ?: return null
            val ready = !state.reconnecting && state.currentRoom != null && state.error == null
            if (!request.matches(tab.voiceTarget(), state.audioGeneration, ready)) return null
            val other = tabs.filter { it !== tab && it.model.active }.mapNotNull { it.model.snapshot }
            val duplicate = hasVoiceServerCollision(state.serverKey, state.server, other.map { it.serverKey to it.server })
            return VoiceDisconnectConfirmation(
                request, state.server.ifBlank { tab.model.connectingAddress }, duplicate, tabs.indexOf(tab) + 1,
                state.selfMember()?.name?.takeIf(String::isNotBlank),
                state.rooms.firstOrNull { it.id == state.currentRoom }?.name?.takeIf(String::isNotBlank),
                other.count { !it.reconnecting && it.currentRoom != null && it.error == null },
            )
        }

    internal fun disconnectFromNotification(request: VoiceDisconnectRequest) {
        val tab = findVoiceNotificationTab(request.target) ?: return
        if (voiceSessionStatus().notificationConnection()?.target != request.target) return
        val state = tab.model.currentTalkSnapshot() ?: return
        if (request.matches(tab.voiceTarget(), state.audioGeneration, state.error == null)) close(tab.id)
    }

    internal fun askVoiceDisconnect(request: VoiceDisconnectRequest) {
        val tab = findVoiceNotificationTab(request.target) ?: return
        val state = tab.model.currentTalkSnapshot() ?: return
        if (request.matches(tab.voiceTarget(), state.audioGeneration, state.error == null)) pendingVoiceDisconnect = request
    }

    internal fun dismissVoiceDisconnect(request: VoiceDisconnectRequest) {
        if (pendingVoiceDisconnect == request) pendingVoiceDisconnect = null
    }

    internal fun confirmVoiceDisconnect(request: VoiceDisconnectRequest) {
        if (pendingVoiceDisconnect != request) return
        pendingVoiceDisconnect = null
        val tab = findVoiceNotificationTab(request.target) ?: return
        val state = tab.model.currentTalkSnapshot() ?: return
        if (request.matches(tab.voiceTarget(), state.audioGeneration, state.error == null)) close(tab.id)
    }

    internal fun openVoiceNotification(target: VoiceNotificationTarget) {
        findVoiceNotificationTab(target)?.let { select(it.id) }
    }

    internal fun openTalkFromNotification(target: VoiceNotificationTarget) {
        val tab = findVoiceNotificationTab(target) ?: return
        val requested = voiceSessionStatus()?.connections?.firstOrNull { it.target == target }
        if (!requested.offersOpenTalk()) return
        select(tab.id)
        notificationEvent = null
        openTalkRequest = target
    }

    internal fun consumeOpenTalkRequest(target: VoiceNotificationTarget): Boolean {
        if (openTalkRequest != target) return false
        openTalkRequest = null
        val tab = findVoiceNotificationTab(target) ?: return false
        if (tab.id != selectedId) return false
        return voiceSessionStatus()?.connections?.firstOrNull { it.target == target }.offersOpenTalk()
    }

    internal fun replyToPoke(poke: PendingPoke) {
        if (pokes.entries.none { it.id == poke.id }) return
        val tab = tabs.firstOrNull { it.model.notificationConnection == poke.connection } ?: return
        val state = tab.model.snapshot ?: return
        val member = poke.recipient(tab.model.notificationConnection, state) ?: return
        val key = ChatScope.Direct(member.clientId, member.uid ?: return).draftKey()
        tab.model.nameChat(key, member.name)
        select(tab.id)
        notificationEvent = NotificationEvent(NotificationKind.POKE, poke.connection, state.server,
            poke.sender, poke.message, chatKey = key, pokeId = poke.id)
        pokes.dismiss(poke.id)
        pokes.close()
    }

    internal fun receiveNotification(event: NotificationEvent) {
        if (event.kind == NotificationKind.POKE) {
            // A stale notification must not resurrect a dismissed, blocked or disconnected poke.
            pokes.openNotification(event.connection, event.pokeId)
            return
        }
        tabs.firstOrNull { it.model.active && it.model.notificationConnection == event.connection }
            ?.let { select(it.id) }
        notificationEvent = event
    }

    internal fun dismissNotification() {
        notificationEvent = null
    }

    private fun create(): ConnectionTab {
        val store = ViewModelStore()
        val model = ViewModelProvider(store, factory)[ConnectionModel::class.java]
        model.canBecomeAvailable = { tabs.all { it.model === model || it.model.parkedForAnotherConnection } }
        model.setVisible(false)
        return ConnectionTab(++generation, model, store)
    }

    override fun onCleared() {
        dismissConnectionDraft()
        tabs.forEach { it.store.clear() }
        getApplication<OpenTsApplication>().stopVoiceServiceWhenIdle()
    }
}
