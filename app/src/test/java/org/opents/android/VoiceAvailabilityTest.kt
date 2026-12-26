package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.opents_core.GroupKind
import uniffi.opents_core.ListedGroup
import uniffi.opents_core.Room
import uniffi.opents_core.RoomMember
import uniffi.opents_core.Snapshot
import uniffi.opents_core.WhisperTargets

class VoiceAvailabilityTest {
    @Test
    fun callCardReportsRestrictionsBeforeTransmissionMode() {
        val lobby = room(1uL, member(1u, "local", self = true))
        fun label(room: Room = lobby, mode: TransmissionMode = TransmissionMode.PUSH_TO_TALK,
                  mute: VoiceMuteIntent = VoiceMuteIntent(), away: Boolean = false, playback: Boolean = true,
                  input: Boolean = true, paused: Boolean = false) =
            voiceStatusLabel(room, mode, mute, away, playback, input, paused)
        assertEquals(R.string.voice_push_to_talk, label())
        assertEquals(R.string.talk_microphone_muted, label(mute = VoiceMuteIntent(microphone = true), input = false))
        assertEquals(R.string.voice_output_paused, label(mute = VoiceMuteIntent(output = true)))
        assertEquals(R.string.voice_both_muted, label(mute = VoiceMuteIntent(microphone = true, output = true)))
        assertEquals(R.string.tree_away, label(away = true))
        assertEquals(R.string.voice_talk_power_short, label(lobby.copy(neededTalkPower = 10)))
        assertEquals(R.string.unsupported_codec, label(lobby.copy(audioSupported = false)))
        assertEquals(R.string.voice_output_unavailable_short, label(playback = false))
        assertEquals(R.string.voice_listen_only, label(input = false))
        assertEquals(R.string.voice_listen_only, label(room(1uL)))
        assertEquals(R.string.talk_room_paused, label(mode = TransmissionMode.CONTINUOUS, paused = true))
        assertEquals(R.string.voice_activation, label(mode = TransmissionMode.VOICE_ACTIVATION))
    }


    @Test
    fun searchIncludesMembersInsideCollapsedRoomsWithoutMatchingPrivateIdentifiers() {
        val peer = member(9u, "raw-id").copy(name = "Álice")
        val rooms = listOf(room(1uL), room(2uL, peer).copy(name = "Lobby"))
        assertEquals(listOf(TreeMatch(rooms.last(), peer)), searchRooms(rooms, " alice "))
        assertEquals(listOf(TreeMatch(rooms.last())), searchRooms(rooms, "LOBBY"))
        assertTrue(searchRooms(rooms, "raw-id").isEmpty())
        assertTrue(searchRooms(rooms, " ").isEmpty())
    }

    @Test
    fun roomTalkPowerRequiresEnoughPowerOrExplicitGrant() {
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
    fun missingEndpointsCannotResolveToAnOrdinaryRoomRoute() {
        val local = member(1u, "local", self = true)
        val peer = member(2u, "peer")
        val before = snapshot(room(1uL, local), room(2uL, peer))
        val after = snapshot(room(1uL, local))
        val targets = listOf(target(TalkTargetKind.ROOM, "2"), target(TalkTargetKind.MEMBER, "peer"))
        assertEquals(WhisperTargets(listOf(2uL), listOf("peer")), before.resolveTalkTargets(targets).wire)
        assertNull(after.resolveTalkTargets(targets).wire)
        assertTrue(after.resolveTalkTargets(targets).failed)
        assertNull(after.resolveTalkTargets(listOf(target(TalkTargetKind.MEMBER, "local"))).wire)
        assertNull(before.copy(reconnecting = true).resolveTalkTargets(targets).wire)
    }

    @Test
    fun mixedGroupsDeduplicateAndRejectServersAboveTheCombinedProtocolLimit() {
        val serverGroup = ListedGroup(GroupKind.SERVER, 3uL, "Server group", 0u)
        val roomGroup = ListedGroup(GroupKind.ROOM, 4uL, "Room group", 0u)
        val alice = member(2u, "alice").copy(serverGroups = listOf(serverGroup), roomGroup = roomGroup)
        val extra = (3..33).map { member(it.toUShort(), "extra-$it").copy(serverGroups = listOf(serverGroup)) }
        val state = snapshot(room(1uL, alice, *extra.toTypedArray()))
        val targets = listOf(target(TalkTargetKind.ROOM, "1"), target(TalkTargetKind.MEMBER, "alice"),
            target(TalkTargetKind.SERVER_GROUP, "3"), target(TalkTargetKind.ROOM_GROUP, "4"))
        val overflow = state.resolveTalkTargets(targets)
        assertNull(overflow.wire)
        assertTrue(overflow.opened.isEmpty())
        assertTrue(overflow.failed)
        val withinLimit = snapshot(room(1uL, alice, *extra.dropLast(1).toTypedArray())).resolveTalkTargets(targets)
        assertEquals(listOf(1uL), withinLimit.wire?.rooms)
        assertEquals(31, withinLimit.wire?.clientUids?.distinct()?.size)
        assertTrue("alice" in withinLimit.wire!!.clientUids)
        assertEquals(targets, withinLimit.opened)
        assertFalse(withinLimit.failed)
        assertNull(state.resolveTalkTargets(listOf(targets.first().copy(server = "another"))).wire)
    }

    @Test
    fun activeRoomCaptureRequiresOriginalRoomGenerationAndPower() {
        val local = member(1u, "local", self = true)
        val original = room(1uL, local)
        val state = snapshot(original, room(2uL))
        val roomTalk = ActiveTransmission(1uL, 1uL)
        assertTrue(roomTalk.stillAvailable(state))
        for (changed in listOf(state.copy(currentRoom = 2uL), state.copy(audioGeneration = 2uL),
            state.copy(reconnecting = true), state.copy(rooms = listOf(original.copy(neededTalkPower = 4))))) {
            assertFalse(roomTalk.stillAvailable(changed))
        }
    }

    @Test
    fun restoringPlaybackDoesNotResumeAnOldHoldOrContinuousTransmission() {
        val ready = snapshot(room(1uL, member(1u, "self", self = true)))
        for (mode in TransmissionMode.entries) {
            val resume = RoomCaptureResume().apply { controlsVisible = true }
            val local = LocalVoiceMute(VoiceMuteIntent()) {}
            local.add { if (it.blocksSending) resume.cancel() }
            resume.pause(mode, ActiveTransmission(1uL, ready.audioGeneration))
            local.toggleOutput()
            local.toggleOutput()
            assertEquals(mode == TransmissionMode.VOICE_ACTIVATION, resume.consumeAutomaticStart(mode, ready, false))
        }
    }

    @Test
    fun interruptedTalkCannotRestartAfterReconnectOrTerminalError() {
        val ready = snapshot(room(1uL, member(1u, "local", self = true)))
        val talk = ActiveTransmission(1uL, ready.audioGeneration)
        for (mode in TransmissionMode.entries) {
            for (lost in listOf(ready.copy(reconnecting = true), ready.copy(error = "disconnected"))) {
                val resume = RoomCaptureResume().apply { controlsVisible = true }
                resume.pause(mode, talk)
                assertFalse(talk.stillAvailable(lost))
                assertFalse(resume.consumeAutomaticStart(mode, lost, false))
                val recovered = ready.copy(audioGeneration = ready.audioGeneration + 1u)
                assertFalse(talk.stillAvailable(recovered))
                assertEquals(mode == TransmissionMode.VOICE_ACTIVATION,
                    resume.consumeAutomaticStart(mode, recovered, false))
            }
        }
    }

    @Test
    fun fullScreenIntercomOnlyRestartsVoiceActivationAfterExit() {
        val state = snapshot(room(1uL, member(1u, "local", self = true)))
        val talk = ActiveTransmission(1uL, 1uL)
        for (mode in TransmissionMode.entries) {
            val resume = RoomCaptureResume()
            resume.controlsVisible = true
            resume.pause(mode, talk)
            resume.controlsVisible = false
            // Exiting immediately must clear the intent even before the next audio poll.
            resume.controlsVisible = true
            assertEquals(mode == TransmissionMode.VOICE_ACTIVATION, resume.consumeAutomaticStart(mode, state, false))

            resume.controlsVisible = false
            assertFalse(resume.consumeAutomaticStart(mode, state, false))
            resume.pause(mode, null)
            assertFalse(resume.consumeAutomaticStart(mode, state, false))
            resume.controlsVisible = true
            assertEquals(mode == TransmissionMode.VOICE_ACTIVATION, resume.consumeAutomaticStart(mode, state, false))
            assertFalse(resume.consumeAutomaticStart(mode, state, true))
        }
    }

    @Test
    fun inlineIntercomRestoresContinuousSpeechOnceAndOnlyInOriginalRoom() {
        val state = snapshot(room(1uL, member(1u, "local", self = true)))
        val mode = TransmissionMode.CONTINUOUS
        val resume = RoomCaptureResume()
        resume.controlsVisible = true
        val talk = ActiveTransmission(1uL, 1uL)
        resume.pause(mode, talk)
        assertTrue(resume.consumeAutomaticStart(mode, state, false))
        assertFalse(resume.consumeAutomaticStart(mode, state, false))
        resume.pause(mode, talk)
        assertFalse(resume.consumeAutomaticStart(mode, state.copy(audioGeneration = 2uL), false))
        resume.pause(mode, talk)
        resume.cancel()
        assertFalse(resume.consumeAutomaticStart(mode, state, false))
    }

    @Test
    fun migratesLegacyTargetsUsingStableServerRoomAndMemberIdentifiers() {
        val peer = member(9u, "stable-peer")
        val state = snapshot(room(1uL), room(ULong.MAX_VALUE, peer))
        val account = checkNotNull(state.connectedChatAccount())
        val old = """{"channels":{"18446744073709551615":"Saved room"},"members":{"stable-peer":"Saved peer"}}"""
        val targets = decodeLegacyTalkTargets(account, "Fixture", old)
        assertEquals(listOf("Saved room", "Saved peer"), targets.map { it.name })
        assertEquals(listOf(account, account), targets.map { it.account })
        assertNull(state.copy(identityUid = "another local identity").resolveTalkTargets(targets).wire)
        val reconnected = state.copy(audioGeneration = 2uL, rooms =
            listOf(room(1uL), room(ULong.MAX_VALUE, peer.copy(clientId = 15u))))
        assertEquals(WhisperTargets(listOf(ULong.MAX_VALUE), listOf("stable-peer")),
            reconnected.resolveTalkTargets(targets).wire)
        assertNull(reconnected.copy(rooms = emptyList()).resolveTalkTargets(targets).wire)
    }

    @Test
    fun sameServerConnectionsKeepTheirOwnIdentityAndTargetsAfterRestart() {
        val alice = member(2u, "alice")
        val first = snapshot(room(1uL, alice))
        val second = first.copy(identityUid = "second identity")
        val targetFromFirst = first.talkTargets().first { it.kind == TalkTargetKind.MEMBER }
        val targetFromSecond = second.talkTargets().first { it.kind == TalkTargetKind.MEMBER }
        assertFalse(targetFromFirst.key == targetFromSecond.key)
        val group = TalkGroup("two-identities", "Fixture", listOf(targetFromFirst, targetFromSecond))
        val restored = decodeTalkGroups(encodeTalkGroups(listOf(group))).single()
        assertEquals(group, restored)
        val firstResolution = first.resolveTalkTargets(restored.targets)
        val secondResolution = second.resolveTalkTargets(restored.targets)
        assertEquals(listOf(targetFromFirst), firstResolution.opened)
        assertEquals(listOf(targetFromSecond), secondResolution.opened)
        assertNull(first.resolveTalkTargets(listOf(targetFromSecond)).wire)
        assertNull(second.resolveTalkTargets(listOf(targetFromFirst)).wire)

        val oldGroup = """[{"id":"before-identity","name":"Fixture","targets":[
            {"server":"fixture","serverName":"Fixture","kind":"MEMBER","id":"alice","name":"Alice"}]}]"""
        val unassigned = decodeTalkGroups(oldGroup).single()
        assertNull(first.resolveTalkTargets(unassigned.targets).wire)
        assertNull(second.resolveTalkTargets(unassigned.targets).wire)
    }

    @Test
    fun ownHistoryFilterDoesNotAffectIncomingSenders() {
        val sent = TalkClip("sent", 0, "Dispatch", emptyList(), outgoing = true)
        val incoming = sent.copy(outgoing = false, senderUid = "alice")
        assertFalse(sent.matchesSenderFilter(emptySet(), showOwn = false))
        assertTrue(sent.matchesSenderFilter(setOf("alice"), showOwn = true))
        assertTrue(incoming.matchesSenderFilter(emptySet(), showOwn = false))
        assertFalse(incoming.matchesSenderFilter(setOf("alice"), showOwn = true))
        assertTrue(incoming.matchesSenderFilter(emptySet(), showOwn = true))
    }

    @Test
    fun targetPickerSearchesNamesServersIdentityAliasesAndKindsWithoutMatchingRawIds() {
        val member = target(TalkTargetKind.MEMBER, "raw-member").copy(name = "Alice")
        val room = target(TalkTargetKind.ROOM, "7").copy(name = "Ops")
        val available = listOf(member, room)
        val identities = mapOf(member.account to "Work")
        val labels = mapOf(TalkTargetKind.ROOM to "Room", TalkTargetKind.MEMBER to "Member")
        assertEquals(listOf(member), searchTalkTargets(available, "  ALICE work ", identities, labels))
        assertEquals(listOf(room), searchTalkTargets(available, "Fixture Room", identities, labels))
        assertTrue(searchTalkTargets(available, "raw-member", identities, labels).isEmpty())
    }

    @Test
    fun sameServerWithTwoIdentitiesHidesOnlyItsOwnIncomingSource() {
        val sole = singleConnectedTalkServer(listOf("current" to "Fixture", "current" to "Fixture"))
        val incoming = TalkClip("1", 0, "Alice", listOf("Fixture"), serverKeys = listOf("current"))
        assertNull(incoming.visibleSource(sole))
        assertNull(incoming.copy(serverKeys = emptyList()).visibleSource(sole))
        assertEquals("Fixture", incoming.copy(serverKeys = listOf("earlier")).visibleSource(sole))
        assertEquals("Earlier", incoming.copy(detail = listOf("Earlier"), serverKeys = emptyList()).visibleSource(sole))
        val multiple = singleConnectedTalkServer(listOf("current" to "Fixture", "other" to "Other"))
        assertNull(multiple)
        assertEquals("Fixture", incoming.visibleSource(multiple))
    }

    @Test
    fun outgoingHistoryHidesStoredSuccessDetailsForLegacyAndCurrentClips() {
        val storedDetails = listOf("Fixture · abcdefg= · Alice", "Other · xyzabcd= · Ops")
        val legacy = TalkClip("legacy", 0, "Dispatch", storedDetails, outgoing = true)
        val current = legacy.copy(targetNames = listOf("Alice", "Ops"), serverKeys = listOf("first", "second"))
        for (clip in listOf(legacy, current)) {
            assertNull(clip.visibleSource(null))
            assertNull(clip.visibleSource("first" to "Fixture"))
            assertEquals(storedDetails, clip.detail)
        }
    }

    @Test
    fun globalManualAwayOverridesSelectionAndClearingOnlyRestoresSelectedConnection() {
        assertEquals(DesiredAway(AwaySource.AVAILABLE, null), desiredAway(selected = true, manualReason = null))
        assertEquals(DesiredAway(AwaySource.AUTOMATIC, ""), desiredAway(selected = false, manualReason = null))
        for (selected in listOf(false, true)) {
            assertEquals(DesiredAway(AwaySource.MANUAL, "Lunch"), desiredAway(selected, "Lunch"))
            assertEquals(DesiredAway(AwaySource.MANUAL, ""), desiredAway(selected, ""))
        }
    }

    @Test
    fun temporaryReturnOverridesAwayOnlyForTheMatchingHoldAndGeneration() {
        val hold = Any()
        val target = AwayTarget("first connection", "server", 1uL)
        val returning = TemporaryTalkReturn(hold, target)
        assertTrue(returning.matches(hold, target))
        assertFalse(returning.matches(Any(), target))
        assertFalse(returning.matches(hold, target.copy(generation = 2uL)))
        assertFalse(returning.matches(hold, target.copy(connection = "replacement")))
        assertFalse(returning.matches(hold, null))
        val available = DesiredAway(AwaySource.AVAILABLE, null)
        assertEquals(available, desiredAway(false, null, temporaryTalkReturn = true))
        assertEquals(available, desiredAway(false, "Lunch", temporaryTalkReturn = true))
        assertEquals(DesiredAway(AwaySource.MANUAL, "Updated"),
            desiredAway(false, "Updated", temporaryTalkReturn = false))
        assertEquals(DesiredAway(AwaySource.AUTOMATIC, ""),
            desiredAway(false, null, temporaryTalkReturn = false))
    }

    @Test
    fun accessibleReleaseCannotUpgradeAHoldOnlyChannelToContinuous() {
        val holdOnly = TalkPress(allowsContinuous = false)
        assertFalse(holdOnly.keepSending(TalkReleaseMode.CONTINUOUS))
        assertFalse(holdOnly.handsFree)
        assertTrue(holdOnly.keepSending(TalkReleaseMode.TIMED))
        assertFalse(holdOnly.keepSending(TalkReleaseMode.CONTINUOUS))
        assertFalse(holdOnly.keepSending(TalkReleaseMode.TIMED))
        val continuous = TalkPress(allowsContinuous = true)
        assertFalse(continuous.keepSending(TalkReleaseMode.TIMED))
        assertTrue(continuous.keepSending(TalkReleaseMode.CONTINUOUS))
        assertTrue(continuous.handsFree)
    }

    @Test
    fun talkPresetPersistenceDefaultsToHoldAndOnlyShortTapsCanLatch() {
        val legacy = """[{"id":"legacy","name":"Dispatch","targets":[]}]"""
        val disabled = decodeTalkGroups(legacy).single()
        assertFalse(disabled.allowsContinuous)
        assertFalse(disabled.keepsSendingAfterRelease(100L, 500L))

        val enabled = disabled.copy(allowsContinuous = true)
        val roundTrip = decodeTalkGroups(encodeTalkGroups(listOf(enabled))).single()
        assertEquals(enabled, roundTrip)
        assertTrue(roundTrip.keepsSendingAfterRelease(100L, 500L))
        assertTrue(roundTrip.keepsSendingAfterRelease(499L, 500L))
        assertFalse(roundTrip.keepsSendingAfterRelease(500L, 500L))
        assertFalse(roundTrip.keepsSendingAfterRelease(2_000L, 500L))
        assertFalse(roundTrip.keepsSendingAfterRelease(-1L, 500L))
    }

    private fun target(kind: TalkTargetKind, id: String) = TalkTarget("fixture", "local", "Fixture", kind, id, id)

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
