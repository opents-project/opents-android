package org.opents.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceActivityTest {
    @Test
    fun adaptiveDuckingIgnoresNearSilentCaptureAndPlayback() {
        assertFalse(shortArrayOf(0, 16, -16).hasAudibleVoice())
        assertTrue(shortArrayOf(0, Short.MIN_VALUE).hasAudibleVoice())
        assertFalse(floatArrayOf(0f, 0.001f, -0.001f).hasAudibleVoice())
        assertTrue(floatArrayOf(0f, -0.1f).hasAudibleVoice())
    }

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
    fun restartingCaptureRequiresFreshVoiceBeforeSendingQuietFrames() {
        val gate = VoiceActivity(-30f)
        val quiet = ShortArray(960) { 16 }
        val loud = ShortArray(960) { 3_000 }
        assertTrue(gate.shouldSend(loud))
        assertTrue(gate.shouldSend(quiet))

        gate.reset()

        assertFalse(gate.shouldSend(quiet))
        assertTrue(gate.shouldSend(loud))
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
