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
}
