package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.opents_core.Snapshot

class ReconnectPresentationTest {
    @Test
    fun emptyReconnectSnapshotKeepsTheConversationVisible() {
        val connected = Snapshot("Fixture", "server", false, 1uL, emptyList(), emptyList(), 4uL,
            emptyList(), "test identity", null)
        val transport = connected.copy(server = "", reconnecting = true, currentChannel = null,
            audioGeneration = 2uL)
        val interrupted = visibleSnapshot(connected, transport)
        assertEquals(4uL, interrupted.currentChannel)
        assertEquals("Fixture", interrupted.server)
        assertEquals(2uL, interrupted.audioGeneration)
        assertTrue(interrupted.reconnecting)

        val resumed = visibleSnapshot(interrupted, connected.copy(audioGeneration = 2uL))
        assertEquals(4uL, resumed.currentChannel)
        assertFalse(resumed.reconnecting)
    }
}
