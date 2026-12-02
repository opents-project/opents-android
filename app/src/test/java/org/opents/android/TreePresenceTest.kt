package org.opents.android

import org.junit.Assert.assertEquals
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
}
