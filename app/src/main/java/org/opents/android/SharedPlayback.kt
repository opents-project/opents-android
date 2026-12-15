package org.opents.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Membership changes on Main. The single writer sees an immutable snapshot for each tick.
internal class SharedPlayback(
    private val scope: CoroutineScope,
    private val play: suspend (SharedPlayback) -> Unit,
) {
    private class Source(val read: () -> ByteArray, val record: (FloatArray) -> Unit) {
        val failure = CompletableDeferred<Exception>()
    }

    @Volatile private var sources = emptyArray<Source>()
    private var writer: Job? = null
    private val trackLock = Mutex()
    private val decoder = PlaybackPcm()
    private val mix = FloatArray(PLAYBACK_SAMPLES)
    private val silence = FloatArray(PLAYBACK_SAMPLES)

    suspend fun listen(read: () -> ByteArray, record: (FloatArray) -> Unit) {
        val source = Source(read, record)
        sources += source
        if (sources.size == 1) {
            writer = scope.launch {
                try {
                    // During a quick unmute the previous blocking write can still be unwinding.
                    trackLock.withLock { play(this@SharedPlayback) }
                    error("Audio output stopped.")
                } catch (failure: Exception) {
                    ensureActive()
                    val failed = sources
                    sources = emptyArray()
                    failed.forEach { it.failure.complete(failure) }
                }
            }
        }
        try {
            throw source.failure.await()
        } finally {
            source.failure.cancel()
            if (source in sources) {
                sources = sources.filterNot { it === source }.toTypedArray()
                if (sources.isEmpty()) {
                    writer?.cancel()
                    writer = null
                }
            }
        }
    }

    // Only the writer calls this. Record each connection before mixing, including silent ticks.
    suspend fun nextFrame(): FloatArray {
        val snapshot = sources
        // A cancelled writer must not consume the first frame of a replacement stream.
        kotlin.coroutines.coroutineContext.ensureActive()
        var count = 0
        for (source in snapshot) {
            if (!source.failure.isActive) continue
            try {
                val bytes = source.read()
                if (!source.failure.isActive) continue
                val frame = decoder.decode(bytes)
                source.record(frame)
                if (bytes.isEmpty()) continue
                if (count++ == 0) frame.copyInto(mix)
                else for (i in mix.indices) mix[i] += frame[i]
            } catch (failure: Exception) {
                source.failure.complete(failure)
            }
        }
        if (count == 0) return silence
        if (count > 1) for (i in mix.indices) mix[i] = mix[i].coerceIn(-1f, 1f)
        return mix
    }

    fun isSilence(frame: FloatArray) = frame === silence
}
