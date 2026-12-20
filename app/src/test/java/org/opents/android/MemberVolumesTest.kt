package org.opents.android

import org.junit.Assert.*
import org.junit.Test
import uniffi.opents_core.*

class MemberVolumesTest {
    private val guest = RoomMember(
        7u, 99uL, "Guest", false, "guest", null, 0u, null, 0, false, null,
        false, false, emptyList(), null, null, null, null, null, null, true, false, true, false,
    )
    private fun state(vararg members: RoomMember, server: String? = "ts3:A:1"): Snapshot {
        val room = Room(1uL, 0uL, 0uL, "Lobby", 0u, "Opus Voice", true, "permanent",
            members.map { it.name }, members.toList(), true, false, null, null, null, null)
        return Snapshot("Fixture", server, false, 8uL, listOf(room), emptyList(), 1uL,
            emptyList(), "local", null)
    }

    private val saved = mutableMapOf<String, Float>()
    private var reads = 0
    private var writes = 0
    private fun session() = MemberVolumes({ reads++; saved[it] }) { key, gain ->
        writes++
        if (gain == null) saved.remove(key) else saved[key] = gain
    }

    private val initial = SpeakerMix(1f, -0.3f, true)
    private val updates = mutableListOf<SpeakerMix>()
    private fun MemberVolumes.observe(snapshot: Snapshot) {
        restore(snapshot, { initial }) { _, mix -> updates.add(mix) }
    }

    @Test fun newSessionAndLateJoinRestoreOnlyGainOnceDespiteIdAndNameChanges() {
        val original = session()
        original.observe(state(guest))
        original.save(guest, 1.6f)
        original.save(guest, 1.6f)
        val next = session()
        next.observe(state())
        val renamed = guest.copy(clientId = 3u, databaseId = 43uL, name = "Other")
        repeat(5) { next.observe(state(renamed)) }
        assertEquals(listOf(initial.copy(gain = 1.6f)), updates)
        assertEquals(2, reads)
        assertEquals(1, writes)
    }

    @Test fun sameNameAndDatabaseIdDoNotShareGainAcrossServersOrMembers() {
        val original = session()
        original.observe(state(guest))
        original.save(guest, 0f)
        session().observe(state(guest, server = "ts3:B:1"))
        session().observe(state(guest.copy(uid = "another")))
        assertTrue(updates.isEmpty())
        session().observe(state(guest))
        assertEquals(listOf(initial.copy(gain = 0f)), updates)
    }

    @Test fun unityDeletesAndInvalidValuesDoNotOverwrite() {
        val volumes = session()
        volumes.observe(state(guest))
        volumes.save(guest, 2f)
        volumes.save(guest, Float.NaN)
        volumes.save(guest, -1f)
        assertEquals(listOf(2f), saved.values.toList())
        volumes.save(guest, 1f)
        assertTrue(saved.isEmpty())
        session().observe(state(guest))
        assertTrue(updates.isEmpty())
    }

    @Test fun skipIncompleteOrDisconnectedSnapshotsAndWaitForStableIdentity() {
        val volumes = session()
        volumes.observe(state(guest, server = null))
        volumes.observe(state(guest, server = " "))
        volumes.observe(state(guest).copy(reconnecting = true))
        volumes.observe(state(guest).copy(currentRoom = null))
        volumes.observe(state(guest.copy(uid = null), guest.copy(uid = " "),
            guest.copy(isSelf = true), guest.copy(databaseId = 0uL)))
        volumes.save(guest, 0f)
        assertEquals(0, reads)
        assertEquals(0, writes)
        volumes.observe(state(guest))
        assertEquals(1, reads)
    }
}
