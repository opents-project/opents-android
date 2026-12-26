package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.opents_core.Snapshot

class ReconnectPresentationTest {
    @Test
    fun offlineOverridesBothAttemptAndCountdown() {
        assertEquals(R.string.reconnect_offline, retryStatusLabel(true, 0u))
        assertEquals(R.string.reconnect_offline, retryStatusLabel(true, 15u))
        assertEquals(R.string.reconnect_attempting, retryStatusLabel(false, 0u))
        assertEquals(R.string.reconnect_next, retryStatusLabel(false, 2u))
    }

    @Test
    fun backgroundChoiceIsScopedToOneServerAndOneOutage() {
        val idle: ReconnectPrompt? = null
        assertNull(idle.updated(false))
        val first = checkNotNull(idle.updated(true))
        first.background = true
        val retry = checkNotNull(first.updated(true))
        assertTrue(retry === first)
        assertTrue(retry.background)
        assertFalse(checkNotNull(idle.updated(true)).background)

        val ready = retry.updated(false)
        assertNull(ready)
        val next = checkNotNull(ready.updated(true))
        assertTrue(next !== first)
        assertFalse(next.background)
    }

    @Test
    fun emptyReconnectSnapshotKeepsTheConversationVisible() {
        val connected = Snapshot("Fixture", "server", false, 1uL, emptyList(), emptyList(), 4uL,
            emptyList(), "test identity", null)
        val transport = connected.copy(server = "", reconnecting = true, currentRoom = null,
            audioGeneration = 2uL)
        val interrupted = visibleSnapshot(connected, transport)
        assertEquals(4uL, interrupted.currentRoom)
        assertEquals("Fixture", interrupted.server)
        assertEquals(2uL, interrupted.audioGeneration)
        assertTrue(interrupted.reconnecting)
        assertEquals(R.string.reconnecting, talkBlockedNotice(interrupted.reconnecting, false, false))

        val resumed = visibleSnapshot(interrupted, connected.copy(audioGeneration = 2uL))
        assertEquals(4uL, resumed.currentRoom)
        assertFalse(resumed.reconnecting)
        assertNull(talkBlockedNotice(resumed.reconnecting, false, false))
        assertEquals(R.string.talk_microphone_muted, talkBlockedNotice(resumed.reconnecting, true, false))
        assertEquals(R.string.voice_output_paused, talkBlockedNotice(resumed.reconnecting, false, true))
    }
}
