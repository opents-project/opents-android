package org.opents.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue

internal data class VoiceMuteIntent(val microphone: Boolean = false, val output: Boolean = false) {
    val blocksSending get() = microphone || output
}

// Models and UI access the local intent on the main thread.
internal class LocalVoiceMute(
    initial: VoiceMuteIntent,
    private val feedback: (String) -> Unit = {},
    private val changed: (VoiceMuteIntent) -> Unit,
) {
    var revision by mutableLongStateOf(0L)
        private set
    var intent by mutableStateOf(initial)
        private set
    private val listeners = mutableSetOf<(VoiceMuteIntent) -> Unit>()

    fun add(listener: (VoiceMuteIntent) -> Unit) {
        listeners += listener
        listener(intent)
    }

    fun remove(listener: (VoiceMuteIntent) -> Unit) {
        listeners -= listener
    }

    fun toggleMicrophone() = update(intent.copy(microphone = !intent.microphone))

    fun toggleOutput() = update(intent.copy(output = !intent.output))

    private fun update(next: VoiceMuteIntent) {
        val previous = intent
        revision++
        intent = next
        changed(next)
        listeners.forEach { it(next) }
        // One action can update several sessions. Emit once, after applying mute to all of them.
        if (previous.output != next.output) {
            feedback(if (next.output) "speaker.muted" else "speaker.unmuted")
        } else if (!next.output && previous.microphone != next.microphone) {
            feedback(if (next.microphone) "mic.muted" else "mic.unmuted")
        }
    }
}
