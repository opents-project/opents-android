package org.opents.android

import uniffi.opents_core.Snapshot

internal data class ActiveTransmission(val channel: ULong, val generation: ULong) {
    fun stillAvailable(state: Snapshot): Boolean =
        !state.reconnecting && state.currentChannel == channel && state.audioGeneration == generation &&
            state.rooms.firstOrNull { it.id == channel }?.mayTransmit() == true
}
