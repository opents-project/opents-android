package org.opents.android

import org.junit.Assert.*
import org.junit.Test

class MicrophoneSampleTest {
    @Test
    fun playbackIncludesOnlyTheLatestFiveSecondsAndOwnsItsSamples() {
        val sample = MicrophoneSample()
        val buffer = ShortArray(CAPTURE_FRAME)
        assertNull(sample.reading())
        assertEquals(0, sample.pcm().size)

        repeat(252) { index ->
            buffer.fill(index.toShort())
            sample.record(buffer)
        }
        buffer.fill(-1)
        val playback = sample.pcm()
        assertEquals(5 * SAMPLE_RATE, playback.size)
        assertEquals(2.toShort(), playback.first())
        assertEquals(251.toShort(), playback.last())
    }

    @Test
    fun changingInputClearsOldAudioAndAnAuditionKeepsItsOwnCopy() {
        val sample = MicrophoneSample()
        sample.record(ShortArray(CAPTURE_FRAME) { 7 })
        val audition = sample.pcm()
        sample.record(ShortArray(CAPTURE_FRAME) { 42 })
        assertEquals(42.toShort(), sample.pcm().last())
        sample.clear()
        assertNull(sample.reading())
        assertTrue(sample.pcm().isEmpty())
        assertEquals(7.toShort(), audition.last())
    }

    @Test
    fun onlySustainedZeroSamplesTriggerTheSilenceMessage() {
        val sample = MicrophoneSample()
        val silence = ShortArray(CAPTURE_FRAME)
        repeat(99) { sample.record(silence) }
        assertFalse(requireNotNull(sample.reading()).onlyZeros)
        sample.record(silence)
        assertTrue(requireNotNull(sample.reading()).onlyZeros)
        assertEquals(-90f, requireNotNull(sample.reading()).dbfs, 0.01f)

        silence[0] = 1
        sample.record(silence)
        assertFalse(requireNotNull(sample.reading()).onlyZeros)
        assertEquals(-90f, requireNotNull(sample.reading()).dbfs, 0.01f)
    }
}
