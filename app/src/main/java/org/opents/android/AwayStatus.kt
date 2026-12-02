package org.opents.android

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import uniffi.opents_core.Snapshot

internal data class AwayTarget(val connection: String, val server: String, val generation: ULong)

internal fun Snapshot.selfMember() =
    rooms.firstOrNull { it.id == currentChannel }?.memberDetails?.firstOrNull { it.isSelf }


internal class AwayPreferences(private val preferences: SharedPreferences) {
    private val promptKey = "prompt_for_away_reason"

    var promptsForReason by mutableStateOf(preferences.getBoolean(promptKey, true))
        private set
    var promptRevision = 0L
        private set

    fun reason(server: String): String = preferences.getString(server, "").orEmpty()

    fun setReason(server: String, reason: String) {
        preferences.edit().putString(server, reason).apply()
    }

    fun setPrompt(enabled: Boolean) {
        if (enabled == promptsForReason) return
        preferences.edit().putBoolean(promptKey, enabled).apply()
        promptsForReason = enabled
        promptRevision++
    }

    fun recordConfirmedAway(server: String, reason: String, skipPromptRevision: Long?) {
        val update = preferences.edit().putString(server, reason)
        val skip = promptsForReason && skipPromptRevision == promptRevision
        if (skip) update.putBoolean(promptKey, false)
        update.apply()
        if (skip) {
            promptsForReason = false
            promptRevision++
        }
    }
}
