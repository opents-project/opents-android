package org.opents.android

import android.app.Application
import android.content.Intent
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore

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
    var selectedId by mutableStateOf(tabs.first().id)
        private set
    val selected get() = tabs.first { it.id == selectedId }

    fun add() {
        val tab = create()
        tab.model.login = Login(nickname = tab.model.login.nickname)
        tab.model.showConnectionForm = true
        tabs = tabs + tab
        select(tab.id)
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
        if (tabs.size == 1) return
        val closing = tabs.firstOrNull { it.id == id } ?: return
        if (selectedId == id) {
            val index = tabs.indexOf(closing)
            select(tabs[if (index > 0) index - 1 else 1].id)
        }
        tabs = tabs - closing
        closing.store.clear()
    }

    fun setVisible(isVisible: Boolean) {
        visible = isVisible
        selected.model.setVisible(visible, selected = true)
    }

    fun receiveInvite(link: String) {
        if (parseServerInvite(link) != null && selected.model.active) add()
        selected.model.receiveInvite(link)
    }

    internal var notificationEvent by mutableStateOf<NotificationEvent?>(null)
        private set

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
        tabs.forEach { it.store.clear() }
        val app = getApplication<Application>()
        app.stopService(Intent(app, VoiceSessionService::class.java))
    }
}
