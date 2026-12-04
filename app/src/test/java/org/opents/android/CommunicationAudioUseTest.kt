package org.opents.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunicationAudioUseTest {
    @Test
    fun routeSurvivesClosingOneSessionAndWaitsForTheLastTrack() = runBlocking {
        val events = mutableListOf<String>()
        val use = CommunicationAudioUse({ events += "acquire" }, { events += "restore" })
        use.attach()
        use.attach()
        val first = launch(start = CoroutineStart.UNDISPATCHED) { use.playback { awaitCancellation() } }
        val second = launch(start = CoroutineStart.UNDISPATCHED) { use.playback { awaitCancellation() } }

        use.detach()
        first.cancelAndJoin()
        assertTrue(use.active)
        assertEquals(listOf("acquire"), events)

        use.detach()
        assertTrue(use.active)
        second.cancelAndJoin()
        assertFalse(use.active)
        assertEquals(listOf("acquire", "restore"), events)
    }

    @Test
    fun nextCaptureWaitsForThePreviousCaptureToUnwind() = runBlocking {
        val events = mutableListOf<String>()
        val use = CommunicationAudioUse({ events += "acquire" }, { events += "restore" })
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            use.captureExclusive {
                events += "old capture"
                try {
                    awaitCancellation()
                } finally {
                    events += "old release"
                }
            }
        }
        val secondStarted = CompletableDeferred<Unit>()
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            use.captureExclusive {
                use.playback {
                    events += "new capture"
                    secondStarted.complete(Unit)
                }
            }
        }

        assertFalse(secondStarted.isCompleted)
        assertFalse(use.active)
        first.cancelAndJoin()
        second.join()
        assertEquals(listOf("old capture", "old release", "acquire", "new capture", "restore"), events)
        assertFalse(use.active)
    }
}
