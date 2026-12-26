package org.opents.android

import uniffi.opents_core.Snapshot

internal data class ActiveTransmission(val room: ULong, val generation: ULong) {
    fun stillAvailable(state: Snapshot): Boolean =
        state.error == null && !state.reconnecting && state.currentRoom == room && state.audioGeneration == generation &&
            state.rooms.firstOrNull { it.id == room }?.mayTransmit() == true
}

// A brief intercom press can interrupt continuous room speech. Entering full-screen
// intercom ends that intent, even if a press was already holding the microphone.
internal class RoomCaptureResume {
    private var interrupted: ActiveTransmission? = null
    var controlsVisible = false
        set(shown) {
            field = shown
            if (!shown) cancel()
        }

    fun pause(mode: TransmissionMode, transmission: ActiveTransmission?) {
        interrupted = transmission?.takeIf { controlsVisible && mode == TransmissionMode.CONTINUOUS }
    }

    fun cancel() {
        interrupted = null
    }

    fun consumeAutomaticStart(mode: TransmissionMode, state: Snapshot, activationAttempted: Boolean): Boolean {
        val previous = interrupted
        interrupted = null
        if (!controlsVisible || state.reconnecting || state.error != null || state.currentRoom == null) return false
        return when (mode) {
            TransmissionMode.VOICE_ACTIVATION -> !activationAttempted
            TransmissionMode.CONTINUOUS -> previous?.stillAvailable(state) == true
            TransmissionMode.PUSH_TO_TALK -> false
        }
    }
}
