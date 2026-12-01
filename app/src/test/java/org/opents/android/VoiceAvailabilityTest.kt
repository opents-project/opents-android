package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.opents_core.Room
import uniffi.opents_core.RoomMember
import uniffi.opents_core.Snapshot
import uniffi.opents_core.WhisperTargets

class VoiceAvailabilityTest {
    @Test
    fun channelTalkPowerRequiresEnoughPowerOrExplicitGrant() {
        val local = member(1u, "local", self = true)
        val moderated = room(1uL, local).copy(neededTalkPower = 30)
        assertFalse(moderated.copy(memberDetails = listOf(local.copy(talkPower = 29))).mayTransmit())
        assertTrue(moderated.copy(memberDetails = listOf(local.copy(talkPower = 30))).mayTransmit())
        assertTrue(moderated.copy(memberDetails = listOf(local.copy(talkPowerGranted = true))).mayTransmit())
    }

    @Test
    fun explicitTalkPowerDoesNotOverrideUnsupportedCodec() {
        val local = member(1u, "local", self = true).copy(talkPowerGranted = true)
        assertFalse(room(1uL, local).copy(audioSupported = false).mayTransmit())
    }

    @Test
    fun unavailableWhisperTargetsReturnNoTargetsForTheCaptureGuard() {
        val local = member(1u, "local", self = true)
        val peer = member(2u, "peer")
        val before = snapshot(room(1uL, local), room(2uL, peer))
        val after = snapshot(room(1uL, local))
        val selectedChannels = setOf(2uL)
        val selectedMembers = setOf("peer")

        assertEquals(WhisperTargets(listOf(2uL), listOf("peer")),
            before.visibleWhisperTargets(selectedChannels, selectedMembers))
        assertNull(after.visibleWhisperTargets(selectedChannels, selectedMembers))
        assertNull(after.visibleWhisperTargets(emptySet(), setOf("local")))
        assertNull(after.visibleWhisperTargets(emptySet(), emptySet()))
    }

    @Test
    fun whisperTargetsContainOnlySelectedVisibleChannelsAndOtherMembers() {
        val local = member(1u, "local", self = true)
        val alice = member(2u, "alice")
        val zig = member(3u, "zig")
        val unrelated = member(4u, "unselected")
        val noUid = member(5u, null)
        val state = snapshot(room(5uL, zig, noUid), room(3uL, unrelated), room(1uL, local, alice, zig))

        assertEquals(
            WhisperTargets(listOf(1uL, 5uL), listOf("alice", "zig")),
            state.visibleWhisperTargets(
                selectedChannels = setOf(5uL, 1uL, 8uL),
                selectedMembers = setOf("zig", "alice", "local", "departed"),
            ),
        )
    }

    @Test
    fun activeCaptureRequiresTheOriginalChannelGenerationPowerAndWhisperTargets() {
        val local = member(1u, "local", self = true)
        val peer = member(2u, "peer")
        val original = room(1uL, local, peer)
        val state = snapshot(original, room(2uL))
        val selected = setOf("peer")
        val whisper = ActiveTransmission(1uL, 1uL, state.visibleWhisperTargets(emptySet(), selected))
        val channelTalk = whisper.copy(targets = null)
        assertTrue(whisper.stillAvailable(state, emptySet(), selected))
        assertFalse(whisper.stillAvailable(state.copy(rooms = listOf(room(1uL, local))), emptySet(), selected))
        for (changed in listOf(state.copy(currentChannel = 2uL), state.copy(audioGeneration = 2uL),
            state.copy(reconnecting = true), state.copy(rooms = listOf(original.copy(neededTalkPower = 4))))) {
            assertFalse(channelTalk.stillAvailable(changed, emptySet(), emptySet()))
            assertFalse(whisper.stillAvailable(changed, emptySet(), selected))
        }
    }

    @Test
    fun savedTargetsResolveOnlyAgainstTheLatestLiveSnapshot() {
        val peer = member(9u, "stable-peer")
        val state = snapshot(room(1uL), room(2uL, peer))
        val account = checkNotNull(state.connectedChatAccount())
        val disk = mutableMapOf<String, String>()
        fun store() = WhisperTargetStore(disk::get) { key, value ->
            if (value == null) disk.remove(key) else disk[key] = value
        }
        store().update(account) { it.toggleChannel(2uL, "Room").toggleMember("stable-peer", "Peer") }
        val reopened = store().apply { open(account) }
        val restored = reopened.selection(account)

        val reconnected = state.copy(audioGeneration = 2uL, rooms = listOf(room(1uL), room(2uL, peer.copy(clientId = 15u))))
        assertEquals(account, reconnected.connectedChatAccount())
        assertEquals(WhisperTargets(listOf(2uL), listOf("stable-peer")), restored.active(reconnected))
        val noLongerVisible = reconnected.copy(rooms = listOf(room(1uL, peer.copy(uid = "unrelated"))))
        assertNull(restored.active(noLongerVisible))
        assertEquals(restored, reopened.selection(account))
        assertNull(state.copy(reconnecting = true).connectedChatAccount())
        assertNull(state.copy(currentChannel = null).connectedChatAccount())
        assertNull(state.copy(serverKey = null).connectedChatAccount())
    }

    private fun snapshot(vararg rooms: Room) = Snapshot(
        server = "Fixture",
        serverKey = "fixture",
        reconnecting = false,
        audioGeneration = 1uL,
        rooms = rooms.toList(),
        channelGroups = emptyList(),
        currentChannel = 1uL,
        peerIds = emptyList(),
        identityUid = "local",
        error = null,
    )

    private fun room(id: ULong, vararg members: RoomMember) = Room(
        id = id,
        parent = 0uL,
        predecessor = 0uL,
        name = "Channel $id",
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
        channelGroup = null,
        clientVersion = null,
        opentsVersion = null,
        clientPlatform = null,
        connectedSeconds = null,
        inheritedChannelGroupFrom = null,
        microphoneEnabled = true,
        microphoneMuted = false,
        outputEnabled = true,
        outputMuted = false,
    )
}
