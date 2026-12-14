package org.opents.android

import org.junit.Assert.*
import org.junit.Test
import uniffi.opents_core.ClientPoke
import uniffi.opents_core.Room
import uniffi.opents_core.RoomMember
import uniffi.opents_core.Snapshot

class PokeInboxTest {
    private val cancelled = mutableListOf<String>()
    private val inbox = PokeInbox { cancelled += it }
    private val poke = ClientPoke("Lee", "uid", "Hello")

    @Test
    fun duplicatePokesQueueIndependentlyAndTimeoutKeepsBoth() {
        val (first, second) = inbox.receive("a", 1uL, listOf(poke, poke), true)
        val last = inbox.receive("b", 1uL, listOf(poke), true).single()
        assertNotEquals(first.id, second.id)
        assertEquals(listOf(last, second, first), inbox.newestFirst)
        assertEquals(first, inbox.banner)
        inbox.collapse(first.id)
        assertEquals(3, inbox.entries.size)
        assertEquals(second, inbox.banner)
        inbox.dismiss(second.id)
        assertEquals(last, inbox.banner)
        inbox.collapse(last.id)
        assertNull(inbox.banner)
        assertEquals(listOf(first.id, last.id), inbox.entries.map { it.id })
        assertEquals(listOf(second.id), cancelled)
    }

    @Test
    fun swipingAwayCollapsesAllQueuedPreviewsAndKeepsTheInbox() {
        val first = inbox.receive("a", 1uL, listOf(poke, poke), true)
        val second = inbox.receive("b", 1uL, listOf(poke), true)
        inbox.collapseAll()
        assertNull(inbox.banner)
        assertFalse(inbox.showingList)
        assertEquals((first + second).map { it.id }, inbox.entries.map { it.id })
        assertTrue(cancelled.isEmpty())
        val next = inbox.receive("b", 1uL, listOf(poke), true).single()
        assertEquals(next, inbox.banner)
    }

    @Test
    fun openingFromNotificationFocusesExactPokeWithoutReplayingBanners() {
        val target = inbox.receive("b", 2uL, listOf(poke), false).single()
        assertNull(inbox.banner)
        inbox.receive("a", 1uL, listOf(poke), true)
        inbox.openNotification("b", target.id)
        assertTrue(inbox.showingList)
        assertEquals(target.id, inbox.focusId)
        inbox.receive("a", 1uL, listOf(poke), true)
        inbox.close()
        assertEquals(3, inbox.entries.size)
        assertNull(inbox.banner)
        inbox.open()
        inbox.removeIf { true }
        assertFalse(inbox.showingList)
        assertTrue(inbox.entries.isEmpty())
        assertEquals(3, cancelled.size)
    }

    @Test
    fun connectionLimitAndCleanupAreIndependent() {
        val first = inbox.receive("a", 1uL, listOf(poke), true).single()
        val other = inbox.receive("b", 1uL, listOf(poke.copy(senderUid = "other")), true).single()
        inbox.receive("a", 1uL, List(20) { poke }, true)
        assertEquals(21, inbox.entries.size)
        assertEquals(listOf(first.id), cancelled)
        inbox.removeIf { it.uid == "uid" }
        assertEquals(listOf(other), inbox.entries)
        inbox.removeIf { it.connection == "b" }
        assertNull(inbox.banner)
    }

    @Test
    fun obsoleteNotificationCannotReopenDismissedOrEarlierSessionPokes() {
        val old = inbox.receive("a", 1uL, listOf(poke), false).single()
        val other = inbox.receive("b", 1uL, listOf(poke), false).single()
        inbox.openNotification("a", other.id)
        assertFalse(inbox.showingList)
        inbox.retainSession("a", 2uL)
        inbox.openNotification("a", old.id)
        assertFalse(inbox.showingList)
        assertEquals(listOf(other), inbox.entries)
        inbox.receive("a", 2uL, listOf(poke), true)
        inbox.retainSession("a", null)
        assertEquals(listOf(other), inbox.entries)
        assertNull(inbox.banner)
        inbox.dismiss(other.id)
        inbox.openNotification("b", other.id)
        assertFalse(inbox.showingList)
    }

    @Test
    fun replyRequiresOriginalConnectionGenerationAndUniqueLiveUid() {
        val item = inbox.receive("a", 1uL, listOf(poke), true).single()
        val peer = member(2u, "uid")
        fun peers(vararg members: RoomMember) = snapshot(room(1uL, *members))
        val online = peers(peer)
        assertEquals(peer, item.recipient("a", online))
        assertNull(item.recipient("b", online))
        assertNull(item.recipient("a", online.copy(audioGeneration = 2uL)))
        assertNull(item.recipient("a", online.copy(reconnecting = true)))
        assertNull(item.recipient("a", null))
        assertNull(item.recipient("a", peers(peer.copy(uid = "unrelated"))))
        assertNull(item.recipient("a", peers(peer.copy(isSelf = true))))
        assertNull(item.recipient("a", peers(peer, peer.copy(clientId = 3u))))
        assertNull(item.copy(uid = null).recipient("a", online))
    }

    private fun snapshot(vararg rooms: Room) = Snapshot(
        server = "Fixture",
        serverKey = "fixture",
        reconnecting = false,
        audioGeneration = 1uL,
        rooms = rooms.toList(),
        roomGroups = emptyList(),
        currentRoom = 1uL,
        peerIds = emptyList(),
        identityUid = "local",
        error = null,
    )

    private fun room(id: ULong, vararg members: RoomMember) = Room(
        id = id,
        parent = 0uL,
        predecessor = 0uL,
        name = "Room $id",
        iconId = 0u,
        codec = "Opus Voice",
        audioSupported = true,
        kind = "permanent",
        members = members.map { it.name },
        memberDetails = members.toList(),
        subscribed = true,
        passwordRequired = false,
        topic = null,
        description = null,
        capacity = null,
        neededTalkPower = null,
    )

    private fun member(id: UShort, uid: String?, self: Boolean = false) = RoomMember(
        clientId = id,
        databaseId = id.toULong(),
        name = uid ?: "Unknown",
        isSelf = self,
        uid = uid,
        avatarRevision = null,
        iconId = 0u,
        awayMessage = null,
        talkPower = 0,
        talkPowerGranted = false,
        talkPowerRequest = null,
        prioritySpeaker = false,
        isRecording = false,
        serverGroups = emptyList(),
        roomGroup = null,
        clientVersion = null,
        opentsVersion = null,
        clientPlatform = null,
        connectedSeconds = null,
        inheritedRoomGroupFrom = null,
        microphoneEnabled = true,
        microphoneMuted = false,
        outputEnabled = true,
        outputMuted = false,
    )
}
