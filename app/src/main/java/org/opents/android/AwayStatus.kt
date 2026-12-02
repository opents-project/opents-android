package org.opents.android

import uniffi.opents_core.Snapshot

internal data class AwayTarget(val connection: String, val server: String, val generation: ULong)

internal fun Snapshot.selfMember() =
    rooms.firstOrNull { it.id == currentChannel }?.memberDetails?.firstOrNull { it.isSelf }
