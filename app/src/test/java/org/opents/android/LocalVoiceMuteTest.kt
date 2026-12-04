package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalVoiceMuteTest {
    @Test
    fun currentAndFutureConnectionsReceiveTheSameLocalIntent() {
        val persisted = mutableListOf<VoiceMuteIntent>()
        val local = LocalVoiceMute(VoiceMuteIntent()) { persisted += it }
        val foreground = mutableListOf<VoiceMuteIntent>()
        val background = mutableListOf<VoiceMuteIntent>()
        val onForeground: (VoiceMuteIntent) -> Unit = { foreground.add(it) }
        val onBackground: (VoiceMuteIntent) -> Unit = { background.add(it) }
        local.add(onForeground)
        local.add(onBackground)

        local.toggleMicrophone()
        assertEquals(VoiceMuteIntent(microphone = true), foreground.last())
        assertEquals(foreground, background)
        assertTrue(local.intent.blocksSending)

        local.toggleOutput()
        local.toggleMicrophone()
        assertEquals(VoiceMuteIntent(output = true), foreground.last())
        assertEquals(foreground, background)
        assertTrue(local.intent.blocksSending)

        local.remove(onBackground)
        val future = mutableListOf<VoiceMuteIntent>()
        local.add { future += it }
        assertEquals(listOf(VoiceMuteIntent(output = true)), future)
        local.toggleOutput()
        assertEquals(VoiceMuteIntent(), future.last())
        assertEquals(VoiceMuteIntent(), foreground.last())
        assertEquals(VoiceMuteIntent(output = true), background.last())
        assertEquals(foreground.drop(1), persisted)
        assertFalse(local.intent.blocksSending)
    }

    @Test
    fun savedMutesAreAppliedBeforeNewConnectionPlayback() {
        val persisted = VoiceMuteIntent(microphone = true, output = true)
        val local = LocalVoiceMute(persisted) { error("Attaching must not save again") }
        local.add { assertEquals(persisted, it) }
        assertTrue(local.intent.blocksSending)
    }
}
