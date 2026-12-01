package org.opents.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceActivityTest {
    @Test
    fun gatesQuietFramesAndRetainsExactlyTwelveTailFrames() {
        val gate = VoiceActivity(-30f)
        val quiet = ShortArray(960) { 16 }
        val loud = ShortArray(960) { 3_000 }
        assertFalse(gate.shouldSend(quiet))
        assertTrue(gate.shouldSend(loud))
        repeat(12) { assertTrue(gate.shouldSend(quiet)) }
        assertFalse(gate.shouldSend(quiet))
    }

    @Test
    fun adjustingTheThresholdKeepsTheCurrentTail() {
        val gate = VoiceActivity(-30f)
        val frame = ShortArray(960) { 200 }
        assertFalse(gate.shouldSend(frame))
        gate.changeThreshold(-50f)
        assertTrue(gate.shouldSend(frame))
        gate.changeThreshold(-30f)
        repeat(12) { assertTrue(gate.shouldSend(frame)) }
        assertFalse(gate.shouldSend(frame))
    }
}
