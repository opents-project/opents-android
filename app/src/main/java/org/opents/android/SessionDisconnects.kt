package org.opents.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.opents_core.Session

// Called on the main thread. The application scope outlives activity and view-model teardown.
internal class SessionDisconnects(private val scope: CoroutineScope) {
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
        job.start()
        return job
    }

    private fun closeReleased(session: Session) {
        if (open.remove(session) == null) return
        session.close()
        idle.value = open.isEmpty()
    }
}
