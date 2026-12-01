package org.opents.android

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import org.json.JSONObject
import uniffi.opents_core.Snapshot

internal data class WhisperTargetSelection(
    val channels: Map<ULong, String> = emptyMap(),
    val members: Map<String, String> = emptyMap(),
) {
    private val count get() = channels.size + members.size

    fun toggleChannel(id: ULong, name: String): WhisperTargetSelection = when {
        id in channels -> removeChannel(id)
        count < MAXIMUM_COUNT -> copy(channels = channels + (id to name))
        else -> this
    }

    fun toggleMember(uid: String, name: String): WhisperTargetSelection = when {
        uid in members -> removeMember(uid)
        uid.isNotBlank() && count < MAXIMUM_COUNT -> copy(members = members + (uid to name))
        else -> this
    }

    fun removeChannel(id: ULong) = copy(channels = channels - id)

    fun removeMember(uid: String) = copy(members = members - uid)

    fun active(snapshot: Snapshot) = snapshot.visibleWhisperTargets(channels.keys, members.keys)

    companion object {
        const val MAXIMUM_COUNT = 32
        val EMPTY = WhisperTargetSelection()
    }
}

internal fun Snapshot.connectedChatAccount(): ChatHistoryAccount? {
    val server = serverKey?.takeIf { it.isNotBlank() } ?: return null
    if (reconnecting || currentChannel == null || identityUid.isBlank()) return null
    return ChatHistoryAccount(server, identityUid)
}

// Main-thread store shared by tabs. An edit starts from the latest account value.
internal class WhisperTargetStore(
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
) {
    private val entries = mutableStateMapOf<ChatHistoryAccount, WhisperTargetSelection>()

    fun open(account: ChatHistoryAccount) {
        if (account !in entries) {
            entries[account] = runCatching { read(account.storageKey)?.let(::decode) }.getOrNull()
                ?: WhisperTargetSelection.EMPTY
        }
    }

    fun selection(account: ChatHistoryAccount): WhisperTargetSelection =
        entries[account] ?: WhisperTargetSelection.EMPTY

    fun update(account: ChatHistoryAccount, edit: (WhisperTargetSelection) -> WhisperTargetSelection) {
        open(account)
        val previous = selection(account)
        val next = edit(previous)
        if (next == previous) return
        val value = next.takeUnless { it == WhisperTargetSelection.EMPTY }?.let(::encode)
        write(account.storageKey, value)
        entries[account] = next
    }

    private fun encode(selection: WhisperTargetSelection): String = JSONObject()
        .put("channels", JSONObject(selection.channels.mapKeys { it.key.toString() }))
        .put("members", JSONObject(selection.members))
        .toString()

    private fun decode(text: String): WhisperTargetSelection {
        val saved = JSONObject(text)
        val channels = saved.getJSONObject("channels")
        val members = saved.getJSONObject("members")
        if (channels.length() + members.length() > WhisperTargetSelection.MAXIMUM_COUNT) {
            return WhisperTargetSelection.EMPTY
        }
        return WhisperTargetSelection(
            channels = channels.keys().asSequence().associate { it.toULong() to channels.getString(it) },
            members = members.keys().asSequence().filter(String::isNotBlank).associateWith(members::getString),
        )
    }

    companion object {
        private var instance: WhisperTargetStore? = null

        fun shared(context: Context): WhisperTargetStore = instance ?: run {
            val prefs = context.applicationContext.getSharedPreferences("whisper_targets_v1", Context.MODE_PRIVATE)
            WhisperTargetStore(
                read = { prefs.getString(it, null) },
                write = { key, value -> prefs.edit().putString(key, value).apply() },
            ).also { instance = it }
        }
    }
}
