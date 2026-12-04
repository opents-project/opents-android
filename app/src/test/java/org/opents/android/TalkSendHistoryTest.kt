package org.opents.android

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TalkSendHistoryTest {
    @Test
    fun quietSpeechHasVisibleVariationEvenWithOneClippedPeak() {
        val heights = talkWaveformHeights(listOf(0, 16, 128, 512, 2048, 32768))
        assertEquals(listOf(0f, 0f), heights.take(2))
        assertTrue(heights[2] in 0.1f..0.2f)
        assertTrue(heights[3] - heights[2] > 0.15f)
        assertTrue(heights[4] - heights[3] > 0.3f)
        assertEquals(1f, heights.last(), 0f)
        assertTrue(talkWaveformHeights(emptyList()).isEmpty())
    }

    private fun target(server: String, identity: String, kind: TalkTargetKind, name: String) =
        TalkTarget(server, identity, server, kind, name, name)

    @Test
    fun noAudioFailureKeepsExactTargetsAndCountsSameServerOnlyOnce() {
        val alice = target("Fixture", "personal", TalkTargetKind.MEMBER, "Alice")
        val dispatch = target("Fixture", "work", TalkTargetKind.ROOM, "Dispatch")
        val history = TalkSendHistory(TalkGroup("id", "Ops", listOf(alice, dispatch)), started = 123)
        history.markUnavailable(listOf(alice, dispatch))
        val entry = checkNotNull(history.finish())
        assertFalse(entry.clip.hasAudio)
        assertEquals(123L, entry.clip.time)
        assertEquals(listOf(
            TalkFailedTarget("Alice", TalkTargetKind.MEMBER, null),
            TalkFailedTarget("Dispatch", TalkTargetKind.ROOM, null),
        ), entry.clip.failedTargets)
        assertTrue(entry.samples.isEmpty())
    }

    @Test
    fun segmentedAttemptCapturesKnownFailuresOnceAndPreservesServerNames() {
        val alice = target("Active", "self", TalkTargetKind.MEMBER, "Alice")
        val officers = target("Closed", "self", TalkTargetKind.SERVER_GROUP, "Officers")
        val history = TalkSendHistory(TalkGroup("id", "Ops", listOf(alice, officers)))
        history.markUnavailable(listOf(officers))
        assertNull(history.segment(123, listOf(alice), shortArrayOf(42)))
        val first = checkNotNull(history.segment(234, listOf(alice), shortArrayOf(43)))
        assertEquals(listOf(TalkFailedTarget("Officers", TalkTargetKind.SERVER_GROUP, "Closed")), first.clip.failedTargets)
        assertTrue(first.clip.hasAudio)
        history.markUnavailable(listOf(alice, officers))
        val last = checkNotNull(history.finish())
        assertEquals(listOf(
            TalkFailedTarget("Officers", TalkTargetKind.SERVER_GROUP, "Closed"),
            TalkFailedTarget("Alice", TalkTargetKind.MEMBER, "Active"),
        ), last.clip.failedTargets)
        val saved = encodeTalkFailedTargets(first.clip.failedTargets).toString()
        assertEquals(first.clip.failedTargets, decodeTalkFailedTargets(JSONArray(saved)))
        assertTrue(decodeTalkFailedTargets(null).isEmpty())
    }

    @Test
    fun noAudioAndNoKnownFailureLeavesNoFalseHistoryEntry() {
        val alice = target("Fixture", "self", TalkTargetKind.MEMBER, "Alice")
        val history = TalkSendHistory(TalkGroup("id", "Ops", listOf(alice)))
        assertNull(history.finish())
        history.microphoneFailed = true
        val interrupted = checkNotNull(history.finish())
        assertFalse(interrupted.clip.hasAudio)
        assertTrue(interrupted.clip.microphoneFailed)
        assertTrue(interrupted.clip.failedTargets.isEmpty())
    }

    @Test
    fun sameServerSuccessDoesNotMakeAnotherMemberLookSent() {
        val alice = target("Fixture", "self", TalkTargetKind.MEMBER, "Alice")
        val bob = target("Fixture", "self", TalkTargetKind.MEMBER, "Bob")
        val group = target("Fixture", "self", TalkTargetKind.SERVER_GROUP, "Officers")
        val all = listOf(alice, bob, group)
        val members = mapOf(alice to mapOf("alice" to "Alice"), bob to mapOf("bob" to "Bob"),
            group to mapOf("alice" to "Alice", "bob" to "Bob"))
        val receipt = uniffi.opents_core.GroupWhisperReceipt(emptyList(), listOf("alice"), true)
        val (sent, missing) = openedTalkTargets(all, members, receipt)
        assertEquals(listOf(alice, group), sent)
        assertEquals(mapOf(bob to emptyList(), group to listOf("Bob")), missing)
        val noPackets = openedTalkTargets(all, members, receipt.copy(clientUids = emptyList()))
        assertTrue(noPackets.sent.isEmpty())
        assertEquals(all.toSet(), noPackets.missingMembers.keys)
        val history = TalkSendHistory(TalkGroup("id", "Ops", all))
        assertNull(history.segment(123, sent, shortArrayOf(42), missing))
        val clip = checkNotNull(history.finish()).clip
        assertTrue(clip.hasAudio)
        assertTrue(clip.failedTargets.contains(TalkFailedTarget("Officers", TalkTargetKind.SERVER_GROUP, null, listOf("Bob"))))
    }

}
