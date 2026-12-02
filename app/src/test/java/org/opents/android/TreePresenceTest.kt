package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TreePresenceTest {
    @Test
    fun awayTakesPrecedenceOverBothMutedDevicesAndVoiceActivity() {
        assertEquals(TreePresence.AWAY, treePresence(isAway = true, outputOff = true, microphoneOff = true, speaking = true))
    }

    @Test
    fun mutedOutputTakesPrecedenceOverMutedInputAndVoiceActivity() {
        assertEquals(TreePresence.OUTPUT_OFF, treePresence(isAway = false, outputOff = true, microphoneOff = true, speaking = true))
    }

    @Test
    fun microphoneMuteTakesPrecedenceOverVoiceActivity() {
        assertEquals(TreePresence.MICROPHONE_OFF, treePresence(isAway = false, outputOff = false, microphoneOff = true, speaking = true))
    }

    @Test
    fun availableMembersShowVoiceActivityOrIdle() {
        assertEquals(TreePresence.SPEAKING, treePresence(isAway = false, outputOff = false, microphoneOff = false, speaking = true))
        assertEquals(TreePresence.IDLE, treePresence(isAway = false, outputOff = false, microphoneOff = false, speaking = false))
    }

    @Test
    fun emptyAwayReasonDoesNotAddAVisibleLabel() {
        assertNull(treeAwayReason(null))
        assertNull(treeAwayReason(""))
        assertNull(treeAwayReason(" \t\n "))
    }

    @Test
    fun multilineAwayReasonFitsOneLineOfText() {
        assertEquals("开会中 回复较慢", treeAwayReason("  开会中\r\n\n回复较慢  "))
    }
}
