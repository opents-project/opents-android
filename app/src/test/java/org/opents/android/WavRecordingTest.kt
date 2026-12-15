package org.opents.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WavRecordingTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun writesStereoPcmHeaderAndDataLength() {
        val bytes = wavHeader(7680)
        val fields = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", bytes.copyOfRange(0, 4).decodeToString())
        assertEquals(7716, fields.getInt(4))
        assertEquals("WAVE", bytes.copyOfRange(8, 12).decodeToString())
        assertEquals(2, fields.getShort(22).toInt())
        assertEquals(48000, fields.getInt(24))
        assertEquals(7680, fields.getInt(40))
    }

    @Test
    fun fillsAnAlignedLimitAndPublishesTheWavBeforeReportingIt() = runBlocking {
        val target = File(directory.root, "limited.wav")
        val report = CompletableDeferred<Pair<String, ByteArray>>()
        coroutineScope {
            val recorder = WavRecording(target, this, maxDataBytes = 12) {
                report.complete(it to target.readBytes())
            }
            recorder.render(floatArrayOf(0f, 1f, 0f, 1f))
            recorder.render(floatArrayOf(-1f, 0f, 1f, 1f))
            val (reason, bytes) = withTimeout(5_000) { report.await() }
            assertEquals("Recording size limit reached.", reason)
            assertEquals(56, bytes.size)
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(48, header.getInt(4))
            assertEquals(12, header.getInt(40))
            assertEquals(-32767, header.getShort(52).toInt())
        }
        assertFalse(File(directory.root, "limited.wav.part").exists())
    }

    @Test
    fun reachesTheExactLimitWithoutWaitingForAnotherFrame() = runBlocking {
        val target = File(directory.root, "exact.wav")
        val report = CompletableDeferred<String>()
        withTimeout(5_000) {
            coroutineScope {
                WavRecording(target, this, maxDataBytes = 8) { report.complete(it) }
                    .render(FloatArray(4))
                assertEquals("Recording size limit reached.", report.await())
            }
        }
        assertWavLength(target, 8)
    }

    @Test
    fun closesAndDrainsAllAcceptedFrames() = runBlocking {
        val target = File(directory.root, "closed.wav")
        coroutineScope {
            val recorder = WavRecording(target, this) { throw AssertionError(it) }
            repeat(3) { recorder.render(FloatArray(4)) }
            recorder.close()
        }
        assertWavLength(target, 24)
    }

    @Test
    fun cancellationFinalizesTheAlreadyWrittenSamples() = runBlocking {
        val target = File(directory.root, "cancelled.wav")
        val partial = File(directory.root, "cancelled.wav.part")
        val writer = launch {
            WavRecording(target, this) { throw AssertionError(it) }.render(FloatArray(4))
        }
        withTimeout(5_000) {
            while (partial.length() < 52L) delay(10)
            writer.cancelAndJoin()
        }
        assertWavLength(target, 8)
        assertFalse(partial.exists())
    }

    @Test
    fun reportsARealDescriptorWriteFailureAndRemovesThePartial() = runBlocking {
        val target = File(directory.root, "failed.wav")
        val report = CompletableDeferred<String>()
        coroutineScope {
            val recorder = WavRecording(target, this, open = { file ->
                object : RandomAccessFile(file, "rw") {
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        close()
                        super.write(bytes, offset, length)
                    }
                }
            }) { report.complete(it) }
            recorder.render(FloatArray(4))
            recorder.close()
            assertTrue(withTimeout(5_000) { report.await() }.isNotBlank())
        }
        assertFalse(target.exists())
        assertFalse(File(directory.root, "failed.wav.part").exists())
    }

    @Test
    fun reportsAFinalizationFailureWithoutReplacingTheDestination() = runBlocking {
        val target = File(directory.root, "busy.wav").also { assertTrue(it.mkdir()) }
        val previous = File(target, "existing").also { it.writeText("preserved") }
        val report = CompletableDeferred<String>()
        coroutineScope {
            val recorder = WavRecording(target, this) { report.complete(it) }
            recorder.render(FloatArray(4))
            recorder.close()
            assertEquals("Cannot finalize recording.", withTimeout(5_000) { report.await() })
        }
        assertEquals("preserved", previous.readText())
        assertFalse(File(directory.root, "busy.wav.part").exists())
    }

    @Test
    fun blockedWriterKeepsItsFrameAndQueuedFramesUntilEachWriteFinishes() = runBlocking {
        val target = File(directory.root, "slow.wav")
        val firstWrite = CompletableDeferred<Unit>()
        val drained = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val buffers = mutableSetOf<ByteArray>()
        coroutineScope {
            val recorder = WavRecording(target, this, open = { file ->
                object : RandomAccessFile(file, "rw") {
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        if (length == 4) {
                            if (firstWrite.complete(Unit)) check(resume.await(5, TimeUnit.SECONDS))
                            buffers.add(bytes)
                            if (filePointer == 44L + 64 * 4) drained.complete(Unit)
                        }
                        super.write(bytes, offset, length)
                    }
                }
            }) { throw AssertionError(it) }
            fun render(value: Int) {
                val level = value / 32767f
                recorder.render(floatArrayOf(level, -level))
            }
            try {
                render(1)
                withTimeout(5_000) { firstWrite.await() }
                // 64 more fit, the rest must not overwrite pending audio.
                for (value in 2..200) render(value)
                resume.countDown()
                withTimeout(5_000) { drained.await() }
                render(66) // The previously rejected buffer returns first.
                render(67) // A completed write must now supply this buffer.
            } finally {
                resume.countDown()
                recorder.close()
            }
            render(68)
        }
        assertEquals(66, buffers.size)
        assertWavLength(target, 67 * 4)
        val data = ByteBuffer.wrap(target.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        data.position(44)
        for (value in 1..67) {
            assertEquals(value, data.short.toInt())
            assertEquals(-value, data.short.toInt())
        }
    }

    @Test
    fun microphoneKeepsNewestSixSnapshotsAndClearsTheTailOnReuse() = runBlocking {
        val target = File(directory.root, "inputs.wav")
        coroutineScope {
            val recorder = WavRecording(target, this) { throw AssertionError(it) }
            val samples = ShortArray(2)
            for (value in 1..8) {
                samples.fill(value.toShort())
                recorder.capture(samples)
            }
            samples.fill(100)
            repeat(6) { recorder.render(FloatArray(4)) }
            recorder.capture(shortArrayOf(9))
            recorder.render(FloatArray(4))
            recorder.render(FloatArray(4))
            recorder.close()
        }
        assertWavLength(target, 8 * 8)
        val data = ByteBuffer.wrap(target.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        data.position(44)
        for (value in 3..8) repeat(4) { assertEquals(value, data.short.toInt()) }
        repeat(2) { assertEquals(9, data.short.toInt()) }
        repeat(6) { assertEquals(0, data.short.toInt()) }
    }

    private fun assertWavLength(target: File, expectedSize: Int) {
        RandomAccessFile(target, "r").use { wav ->
            assertEquals(44L + expectedSize, wav.length())
            assertEquals("RIFF", ByteArray(4).also(wav::readFully).decodeToString())
            assertEquals(expectedSize + 36, Integer.reverseBytes(wav.readInt()))
            wav.seek(40L)
            assertEquals(expectedSize, Integer.reverseBytes(wav.readInt()))
        }
    }
}
