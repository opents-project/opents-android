package org.opents.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionNotificationTest {
    @Test
    fun reconnectHidesStaleMicrophoneStateAndKeepsTheLastRoom() {
        val current = VoiceConnectionStatus(VoiceNotificationTarget(1, "one"), "Server", "Lobby",
            reconnecting = false, connected = true, connectedAtMillis = 10, voiceLabel = R.string.talk_microphone_muted)
        val labels = mapOf(R.string.talk_microphone_muted to "Muted", R.string.voice_reconnecting to "Reconnecting",
            R.string.connecting to "Connecting")
        assertEquals("Lobby · Muted", current.detail(labels::getValue))
        val lost = current.copy(reconnecting = true, connected = false)
        assertEquals("Reconnecting · Lobby", lost.detail(labels::getValue))
        assertEquals("Reconnecting", lost.copy(room = null).detail(labels::getValue))
        assertEquals("Connecting", lost.copy(reconnecting = false).detail(labels::getValue))
    }


    @Test
    fun warningDismissalLastsUntilTheServiceRecoversOrConnectionsEnd() = runBlocking {
        val startup = VoiceServiceStartup()
        assertFalse(startup.showWarning)
        startup.ensure({ true }, {}) {}
        assertTrue(startup.showWarning)
        startup.dismissWarning()
        assertTrue(startup.unavailable)
        startup.ensure({ true }, {}) {}
        assertFalse(startup.showWarning)
        startup.reset()
        assertFalse(startup.showWarning)
        startup.ensure({ true }, {}) {}
        assertTrue(startup.showWarning)
        startup.reset()
        assertFalse(startup.showWarning)
    }

    @Test
    fun voiceServiceProtectsEstablishedConnectionsThroughoutReconnect() {
        val draft = VoiceConnectionStatus(VoiceNotificationTarget(1, "one"), "First", null,
            reconnecting = false, connected = false, connectedAtMillis = 0)
        assertFalse(null.needsVoiceService())
        assertFalse(VoiceSessionStatus(listOf(draft)).needsVoiceService())
        assertTrue(VoiceSessionStatus(listOf(draft.copy(connected = true))).needsVoiceService())
        assertTrue(VoiceSessionStatus(listOf(draft, draft.copy(reconnecting = true))).needsVoiceService())
    }

    @Test
    fun loginStartsImmediatelyButOnlyEstablishedSessionsRetry() = runBlocking {
        val startup = VoiceServiceStartup()
        var starts = 0
        startup.request { starts++ }
        startup.ensure({ false }, { starts++ }) { error("Login must not start the timeout") }
        assertEquals(1, starts)
        assertFalse(startup.unavailable)
        startup.ensure({ true }, { starts++ }) {}
        assertEquals(2, starts)
        assertTrue(startup.unavailable)
    }

    @Test
    fun serviceCallbackSuppressesRetryAndLateSuccessClearsFailure() = runBlocking {
        val startup = VoiceServiceStartup()
        var starts = 0
        var running = false
        startup.ensure({ !running }, { starts++ }) {
            running = true
            startup.reset()
        }
        assertEquals(1, starts)
        assertFalse(startup.unavailable)
        running = false
        startup.ensure({ !running }, { starts++ }) {}
        assertEquals(3, starts)
        assertTrue(startup.unavailable)
        startup.reset()
        assertFalse(startup.unavailable)
    }

    @Test
    fun pauseDefersRetryUntilResumeAndIdleCancelsPendingStart() = runBlocking {
        val startup = VoiceServiceStartup()
        var starts = 0
        var resumed = true
        startup.ensure({ resumed }, { starts++ }) { resumed = false }
        assertEquals(1, starts)
        assertFalse(startup.unavailable)
        resumed = true
        startup.ensure({ resumed }, { starts++ }) {
            if (starts == 2) resumed = false
        }
        assertEquals(2, starts)
        assertFalse(startup.unavailable)
        startup.reset()
        startup.ensure({ false }, { starts++ }) {}
        assertEquals(2, starts)
    }

    @Test
    fun onlyAnEstablishedVoiceConnectionWithAStartTimeGetsCallStyle() {
        val connecting = VoiceConnectionStatus(VoiceNotificationTarget(1, "one"), "First", null,
            reconnecting = false, connected = false, connectedAtMillis = 0)
        val connected = connecting.copy(room = "General", connected = true, connectedAtMillis = 20)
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
    fun emptyPresetsDoNotOfferTalkButCrossServerTargetsDo() {
        val empty = TalkGroup("a", "Empty", emptyList())
        assertFalse(emptyList<TalkGroup>().hasTalkTargets())
        assertFalse(listOf(empty).hasTalkTargets())
        val other = TalkTarget("other", "uid", "Remote", TalkTargetKind.ROOM, "2", "Lobby")
        assertTrue(listOf(empty, TalkGroup("b", "Dispatch", listOf(other))).hasTalkTargets())
    }

    @Test
    fun talkActionRequiresAReadyConnectionAndConfiguredTalkChannels() {
        val voice = VoiceConnectionStatus(VoiceNotificationTarget(1, "one"), "Server", "Room",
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
