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
    fun missingEndpointsCannotResolveToAnOrdinaryChannelRoute() {
        val local = member(1u, "local", self = true)
        val peer = member(2u, "peer")
        val before = snapshot(room(1uL, local), room(2uL, peer))
        val after = snapshot(room(1uL, local))
        val targets = listOf(target(TalkTargetKind.CHANNEL, "2"), target(TalkTargetKind.MEMBER, "peer"))
        assertEquals(WhisperTargets(listOf(2uL), listOf("peer")), before.resolveTalkTargets(targets).wire)
        assertNull(after.resolveTalkTargets(targets).wire)
        assertTrue(after.resolveTalkTargets(targets).failed)
        assertNull(after.resolveTalkTargets(listOf(target(TalkTargetKind.MEMBER, "local"))).wire)
        assertNull(before.copy(reconnecting = true).resolveTalkTargets(targets).wire)
    }

    @Test
    fun mixedGroupsDeduplicateAndRejectServersAboveTheCombinedProtocolLimit() {
        val serverGroup = ListedGroup(GroupKind.SERVER, 3uL, "Server group", 0u)
        val channelGroup = ListedGroup(GroupKind.CHANNEL, 4uL, "Channel group", 0u)
        val alice = member(2u, "alice").copy(serverGroups = listOf(serverGroup), channelGroup = channelGroup)
        val extra = (3..33).map { member(it.toUShort(), "extra-$it").copy(serverGroups = listOf(serverGroup)) }
        val state = snapshot(room(1uL, alice, *extra.toTypedArray()))
        val targets = listOf(target(TalkTargetKind.CHANNEL, "1"), target(TalkTargetKind.MEMBER, "alice"),
            target(TalkTargetKind.SERVER_GROUP, "3"), target(TalkTargetKind.CHANNEL_GROUP, "4"))
        val overflow = state.resolveTalkTargets(targets)
        assertNull(overflow.wire)
        assertTrue(overflow.opened.isEmpty())
        assertTrue(overflow.failed)
        val withinLimit = snapshot(room(1uL, alice, *extra.dropLast(1).toTypedArray())).resolveTalkTargets(targets)
        assertEquals(listOf(1uL), withinLimit.wire?.channels)
        assertEquals(31, withinLimit.wire?.clientUids?.distinct()?.size)
        assertTrue("alice" in withinLimit.wire!!.clientUids)
        assertEquals(targets, withinLimit.opened)
        assertFalse(withinLimit.failed)
        assertNull(state.resolveTalkTargets(listOf(targets.first().copy(server = "another"))).wire)
    }

    @Test
    fun activeChannelCaptureRequiresOriginalChannelGenerationAndPower() {
        val local = member(1u, "local", self = true)
        val original = room(1uL, local)
        val state = snapshot(original, room(2uL))
        val channelTalk = ActiveTransmission(1uL, 1uL)
        assertTrue(channelTalk.stillAvailable(state))
        for (changed in listOf(state.copy(currentChannel = 2uL), state.copy(audioGeneration = 2uL),
            state.copy(reconnecting = true), state.copy(rooms = listOf(original.copy(neededTalkPower = 4))))) {
            assertFalse(channelTalk.stillAvailable(changed))
        }
    }

    @Test
    fun migratesLegacyTargetsUsingStableServerChannelAndMemberIdentifiers() {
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
    fun historyShowsReadableTargetsWithoutLosingLegacyRouteDetails() {
        val storedDetails = listOf("First server · Qv00+/A= · Alice", "First server · Qv00+/A= · Ops · East")
        val oldClip = TalkClip("legacy", 0, "Dispatch", storedDetails, outgoing = true)
        assertEquals(listOf("Alice", "Ops · East"), oldClip.targetSummary)
        assertEquals(storedDetails, oldClip.detail)

        val current = oldClip.copy(detail = listOf("Other server · Alice"), targetNames = listOf("Alice", "Alice"))
        assertEquals(listOf("Alice"), current.targetSummary)
        assertEquals(listOf("Other server · Alice"), current.detail)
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
        val channel = target(TalkTargetKind.CHANNEL, "7").copy(name = "Ops")
        val available = listOf(member, channel)
        val identities = mapOf(member.account to "Work")
        val labels = mapOf(TalkTargetKind.CHANNEL to "TS Channel", TalkTargetKind.MEMBER to "Member")
        assertEquals(listOf(member), searchTalkTargets(available, "  ALICE work ", identities, labels))
        assertEquals(listOf(channel), searchTalkTargets(available, "Fixture TS", identities, labels))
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
    fun outgoingTargetsStayVisibleAndOnlyMeaningfulRoutesExpand() {
        val sole = "current" to "Fixture"
        val clip = TalkClip("1", 0, "Dispatch", listOf("Fixture · Alice, Bob"),
            outgoing = true, targetNames = listOf("Alice", "Bob"), serverKeys = listOf("current"))
        assertEquals(listOf("Alice", "Bob"), clip.targetSummary)
        assertTrue(clip.additionalTargets(sole).isEmpty())
        assertEquals(clip.detail, clip.additionalTargets(null))
        assertEquals(clip.detail, clip.copy(serverKeys = listOf("other")).additionalTargets(sole))
        val legacy = clip.copy(detail = listOf("Fixture · abcdefg= · Alice"), targetNames = emptyList(), serverKeys = emptyList())
        assertEquals(listOf("Alice"), legacy.targetSummary)
        assertTrue(legacy.additionalTargets(sole).isEmpty())
        val legacyWithoutIdentity = legacy.copy(detail = listOf("Fixture · Alice"))
        assertEquals(listOf("Alice"), legacyWithoutIdentity.displayedTargets(sole))
        assertTrue(legacyWithoutIdentity.additionalTargets(sole).isEmpty())
        val twoRoutes = clip.copy(detail = listOf("Fixture · A · Alice", "Fixture · B · Bob"),
            serverKeys = listOf("current", "current"))
        assertEquals(twoRoutes.detail, twoRoutes.additionalTargets(sole))
    }

    private fun target(kind: TalkTargetKind, id: String) = TalkTarget("fixture", "local", "Fixture", kind, id, id)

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
