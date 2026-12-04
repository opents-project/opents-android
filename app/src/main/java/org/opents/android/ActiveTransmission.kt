package org.opents.android

import uniffi.opents_core.Snapshot

internal data class ActiveTransmission(val room: ULong, val generation: ULong) {
    fun stillAvailable(state: Snapshot): Boolean =
        !state.reconnecting && state.currentRoom == room && state.audioGeneration == generation &&
            state.rooms.firstOrNull { it.id == room }?.mayTransmit() == true
}
