package org.opents.android

internal data class MicrophoneReading(val dbfs: Float, val onlyZeros: Boolean)

/** Retains at most five seconds of complete 20 ms input frames for local playback. */
internal class MicrophoneSample {
    private val maximumFrames = SAMPLE_RATE * 5 / CAPTURE_FRAME
    private val recent = ArrayDeque<ShortArray>(maximumFrames)
    private var zeros = 0
    private var latest: MicrophoneReading? = null

    @Synchronized
    fun record(frame: ShortArray) {
        require(frame.size == CAPTURE_FRAME)
        if (recent.size == maximumFrames) recent.removeFirst()
        recent.addLast(frame.copyOf())
        zeros = if (frame.all { it == 0.toShort() }) (zeros + 1).coerceAtMost(100) else 0
        latest = MicrophoneReading(levelDbfs(rms(frame)), zeros == 100)
    }

    @Synchronized
    fun clear() {
        recent.clear()
        zeros = 0
        latest = null
    }

    @Synchronized
    fun reading(): MicrophoneReading? = latest

    @Synchronized
    fun pcm(): ShortArray = ShortArray(recent.size * CAPTURE_FRAME).also { result ->
        recent.forEachIndexed { index, frame -> frame.copyInto(result, index * CAPTURE_FRAME) }
    }
}
