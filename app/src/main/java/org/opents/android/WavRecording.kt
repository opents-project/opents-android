package org.opents.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal class WavRecording(
    private val target: File,
    scope: CoroutineScope,
    report: (String) -> Unit,
) {
    private val frames = Channel<ByteArray>(capacity = 64)
    private val microphone = ArrayDeque<ShortArray>()

    init {
        scope.launch(Dispatchers.IO) {
            val partial = File(target.parentFile, "${target.name}.part")
            var size = 0
            try {
                RandomAccessFile(partial, "rw").use { stream ->
                    stream.write(wavHeader(0))
                    try {
                        for (frame in frames) {
                            if (size > 1_500_000_000 - frame.size) {
                                report("Recording size limit reached.")
                                break
                            }
                            stream.write(frame)
                            size += frame.size
                        }
                    } finally {
                        stream.seek(0)
                        stream.write(wavHeader(size))
                    }
                }
                if (size != 0 && !partial.renameTo(target)) throw java.io.IOException("Cannot finalize recording.")
            } catch (failure: CancellationException) {
                if (size != 0) partial.renameTo(target)
                throw failure
            } catch (failure: java.io.IOException) {
                report(failure.localizedMessage ?: "Recording could not be saved.")
            } finally {
                frames.close()
                partial.delete()
            }
        }
    }

    @Synchronized
    fun capture(samples: ShortArray) {
        if (microphone.size >= 6) microphone.removeFirst()
        microphone.addLast(samples.copyOf())
    }

    fun render(output: FloatArray) {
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

internal fun wavHeader(dataSize: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
    put("RIFF".toByteArray())
    putInt(dataSize + 36)
    put("WAVEfmt ".toByteArray())
    putInt(16)
    putShort(1)
    putShort(2)
    putInt(48_000)
    putInt(192_000)
    putShort(4)
    putShort(16)
    put("data".toByteArray())
    putInt(dataSize)
}.array()
