package org.opents.android

import android.content.SharedPreferences
import uniffi.opents_core.RoomMember
import uniffi.opents_core.Snapshot
import uniffi.opents_core.SpeakerMix

// One tracker per audio session. The core mixes by database ID, which is not a persistent identity.
internal class MemberVolumes(
    private val read: (String) -> Float?,
    private val write: (String, Float?) -> Unit,
) {
    constructor(preferences: SharedPreferences) : this(
        read = { key -> preferences.getFloat(key, 1f) },
        write = { key, gain ->
            val editor = preferences.edit()
            if (gain == null) editor.remove(key) else editor.putFloat(key, gain)
            editor.apply()
        },
    )

    private class Applied(val uid: String, var gain: Float)
    private val applied = mutableMapOf<ULong, Applied>()
    private var server: String? = null

    fun restore(
        state: Snapshot,
        current: (RoomMember) -> SpeakerMix,
        apply: (RoomMember, SpeakerMix) -> Unit,
    ) {
        if (state.reconnecting || state.currentRoom == null) return
        val key = state.serverKey?.takeIf { it.isNotBlank() } ?: return
        if (server != key) {
            applied.clear()
            server = key
        }
        for (room in state.rooms) for (member in room.memberDetails) {
            val uid = member.uid
            if (member.isSelf || member.databaseId == 0uL || uid.isNullOrBlank()) continue
            val previous = applied[member.databaseId]
            if (previous?.uid == uid) continue
            val gain = read("$key:$uid")?.takeIf { it in 0f..2f } ?: 1f
            applied[member.databaseId] = Applied(uid, gain)
            if (gain == 1f && previous == null) continue
            val mix = current(member)
            if (gain != mix.gain) apply(member, mix.copy(gain = gain))
        }
    }

    fun save(member: RoomMember, gain: Float) {
        val key = server ?: return
        val uid = member.uid ?: return
        val last = applied[member.databaseId] ?: return
        if (member.isSelf || last.uid != uid || last.gain == gain || gain !in 0f..2f) return
        last.gain = gain
        write("$key:$uid", gain.takeUnless { it == 1f })
    }
}
