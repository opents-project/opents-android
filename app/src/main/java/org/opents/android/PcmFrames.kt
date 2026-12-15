package org.opents.android

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val SAMPLE_RATE = 48000
internal const val CAPTURE_FRAME = 960
internal const val PLAYBACK_SAMPLES = CAPTURE_FRAME * 2

// Each capture owns its buffer. UniFFI copies the bytes synchronously before returning.
internal class CapturePcm {
    private val bytes = ByteArray(CAPTURE_FRAME * Short.SIZE_BYTES)
    private val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()

    fun encode(input: ShortArray): ByteArray {
        require(input.size == CAPTURE_FRAME)
        samples.rewind()
        samples.put(input)
        return bytes
    }
}

internal class PlaybackPcm {
    private val bytes = ByteArray(PLAYBACK_SAMPLES * Float.SIZE_BYTES)
    private val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    private val frame = FloatArray(PLAYBACK_SAMPLES)
    private val silence = FloatArray(PLAYBACK_SAMPLES)

    // Borrowed until the next decode. Empty payloads still advance the recording clock.
    fun decode(input: ByteArray): FloatArray {
        if (input.isEmpty()) return silence
        require(input.size == bytes.size)
        input.copyInto(bytes)
        samples.rewind()
        samples.get(frame)
        return frame
    }
}
