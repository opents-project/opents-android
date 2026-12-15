package org.opents.android

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedPlaybackTest {
    private fun frame(value: Float) = ByteBuffer.allocate(PLAYBACK_SAMPLES * Float.SIZE_BYTES)
        .order(ByteOrder.LITTLE_ENDIAN).putFloat(value).putFloat(-value).array()

    @Test fun multipleListenersShareOneWriterAndRecordOnlyTheirOwnAudio() = runBlocking {
        var starts = 0
        var stops = 0
        val playback = SharedPlayback(this) {
            starts++
            try { awaitCancellation() } finally { stops++ }
        }
        val firstRecording = mutableListOf<Float>()
        val secondRecording = mutableListOf<Float>()
        val first = launch { playback.listen({ frame(0.75f) }) { firstRecording += it.first() } }
        var payload = frame(0.5f)
        val second = launch { playback.listen({ payload }) { secondRecording += it.first() } }
        yield()
        yield()
        assertEquals(1, starts)
        val mix = playback.nextFrame()
        assertEquals(1f, mix[0])
        assertEquals(-1f, mix[1])
        payload = byteArrayOf()
        assertSame(mix, playback.nextFrame())
        assertEquals(0.75f, mix[0])
        first.cancelAndJoin()
        assertEquals(0, stops)
        assertTrue(playback.isSilence(playback.nextFrame()))
        payload = frame(-0.25f)
        assertEquals(-0.25f, playback.nextFrame().first())
        assertEquals(listOf(0.75f, 0.75f), firstRecording)
        assertEquals(listOf(0.5f, 0f, 0f, -0.25f), secondRecording)
        second.cancelAndJoin()
        yield()
        assertEquals(1, stops)
    }

    @Test fun aBrokenSourceDoesNotStopHealthyListeners() = runBlocking {
        val playback = SharedPlayback(this) { awaitCancellation() }
        val broken = launch {
            val result = runCatching { playback.listen({ ByteArray(1) }) {} }
            assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        }
        val healthy = launch { playback.listen({ frame(0.5f) }) {} }
        yield()
        assertEquals(0.5f, playback.nextFrame().first())
        broken.join()
        assertTrue(healthy.isActive)
        assertEquals(0.5f, playback.nextFrame().first())
        healthy.cancelAndJoin()
    }

    @Test fun hardwareFailureReachesAllListenersAndAllowsRestart() = runBlocking {
        var starts = 0
        val error = IllegalStateException("route")
        val fail = CompletableDeferred<Unit>()
        val playback = SharedPlayback(this) {
            if (++starts == 1) {
                fail.await()
                throw error
            }
            awaitCancellation()
        }
        val listeners = List(2) {
            launch {
                val result = runCatching { playback.listen({ frame(0.25f) }) {} }
                assertSame(error, result.exceptionOrNull())
            }
        }
        yield()
        fail.complete(Unit)
        listeners.forEach { it.join() }
        val restarted = launch { playback.listen({ frame(-0.5f) }) {} }
        yield()
        yield()
        assertEquals(2, starts)
        assertFalse(playback.isSilence(playback.nextFrame()))
        restarted.cancelAndJoin()
    }

    @Test fun fastUnmuteWaitsForThePreviousTrackToRelease() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val unwinding = CompletableDeferred<Unit>()
        val reopened = CompletableDeferred<Unit>()
        var starts = 0
        val playback = SharedPlayback(this) {
            if (++starts == 1) {
                try {
                    awaitCancellation()
                } finally {
                    unwinding.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
            }
            reopened.complete(Unit)
            awaitCancellation()
        }
        val initial = launch { playback.listen({ frame(0.5f) }) {} }
        yield()
        yield()
        initial.cancelAndJoin()
        unwinding.await()
        val resumed = launch { playback.listen({ frame(0.25f) }) {} }
        yield()
        yield()
        assertEquals(1, starts)
        release.complete(Unit)
        reopened.await()
        assertEquals(2, starts)
        assertEquals(0.25f, playback.nextFrame().first())
        resumed.cancelAndJoin()
    }
}
