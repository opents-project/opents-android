package org.opents.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID
import uniffi.opents_core.ClientPoke
import uniffi.opents_core.Snapshot

internal data class PendingPoke(
    val connection: String,
    val generation: ULong,
    val sender: String,
    val uid: String?,
    val message: String,
    val preview: Boolean,
    val id: String = UUID.randomUUID().toString(),
) {
    fun recipient(currentConnection: String, state: Snapshot?) = uid?.takeIf {
        it.isNotBlank() && currentConnection == connection && state != null && !state.reconnecting &&
            state.currentRoom != null && state.error == null && state.audioGeneration == generation
    }?.let { senderUid ->
        state?.rooms?.asSequence()?.flatMap { it.memberDetails.asSequence() }
            ?.singleOrNull { !it.isSelf && it.uid == senderUid }
    }
}

// Shared by all live tabs. A banner timing out never acknowledges the underlying poke.
internal class PokeInbox(private val cancelNotification: (String) -> Unit) {
    var entries by mutableStateOf<List<PendingPoke>>(emptyList())
        private set
    var showingList by mutableStateOf(false)
        private set
    var focusId by mutableStateOf<String?>(null)
        private set
    val banner get() = entries.firstOrNull { it.preview }
    val newestFirst get() = entries.asReversed()

    fun receive(connection: String, generation: ULong, pokes: List<ClientPoke>, foreground: Boolean): List<PendingPoke> {
        if (pokes.isEmpty()) return emptyList()
        val incoming = pokes.takeLast(20).map {
            PendingPoke(connection, generation, it.sender, it.senderUid, it.message, foreground && !showingList)
        }
        val expired = entries.filter { it.connection == connection }.dropLast(20 - incoming.size)
        expired.forEach { cancelNotification(it.id) }
        entries = (entries - expired.toSet()) + incoming
        return incoming
    }

    fun collapse(id: String) {
        entries = entries.map { if (it.id == id) it.copy(preview = false) else it }
    }

    fun openNotification(connection: String, id: String?) {
        if (entries.any { it.connection == connection && it.id == id }) open(id)
    }

    fun retainSession(connection: String, generation: ULong?) {
        removeIf { it.connection == connection && it.generation != generation }
    }

    fun collapseAll() {
        entries = entries.map { if (it.preview) it.copy(preview = false) else it }
    }

    fun open(id: String? = null) {
        if (entries.isEmpty()) return
        collapseAll()
        focusId = id
        showingList = true
    }

    fun close() {
        showingList = false
        focusId = null
    }

    fun removeIf(matches: (PendingPoke) -> Boolean) {
        val removed = entries.filter(matches)
        if (removed.isEmpty()) return
        entries = entries - removed.toSet()
        if (entries.isEmpty()) close()
        removed.forEach { cancelNotification(it.id) }
    }

    fun dismiss(id: String) = removeIf { it.id == id }
}
