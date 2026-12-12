package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uniffi.opents_core.Room
import uniffi.opents_core.Snapshot

class ServerInviteTest {
    @Test
    fun roomInviteOnlyUsesAVisibleRoomFromTheCurrentConnection() {
        val firstRoom = Room(
            id = 1uL, parent = 0uL, predecessor = 0uL, name = "Joined", iconId = 0u,
            codec = "Opus Voice", audioSupported = true, kind = "permanent",
            members = emptyList(), memberDetails = emptyList(), subscribed = true,
            passwordRequired = false, topic = null, description = null, capacity = null, neededTalkPower = null,
        )
        val inspectedRoom = firstRoom.copy(id = 2uL, name = "Inspected")
        val connected = Snapshot("Fixture", "server", false, 1uL, listOf(firstRoom, inspectedRoom),
            emptyList(), firstRoom.id, emptyList(), "identity", null)

        assertEquals(inspectedRoom.id, connected.roomInviteTarget(inspectedRoom.id))
        assertEquals(firstRoom.id, connected.roomInviteTarget(null))
        assertNull(connected.copy(rooms = listOf(firstRoom)).roomInviteTarget(inspectedRoom.id))
        assertNull(connected.copy(reconnecting = true).roomInviteTarget(inspectedRoom.id))
        assertNull(connected.copy(currentRoom = null).roomInviteTarget(inspectedRoom.id))
    }

    @Test
    fun normalizedBookmarksPreserveIdentityAndSeparatePasswordsFromOneTimeKeys() {
        val entered = Login("ts3server://example.invalid?cid=17&password=secret&channelpassword=room&token=once",
            nickname = "Alias", identityUid = "Work")
        val resolved = checkNotNull(entered.resolvedConnection())
        assertEquals("once", resolved.privilegeKey)
        assertEquals(Login("example.invalid", "Alias", "secret", "/17", "room", "Work"), resolved.login)
        assertNull(resolved.login.resolvedConnection()?.privilegeKey)
        assertNull(entered.copy(address = "ts3server://example.invalid?cid=0").resolvedConnection())
        assertNull(entered.copy(address = "example.invalid?token=once").resolvedConnection())
        assertEquals("Alias · /17", Bookmark("example.invalid", resolved.login).subtitle())
        assertEquals("", Bookmark("example.invalid", Login("example.invalid")).subtitle())
    }

    @Test
    fun editingTheInviteEndpointDropsHiddenCredentials() {
        val parsed = checkNotNull(parseServerInvite("ts3server://host?cid=2&password=s&channelpassword=r")).login
        assertEquals("s", parsed.withEditedAddress(" host ").password)
        val changed = parsed.withEditedAddress("another")
        assertEquals("", changed.password)
        assertEquals("", changed.roomPassword)
        assertEquals("", changed.withEditedAddress("host").password)
    }

    @Test
    fun loadsOptionsWithTeamSpeakPrecedence() {
        val invite = parseServerInvite("ts3server://[::1]:9987/fallback?port=9991&channel=ignored&cid=7&nickname=Android%20QA&token=a+b")!!
        assertEquals("[::1]:9991", invite.login.address)
        assertEquals("/7", invite.login.room)
        assertEquals("Android QA", invite.login.nickname)
        assertEquals("a+b", invite.privilegeKey)
    }

    @Test
    fun validatesFieldsAndProducesAnInviteWithoutSecrets() {
        assertNull(parseServerInvite("ts3server://server.example?port=65536"))
        assertNull(parseServerInvite("ts3server://server.example?cid=1&cid=2"))
        assertNull(parseServerInvite("ts3server://alice:secret@server.example"))
        assertNull(serverInviteUrl("server.example?password=secret"))
        assertEquals("ts3server://server.example:9987?cid=8", serverInviteUrl("server.example:9987", 8uL))
    }
}
