package org.opents.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import kotlin.math.roundToInt

internal class WavRecording(
    private val target: File,
    scope: CoroutineScope,
    private val maxDataBytes: Int = WAV_DATA_LIMIT,
    open: (File) -> RandomAccessFile = { RandomAccessFile(it, "rw") },
    report: (String) -> Unit,
) {
    private val frames = Channel<ByteBuffer>(capacity = WAV_QUEUE_CAPACITY)
    // One writer, one renderer, and at most WAV_QUEUE_CAPACITY queued frames.
    private val freeFrames = ArrayBlockingQueue<ByteBuffer>(WAV_QUEUE_CAPACITY + 2)
    private val microphone = ArrayDeque<ShortArray>()
    private val freeInputs = ArrayDeque<ShortArray>()
    @Volatile private var closed = false

    init {
        require(maxDataBytes in WAV_BLOCK_BYTES..WAV_DATA_LIMIT && maxDataBytes % WAV_BLOCK_BYTES == 0)
        scope.launch(Dispatchers.IO) {
            val partial = File(target.parentFile, "${target.name}.part")
            var size = 0
            var cancellation: CancellationException? = null
            try {
                open(partial).use { stream ->
                    stream.setLength(0)
                    stream.write(wavHeader(0))
                    try {
                        for (frame in frames) {
                            val count = minOf(frame.position(), maxDataBytes - size)
                            stream.write(frame.array(), 0, count)
                            // Only a completed write gives the renderer ownership again.
                            freeFrames.offer(frame)
                            size += count
                            if (size == maxDataBytes) {
                                break
                            }
                        }
                    } catch (failure: CancellationException) {
                        cancellation = failure
                    }
                    stream.seek(0)
                    stream.write(wavHeader(size))
                }
                if (size != 0 && !partial.renameTo(target)) throw IOException("Cannot finalize recording.")
                if (size == maxDataBytes) report("Recording size limit reached.")
            } catch (failure: IOException) {
                report(failure.localizedMessage ?: "Recording could not be saved.")
            } finally {
                close()
                partial.delete()
            }
            cancellation?.let { throw it }
        }.invokeOnCompletion {
            closed = true
            frames.cancel()
        }
    }

    @Synchronized
    fun capture(samples: ShortArray) {
        if (closed) return
        require(samples.size <= CAPTURE_FRAME)
        val slot = if (microphone.size == MIC_QUEUE_CAPACITY) {
            microphone.removeFirst()
        } else {
            freeInputs.removeFirstOrNull() ?: ShortArray(CAPTURE_FRAME)
        }
        samples.copyInto(slot)
        if (samples.size < slot.size) slot.fill(0, samples.size)
        microphone.addLast(slot)
    }

    fun render(output: FloatArray) {
        if (closed) return
        require(output.size <= PLAYBACK_SAMPLES && output.size % WAV_CHANNELS == 0)
        val input = synchronized(this) { microphone.removeFirstOrNull() }
        val bytes = freeFrames.poll()
            ?: ByteBuffer.allocate(PLAYBACK_SAMPLES * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bytes.clear()
        output.forEachIndexed { channelSample, received ->
            val local = if (input == null) 0f else input[channelSample / WAV_CHANNELS] / 32768f
            bytes.putShort(((received + local).coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
        }
        if (input != null) synchronized(this) { freeInputs.addLast(input) }
        if (!frames.trySend(bytes).isSuccess) freeFrames.offer(bytes)
    }

    fun close() {
        closed = true
        frames.close()
    }
}

private const val MIC_QUEUE_CAPACITY = 6
private const val WAV_QUEUE_CAPACITY = 64
private const val WAV_CHANNELS = 2
private const val WAV_BLOCK_BYTES = WAV_CHANNELS * Short.SIZE_BYTES
private const val WAV_DATA_LIMIT = 1_500_000_000

internal fun wavHeader(dataSize: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
    put("RIFF".toByteArray())
    putInt(dataSize + 36)
    put("WAVEfmt ".toByteArray())
    putInt(16)
    putShort(1)
    putShort(WAV_CHANNELS.toShort())
    putInt(48_000)
    putInt(192_000)
    putShort(WAV_BLOCK_BYTES.toShort())
    putShort(16)
    put("data".toByteArray())
    putInt(dataSize)
}.array()
