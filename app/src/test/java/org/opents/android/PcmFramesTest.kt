package org.opents.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PcmFramesTest {
    @Test fun captureUsesSignedLittleEndianAndOverwritesTheWholeFrame() {
        val encoder = CapturePcm()
        val input = ShortArray(960) { Short.MIN_VALUE }
        input[0] = Short.MAX_VALUE
        val bytes = encoder.encode(input)
        assertEquals(1920, bytes.size)
        assertArrayEquals(byteArrayOf(-1, 127, 0, -128), bytes.copyOf(4))
        assertSame(bytes, encoder.encode(ShortArray(960)))
        assertArrayEquals(ByteArray(1920), bytes)
    }

    @Test fun stereoPreservesLeftAndRightAndNeverRepeatsTheLastFrameDuringSilence() {
        val decoder = PlaybackPcm()
        val bytes = ByteArray(7680)
        byteArrayOf(0, 0, -128, 63, 0, 0, 0, -65).copyInto(bytes)
        val frame = decoder.decode(bytes)
        assertArrayEquals(floatArrayOf(1f, -0.5f), frame.copyOf(2), 0f)
        val silent = decoder.decode(byteArrayOf())
        assertArrayEquals(FloatArray(1920), silent, 0f)
        assertSame(silent, decoder.decode(byteArrayOf()))
        assertSame(frame, decoder.decode(ByteArray(7680)))
        assertArrayEquals(FloatArray(1920), frame, 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun captureRejectsShortReads() { CapturePcm().encode(ShortArray(959)) }

    @Test(expected = IllegalArgumentException::class)
    fun playbackRejectsIncompleteFrames() { PlaybackPcm().decode(ByteArray(4)) }
}
