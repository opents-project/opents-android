package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionNotificationTest {
    @Test
    fun promotionRequiresAnEstablishedVoiceConnectionOnAndroid16OrLater() {
        val connecting = VoiceConnectionStatus(1, "First", null, reconnecting = false, connected = false)
        val connected = connecting.copy(channel = "General", connected = true)
        assertFalse(connected.canRequestLiveUpdate(35))
        assertTrue(connected.canRequestLiveUpdate(36))
        assertFalse(connecting.canRequestLiveUpdate(36))
        assertFalse(connected.copy(reconnecting = true).canRequestLiveUpdate(36))
        assertFalse(null.canRequestLiveUpdate(36))
    }

    @Test
    fun notificationTargetsTheConnectionItCanPromoteAndFallsBackWhileConnecting() {
        val reconnecting = VoiceConnectionStatus(1, "First", null, reconnecting = true, connected = false)
        val connected = VoiceConnectionStatus(2, "Second", "General", reconnecting = false, connected = true)
        assertEquals(connected, VoiceSessionStatus(listOf(reconnecting, connected)).notificationConnection())
        assertEquals(reconnecting, VoiceSessionStatus(listOf(reconnecting)).notificationConnection())
        assertNull(VoiceSessionStatus(emptyList()).notificationConnection())
    }
}
