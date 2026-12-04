package org.opents.android

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import uniffi.opents_core.Snapshot

internal data class AwayTarget(val connection: String, val server: String, val generation: ULong)

internal enum class AwaySource { AVAILABLE, AUTOMATIC, MANUAL }

internal data class DesiredAway(val source: AwaySource, val reason: String?)

internal fun desiredAway(
    selected: Boolean, manualReason: String?, temporaryTalkReturn: Boolean = false,
): DesiredAway = when {
    temporaryTalkReturn -> DesiredAway(AwaySource.AVAILABLE, null)
    manualReason != null -> DesiredAway(AwaySource.MANUAL, manualReason)
    !selected -> DesiredAway(AwaySource.AUTOMATIC, "")
    else -> DesiredAway(AwaySource.AVAILABLE, null)
}

internal class TemporaryTalkReturn(val hold: Any, val target: AwayTarget) {
    fun matches(currentHold: Any, currentTarget: AwayTarget?) = hold === currentHold && target == currentTarget
}

internal fun Snapshot.selfMember() =
    rooms.firstOrNull { it.id == currentChannel }?.memberDetails?.firstOrNull { it.isSelf }


internal class AwayPreferences(private val preferences: SharedPreferences) {
    private val promptKey = "prompt_for_away_reason"

    var promptsForReason by mutableStateOf(preferences.getBoolean(promptKey, true))
        private set

    fun reason(previousServer: String?) = preferences.getString("local_default_reason", null)
        ?: previousServer?.let { preferences.getString(it, null) }.orEmpty()

    fun setReason(reason: String) {
        preferences.edit().putString("local_default_reason", reason).apply()
    }

    fun setPrompt(enabled: Boolean) {
        if (enabled == promptsForReason) return
        preferences.edit().putBoolean(promptKey, enabled).apply()
        promptsForReason = enabled
    }

    fun recordManualAway(reason: String, skipPrompt: Boolean) {
        setReason(reason)
        if (skipPrompt) setPrompt(false)
    }
}
