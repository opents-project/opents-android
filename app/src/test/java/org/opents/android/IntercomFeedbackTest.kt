package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Test

class IntercomFeedbackTest {
    @Test
    fun repeatedPacketConfirmationAndReleaseEmitEachCueOnce() {
        val cues = mutableListOf<IntercomCue>()
        val feedback = IntercomFeedback(cues::add)

        repeat(3) { feedback.sent() }
        repeat(2) { feedback.finish() }
        feedback.sent()

        assertEquals(listOf(IntercomCue.START, IntercomCue.END), cues)
    }

    @Test
    fun interruptionBeforeTheFirstPacketIsSilentButInterruptionAfterItStopsWithOneCue() {
        val cues = mutableListOf<IntercomCue>()
        val shortTap = IntercomFeedback(cues::add)
        shortTap.finish()
        shortTap.sent()
        assertEquals(emptyList<IntercomCue>(), cues)

        val canceledWhileSending = IntercomFeedback(cues::add)
        canceledWhileSending.sent()
        canceledWhileSending.finish()
        canceledWhileSending.finish()
        assertEquals(listOf(IntercomCue.START, IntercomCue.END), cues)
    }

    @Test fun knownFailureReplacesEndOnlyWhenAudibleAndRetainsHaptics() {
        for (enabled in listOf(false, true)) {
            val cues = mutableListOf<IntercomCue>()
            var haptics = 0
            var failureRequests = 0
            val feedback = IntercomFeedback(cues::add) { haptics++ }
            feedback.sent()
            repeat(2) { feedback.finish(failed = true) { failureRequests++; enabled } }
            assertEquals(1, failureRequests)
            assertEquals(2, haptics)
            assertEquals(if (enabled) listOf(IntercomCue.START) else IntercomCue.entries, cues)
        }
    }

    @Test fun lateFailureDoesNotReplayTheEndOrRepeatHaptics() {
        val cues = mutableListOf<IntercomCue>()
        var haptics = 0
        var failures = 0
        val feedback = IntercomFeedback(cues::add) { haptics++ }
        feedback.sent()
        feedback.finish()
        assertEquals(listOf(IntercomCue.START, IntercomCue.END), cues)
        repeat(2) { feedback.finish(failed = true) { failures++; true } }
        assertEquals(1, failures)
        assertEquals(2, haptics)
        assertEquals(listOf(IntercomCue.START, IntercomCue.END), cues)
    }
}
