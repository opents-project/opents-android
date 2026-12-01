package org.opents.android

import uniffi.opents_core.Snapshot
import uniffi.opents_core.WhisperTargets

internal fun Snapshot.visibleWhisperTargets(
    selectedChannels: Set<ULong>,
    selectedMembers: Set<String>,
): WhisperTargets? {
    if (selectedChannels.isEmpty() && selectedMembers.isEmpty()) return null
    val channels = rooms.map { it.id }.filter { it in selectedChannels }.distinct().sorted()
    val members = rooms.asSequence()
        .flatMap { it.memberDetails.asSequence() }
        .filterNot { it.isSelf }
        .mapNotNull { it.uid }
        .filter { it in selectedMembers }
        .distinct()
        .sorted()
        .toList()
    if (channels.isEmpty() && members.isEmpty()) return null
    return WhisperTargets(channels, members)
}
