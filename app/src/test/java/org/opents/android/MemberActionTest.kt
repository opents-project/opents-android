package org.opents.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import uniffi.opents_core.*

class MemberActionTest {
    private val guest = RoomMember(
        7u, 99uL, "Guest", false, "guest", null, 0u, null, 0, false, null,
        false, false, emptyList(), null, null, null, null, null, null, true, false, true, false,
    )
    private fun room(id: ULong, vararg people: RoomMember) = Room(
        id, 0uL, 0uL, "Room $id", 0u, "Opus Voice", true, "permanent",
        people.map { it.name }, people.toList(), true, false, null, null, null, null,
    )
    private val connected = Snapshot("Fixture", "key", false, 8uL,
        listOf(room(1uL), room(2uL, guest)), emptyList(), 1uL, emptyList(), "local", null)
    private val calls = mutableListOf<Any>()
    private var live = connected
    private var failure: String? = null
    private val session = object : Session(NoHandle) {
        override fun snapshot() = live
        override suspend fun changeRoom(change: RoomChange, generation: ULong): String? {
            assertEquals(8uL, generation)
            calls.add(change)
            return failure
        }
        override suspend fun moderateMember(
            operation: MemberModeration, clientId: UShort, databaseId: ULong, room: ULong, generation: ULong,
        ): String? {
            assertEquals(7u.toUShort(), clientId)
            assertEquals(99uL, databaseId)
            assertEquals(2uL, room)
            assertEquals(8uL, generation)
            calls.add(operation)
            return failure
        }
    }
    private val target = MemberGroupTarget(session, 8uL, "local", 2uL, 7u, 99uL, "guest")

    @Test fun moveUsesGuestSourceAndBothKicksHaveDistinctScopes() = runBlocking {
        assertNull(MemberAction.Move(1uL).send(target))
        assertNull(MemberAction.KickRoom.send(target))
        assertNull(MemberAction.KickServer.send(target))
        assertEquals(listOf(RoomChange.MoveMember(7u, 99uL, 2uL, 1uL),
            MemberModeration.KICK_ROOM, MemberModeration.KICK_SERVER), calls)
    }

    @Test fun pickerExcludesSourceButPreservesItsChildrenAndDisambiguatesRoomNames() {
        val rooms = listOf(room(3uL).copy(parent = 2uL, name = "Chat"), room(2uL),
            room(1uL).copy(name = "Chat"))
        assertEquals(listOf(MemberDestination(3uL, "Room 2 / Chat"), MemberDestination(1uL, "Chat")),
            memberDestinations(rooms, 2uL))
    }

    @Test fun oneHourBanUsesDedicatedServerCommand() = runBlocking {
        assertNull(MemberAction.BanOneHour.send(target))
        assertEquals(listOf(MemberModeration.BAN_ONE_HOUR), calls)
    }

    @Test fun managementStopsWhenTabChangesOrSessionReconnects() {
        var selected = true
        val admin = ServerAdminTarget(session, 8uL, "Fixture") { selected }
        assertTrue(admin.isCurrent())
        selected = false
        assertFalse(admin.isCurrent())
        selected = true
        live = connected.copy(audioGeneration = 9uL)
        assertFalse(admin.isCurrent())
        live = connected.copy(reconnecting = true)
        assertFalse(admin.isCurrent())
    }

    @Test fun invalidDestinationNeverSends() = runBlocking {
        assertEquals(R.string.operation_member_already_in_room, MemberAction.Move(2uL).send(target)?.label)
        assertEquals(R.string.operation_room_unavailable, MemberAction.Move(3uL).send(target)?.label)
        assertTrue(calls.isEmpty())
    }

    @Test fun staleOrSelfTargetsNeverSend() = runBlocking {
        for (state in listOf(
            connected.copy(reconnecting = true), connected.copy(audioGeneration = 9uL),
            connected.copy(identityUid = "other"), connected.copy(currentRoom = null),
            connected.copy(rooms = listOf(room(1uL, guest), room(2uL))),
            connected.copy(rooms = listOf(room(2uL, guest.copy(uid = "other")))),
            connected.copy(rooms = listOf(room(2uL, guest.copy(databaseId = 100uL)))),
            connected.copy(rooms = listOf(room(2uL, guest.copy(isSelf = true)))),
        )) {
            live = state
            for (action in listOf(MemberAction.Move(1uL), MemberAction.KickRoom, MemberAction.KickServer, MemberAction.BanOneHour)) {
                assertEquals(R.string.member_unavailable, action.send(target)?.label)
            }
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun serverDenialsAndRoomRacesAreReported() = runBlocking {
        failure = "Server denied permission (#129)"
        assertEquals(OperationIssue(R.string.operation_permission_denied, permission = 129u),
            MemberAction.KickServer.send(target))
        failure = "Member changed rooms"
        assertEquals(R.string.operation_member_changed_rooms, MemberAction.Move(1uL).send(target)?.label)
    }
}
