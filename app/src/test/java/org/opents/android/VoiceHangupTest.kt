package org.opents.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceHangupTest {
    private val target = VoiceNotificationTarget(1, "first")
    private val call = VoiceConnectionStatus(target, "Server", "Room", false, true, 123L, audioGeneration = 3u)
    private val request = VoiceDisconnectRequest(target, 3u)
    private val prompt = HangupPrompt(request, "unique", 10000)

    @Test fun onlyThisConfirmationCanHangUpBeforeDeadline() {
        assertTrue(prompt.accepts(request, "unique", call, 9999))
        assertFalse(prompt.accepts(request, "unique", call, 10000))
        assertFalse(prompt.accepts(request, "previous", call, 1))
        assertFalse(prompt.accepts(request, null, call, 1))
        assertFalse(prompt.accepts(request.copy(audioGeneration = 2u), "unique", call, 1))
    }

    @Test fun changingServerOrReconnectingInvalidatesConfirmation() {
        assertFalse(prompt.valid(null, 1))
        assertFalse(prompt.valid(call.copy(target = target.copy(tabId = 2)), 1))
        assertFalse(prompt.valid(call.copy(target = target.copy(connectionToken = "other")), 1))
        assertFalse(prompt.valid(call.copy(reconnecting = true), 1))
        assertFalse(prompt.valid(call.copy(connected = false), 1))
        assertFalse(prompt.valid(call.copy(audioGeneration = 4u), 1))
    }
}
