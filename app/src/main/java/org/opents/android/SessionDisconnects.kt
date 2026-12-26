package org.opents.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.opents_core.Session

// Called on the main thread. The application scope outlives activity and view-model teardown.
internal class SessionDisconnects(private val scope: CoroutineScope, context: Context) {
    private val connectivity by lazy { context.getSystemService(ConnectivityManager::class.java) }
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var route: DefaultRoute<Network>? = null

    private class Entry {
        var released = false
        var request: Job? = null
    }

    private val open = mutableMapOf<Session, Entry>()
    private val idle = MutableStateFlow(true)
    val isIdle get() = idle.value

    fun track(session: Session) {
        open[session] = Entry()
        idle.value = false
        if (callback == null) observeRoute()
        if (route?.offline == true) session.networkChanged(false)
    }

    // Use the system default, including LAN-only Wi-Fi. INTERNET validation would
    // incorrectly pause retries to servers that are only reachable locally.
    private fun observeRoute() {
        val manager = connectivity ?: return
        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (callback === this) route?.available(network)
            }

            override fun onLost(network: Network) {
                if (callback === this) route?.lost(network)
            }
        }
        try {
            manager.registerDefaultNetworkCallback(listener, Handler(Looper.getMainLooper()))
            callback = listener
            route = DefaultRoute(manager.activeNetwork) { available ->
                open.forEach { (session, entry) ->
                    if (entry.request == null) session.networkChanged(available)
                }
            }
        } catch (failure: RuntimeException) {
            stopObservingRoute()
            // Keep core retries enabled if Android denies network observation.
            android.util.Log.w("OpenTS", "Default network monitoring unavailable", failure)
        }
    }

    private fun stopObservingRoute() {
        val listener = callback ?: return
        callback = null
        route = null
        try {
            connectivity?.unregisterNetworkCallback(listener)
        } catch (failure: RuntimeException) {
            android.util.Log.w("OpenTS", "Could not unregister default network callback", failure)
        }
    }

    fun disconnectAll(): List<Job> = open.toList().map { (session, entry) ->
        requestDisconnect(session, entry)
    }

    fun release(session: Session) {
        val entry = open.getValue(session)
        entry.released = true
        if (requestDisconnect(session, entry).isCompleted) closeReleased(session)
    }

    suspend fun awaitIdle() {
        idle.first { it }
    }

    private fun requestDisconnect(session: Session, entry: Entry): Job {
        entry.request?.let { return it }
        session.disconnect()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                withTimeoutOrNull(3_000) { session.awaitDisconnect() }
            } finally {
                if (entry.released) closeReleased(session)
            }
        }
        entry.request = job
        if (open.values.all { it.request != null }) stopObservingRoute()
        job.start()
        return job
    }

    private fun closeReleased(session: Session) {
        if (open.remove(session) == null) return
        session.close()
        idle.value = open.isEmpty()
    }
}

// onAvailable can report a replacement before onLost for the previous network.
internal class DefaultRoute<N : Any>(private var current: N?, private val changed: (Boolean) -> Unit) {
    val offline get() = current == null

    fun available(network: N) {
        if (current == network) return
        current = network
        changed(true)
    }

    fun lost(network: N) {
        if (current != network) return
        current = null
        changed(false)
    }
}
