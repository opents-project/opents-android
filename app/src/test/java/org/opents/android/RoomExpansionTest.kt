package org.opents.android

import org.junit.Assert.*
import org.junit.Test
import uniffi.opents_core.Room
import uniffi.opents_core.RoomMember

class RoomExpansionTest {
    private val guest = RoomMember(
        7u, 99uL, "Guest", false, "guest", null, 0u, null, 0, false, null,
        false, false, emptyList(), null, null, null, null, null, null, true, false, true, false,
    )
    private fun room(id: ULong, parent: ULong, vararg people: RoomMember) = Room(
        id, parent, 0uL, "Room $id", 0u, "Opus Voice", true, "permanent",
        people.map { it.name }, people.toList(), true, false, null, null, null, null,
    )

    private val root = room(1uL, 0uL)
    private val leaf = room(2uL, 1uL)
    private val ids = setOf(1uL, 2uL)

    @Test fun emptyLeafShowsNewcomerUnlessCollapsed() {
        val initial = RoomExpansion.decode(null)
        val before = listOf(root to 0, leaf to 1)
        val after = listOf(root to 0, room(2uL, 1uL, guest) to 1)
        assertEquals(2, roomEntries(before, initial.expanded(ids)).size)
        assertEquals("member:2:7", roomEntries(after, initial.expanded(ids)).last().key)
        val closed = RoomExpansion.decode(initial.setOpen(2uL, false).encode())
        assertEquals(2, roomEntries(after, closed.expanded(ids)).size)
        assertEquals(setOf(1uL, 3uL), closed.expanded(ids + 3uL))
        assertEquals(initial, RoomExpansion.decode(closed.setOpen(2uL, true).encode()))
    }

    @Test fun legacyAndBulkPreferencesSurviveReload() {
        val collapsed = RoomExpansion.decode(emptySet())
        assertTrue(collapsed.expanded(ids).isEmpty())
        assertEquals(collapsed, RoomExpansion.decode(RoomExpansion(false).encode()))
        val legacy = RoomExpansion.decode(setOf("2"))
        assertEquals(setOf(2uL), legacy.expanded(ids))
        assertEquals(legacy, RoomExpansion.decode(collapsed.setOpen(2uL, true).encode()))
        assertEquals(ids, RoomExpansion.decode(RoomExpansion(true).encode()).expanded(ids))
    }

    @Test fun currentPathIncludesLeafWithoutChangingSavedChoices() {
        val byId = listOf(root, leaf).associateBy { it.id }
        val saved = RoomExpansion.decode(emptySet())
        val path = roomPath(byId, 2uL)
        assertEquals(ids, saved.expanded(ids) + path)
        assertEquals(setOf(1uL), roomPath(byId, 1uL))
        assertTrue(saved.setOpen(2uL, false).encode().isEmpty())
    }

    @Test fun searchReusesTextButReturnsLiveMembersAfterStatusAndNameChanges() {
        val names = RoomSearchNames()
        val peer = guest.copy(name = "Álice")
        val first = room(1uL, 0uL, peer).copy(name = "Álice")
        assertEquals(listOf(TreeMatch(first), TreeMatch(first, peer)), searchRooms(listOf(first), " alice ", names))
        val updated = peer.copy(talkPower = 42)
        val second = room(2uL, 0uL, updated)
        val match = searchRooms(listOf(second), "ALICE", names).single()
        assertSame(second, match.room)
        assertSame(updated, match.member)
        val renamed = room(2uL, 0uL, updated.copy(name = "Bob"))
        assertTrue(searchRooms(listOf(renamed), "alice", names).isEmpty())
        assertEquals("Bob", searchRooms(listOf(renamed), "bob", names).single().member?.name)
    }

    @Test fun expandedTreeKeepsSelfFirstAndOtherMembersInSnapshotOrder() {
        val self = guest.copy(clientId = 8u, isSelf = true)
        val last = guest.copy(clientId = 9u)
        val child = room(2uL, 1uL, guest, self, last)
        val ordered = orderedRooms(listOf(child, root))
        assertEquals(listOf("room:1", "room:2", "member:2:8", "member:2:7", "member:2:9"),
            roomEntries(ordered, ids).map { it.key })
        assertEquals(listOf("room:1"), roomEntries(ordered, ids - 1uL).map { it.key })
    }
}
