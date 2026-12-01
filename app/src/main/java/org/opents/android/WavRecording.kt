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
import kotlin.math.roundToInt

internal class WavRecording(
    private val target: File,
    scope: CoroutineScope,
    private val maxDataBytes: Int = WAV_DATA_LIMIT,
    open: (File) -> RandomAccessFile = { RandomAccessFile(it, "rw") },
    report: (String) -> Unit,
) {
    private val frames = Channel<ByteArray>(capacity = 64)
    private val microphone = ArrayDeque<ShortArray>()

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
                            val count = minOf(frame.size, maxDataBytes - size)
                            stream.write(frame, 0, count)
                            size += count
                            if (size == maxDataBytes) break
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
                frames.close()
                partial.delete()
            }
            cancellation?.let { throw it }
        }.invokeOnCompletion { frames.cancel() }
    }

    @Synchronized
    fun capture(samples: ShortArray) {
        if (microphone.size >= 6) microphone.removeFirst()
        microphone.addLast(samples.copyOf())
    }

    fun render(output: FloatArray) {
        require(output.size % WAV_CHANNELS == 0)
        val input = synchronized(this) { microphone.removeFirstOrNull() }
        val bytes = ByteBuffer.allocate(output.size * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        output.forEachIndexed { channelSample, received ->
            val local = input?.getOrNull(channelSample / 2)?.div(32768f) ?: 0f
            bytes.putShort(((received + local).coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
        }
        frames.trySend(bytes.array())
    }

    fun close() {
        frames.close()
    }
}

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
