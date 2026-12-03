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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class ConnectionTab internal constructor(
    val id: Long,
    val model: ConnectionModel,
    internal val store: ViewModelStore,
)

class ConnectionHub(application: Application) : AndroidViewModel(application) {
    private val factory = ViewModelProvider.AndroidViewModelFactory.getInstance(application)
    private var generation = 0L
    private var visible = false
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
                    it.currentChannel != null && !it.reconnecting && it.error == null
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
        val tab = tabs.firstOrNull { it.id == id } ?: return
        selected.model.setVisible(false)
        selectedId = tab.id
        tab.model.refreshLocalData()
        tab.model.setVisible(visible, selected = true)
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
        visible = isVisible
        selected.model.setVisible(visible, selected = true)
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
        val connections = active.sortedByDescending { it.id == selectedId }.map { tab ->
            val snapshot = tab.model.snapshot
            VoiceConnectionStatus(
                target = VoiceNotificationTarget(tab.id, tab.model.notificationConnection),
                server = snapshot?.server.orEmpty(),
                channel = snapshot?.let { state -> state.rooms.firstOrNull { it.id == state.currentChannel }?.name },
                reconnecting = snapshot?.reconnecting == true,
                connected = snapshot?.currentChannel != null && !snapshot.reconnecting && snapshot.error == null,
                connectedAtMillis = tab.model.voiceConnectedAtMillis,
                hasTalkChannels = tab.model.talkGroups.groups.isNotEmpty(),
            )
        }
        return VoiceSessionStatus(connections)
    }

    init {
        viewModelScope.launch {
            getApplication<OpenTsApplication>().voiceDisconnectRequests.collect { target ->
                findVoiceNotificationTab(target)?.let { close(it.id) }
            }
        }
    }

    private fun findVoiceNotificationTab(target: VoiceNotificationTarget): ConnectionTab? = tabs.firstOrNull {
        it.id == target.tabId && it.model.active && it.model.notificationConnection == target.connectionToken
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

    internal fun receiveNotification(event: NotificationEvent) {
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
        model.setVisible(false)
        return ConnectionTab(++generation, model, store)
    }

    override fun onCleared() {
        dismissConnectionDraft()
        tabs.forEach { it.store.clear() }
        getApplication<OpenTsApplication>().stopVoiceServiceWhenIdle()
    }
}
