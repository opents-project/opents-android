package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionNotificationTest {
    @Test
    fun onlyAnEstablishedVoiceConnectionWithAStartTimeGetsCallStyle() {
        val connecting = VoiceConnectionStatus(VoiceNotificationTarget(1, "one"), "First", null,
            reconnecting = false, connected = false, connectedAtMillis = 0)
        val connected = connecting.copy(channel = "General", connected = true, connectedAtMillis = 20)
        assertFalse(connected.canUseOngoingCall(30, enabled = true))
        assertTrue(connected.canUseOngoingCall(31, enabled = true))
        assertTrue(connected.canUseOngoingCall(36, enabled = true))
        assertFalse(connected.canUseOngoingCall(36, enabled = false))
        assertFalse(connected.canUseOngoingCall(36, enabled = true, dismissed = true))
        assertTrue(connected.canUseOngoingCall(36, enabled = true, dismissed = false))
        assertFalse(connecting.canUseOngoingCall(36, enabled = true))
        assertFalse(connected.copy(connectedAtMillis = 0).canUseOngoingCall(36, enabled = true))
        assertFalse(connected.copy(reconnecting = true).canUseOngoingCall(36, enabled = true))
        assertFalse(null.canUseOngoingCall(36, enabled = true))
    }

    @Test
    fun notificationStaysWithTheSelectedConnectionAndItsExactActionTarget() {
        val selected = VoiceConnectionStatus(VoiceNotificationTarget(1, "one"), "First", null,
            reconnecting = true, connected = false, connectedAtMillis = 10)
        val other = VoiceConnectionStatus(VoiceNotificationTarget(2, "two"), "Second", "General",
            reconnecting = false, connected = true, connectedAtMillis = 20)
        val reconnecting = VoiceSessionStatus(listOf(selected, other)).notificationConnection()
        assertEquals(selected.target, reconnecting?.target)
        assertFalse(reconnecting.canUseOngoingCall(36, enabled = true))
        val switched = VoiceSessionStatus(listOf(other, selected)).notificationConnection()
        assertEquals(other.target, switched?.target)
        assertEquals(20L, switched?.connectedAtMillis)
        assertTrue(switched.canUseOngoingCall(36, enabled = true))
        assertNull(VoiceSessionStatus(emptyList()).notificationConnection())
    }

    @Test
    fun talkActionRequiresAReadyConnectionAndConfiguredTalkChannels() {
        val voice = VoiceConnectionStatus(VoiceNotificationTarget(1, "one"), "Server", "Channel",
            reconnecting = false, connected = true, connectedAtMillis = 10)
        assertFalse(voice.offersOpenTalk())
        val configured = voice.copy(hasTalkChannels = true)
        assertTrue(configured.offersOpenTalk())
        assertFalse(configured.copy(connected = false).offersOpenTalk())
        assertFalse(configured.copy(reconnecting = true).offersOpenTalk())
        assertFalse(null.offersOpenTalk())
    }


    @Test
    fun disconnectConfirmationRejectsReplacedSessionsAndNewAudioGenerations() {
        val original = VoiceNotificationTarget(42, "original")
        val request = VoiceDisconnectRequest(original, 5uL)
        assertTrue(request.matches(original, 5uL, ready = true))
        assertFalse(request.matches(original, 5uL, ready = false))
        assertFalse(request.matches(original, 6uL, ready = true))
        assertFalse(request.matches(original.copy(connectionToken = "new"), 5uL, ready = true))
        assertFalse(request.matches(original.copy(tabId = 43), 5uL, ready = true))
    }


    @Test
    fun sameServerOrSameDisplayNameRequiresExtraConnectionIdentity() {
        assertTrue(hasVoiceServerCollision("id", "Name", listOf("id" to "Renamed")))
        assertTrue(hasVoiceServerCollision("id", "Name", listOf("other-id" to "Name")))
        assertFalse(hasVoiceServerCollision("id", "Name", listOf("other-id" to "Other name")))
        assertFalse(hasVoiceServerCollision(null, "", listOf(null to "")))
    }

}
