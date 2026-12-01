package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WhisperTargetStoreTest {
    private val disk = mutableMapOf<String, String>()
    private val account = ChatHistoryAccount("first server", "first identity")

    private fun store() = WhisperTargetStore(disk::get) { key, value ->
        if (value == null) disk.remove(key) else disk[key] = value
    }

    @Test fun restoresMixedTargetsAndIsolatesServerAndIdentity() {
        val shared = store()
        val otherIdentity = account.copy(identity = "other identity")
        val otherServer = account.copy(server = "other server")
        shared.update(account) { it.toggleChannel(ULong.MAX_VALUE, "Large Channel") }
        shared.update(account) { it.toggleMember("peer-uid", "Peer") }
        shared.update(otherIdentity) { it.toggleMember("peer-uid", "Other Peer") }
        shared.update(otherServer) { it.toggleChannel(ULong.MAX_VALUE, "Other Channel") }

        val restored = store()
        listOf(account, otherIdentity, otherServer).forEach(restored::open)
        assertEquals(WhisperTargetSelection(mapOf(ULong.MAX_VALUE to "Large Channel"), mapOf("peer-uid" to "Peer")),
            restored.selection(account))
        assertEquals(WhisperTargetSelection(members = mapOf("peer-uid" to "Other Peer")), restored.selection(otherIdentity))
        assertEquals(WhisperTargetSelection(channels = mapOf(ULong.MAX_VALUE to "Other Channel")), restored.selection(otherServer))

        restored.update(otherIdentity) { WhisperTargetSelection.EMPTY }
        assertFalse(disk.containsKey(otherIdentity.storageKey))
        assertEquals(shared.selection(account), restored.selection(account))
    }

    @Test fun deletingUnavailableTargetsByIdDoesNotAffectOthersOrRecreateThem() {
        val shared = store()
        val other = account.copy(identity = "another identity")
        shared.update(account) {
            it.toggleChannel(3uL, "Former room").toggleMember("offline-peer", "Same name")
                .toggleMember("other-peer", "Same name")
        }
        shared.update(other) { it.toggleMember("offline-peer", "Peer") }

        shared.update(account) { it.removeMember("offline-peer").removeChannel(3uL) }
        shared.update(account) { it.removeMember("offline-peer").removeChannel(3uL) }

        val restored = store()
        restored.open(account)
        restored.open(other)
        assertEquals(WhisperTargetSelection(members = mapOf("other-peer" to "Same name")), restored.selection(account))
        assertEquals(WhisperTargetSelection(members = mapOf("offline-peer" to "Peer")), restored.selection(other))
    }

    @Test fun channelAndMemberSelectionsShareTheLimitAndCanStillBeRemoved() {
        val local = store()
        local.update(account) { selection ->
            (1uL..31uL).fold(selection) { current, id -> current.toggleChannel(id, id.toString()) }
        }
        local.update(account) { it.toggleMember("last-member", "Member") }
        local.update(account) { it.toggleChannel(32uL, "Over limit") }
        assertEquals(31, local.selection(account).channels.size)
        assertEquals(setOf("last-member"), local.selection(account).members.keys)

        local.update(account) { it.toggleMember("last-member", "Member").toggleChannel(32uL, "Inside limit") }
        assertEquals(32, local.selection(account).channels.size)
        assertEquals(emptyMap<String, String>(), local.selection(account).members)
    }
}
