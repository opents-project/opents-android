package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalVoiceMuteTest {
    @Test
    fun notificationPlaybackMuteBlocksSendingAndPreservesMicrophoneChoice() {
        val target = VoiceNotificationTarget(1, "token")
        val local = LocalVoiceMute(VoiceMuteIntent()) {}
        val mute = VoiceMuteRequest(target, 8u, local.revision, true, VoiceMuteControl.OUTPUT)
        mute.applyTo(target, 8u, local, true)
        assertTrue(local.intent.blocksSending)
        assertEquals(VoiceMuteIntent(output = true), local.intent)
        val restore = mute.copy(mute = false, revision = local.revision)
        restore.applyTo(target, 8u, local, true)
        assertTrue(local.intent.output)
        local.toggleMicrophone()
        restore.applyTo(target, 8u, local, false)
        assertTrue(local.intent.output)
        restore.copy(revision = local.revision).applyTo(target, 8u, local, false)
        assertEquals(VoiceMuteIntent(microphone = true), local.intent)
        assertTrue(local.intent.blocksSending)
    }


    @Test
    fun notificationMuteRequiresCurrentSessionAndNeverReversesOnRepeat() {
        val target = VoiceNotificationTarget(7, "one")
        val local = LocalVoiceMute(VoiceMuteIntent()) {}
        val close = VoiceMuteRequest(target, 3u, local.revision, true)
        close.applyTo(target.copy(tabId = 8), 3u, local, false)
        close.applyTo(target.copy(connectionToken = "new"), 3u, local, false)
        close.applyTo(target, 4u, local, false)
        close.applyTo(target, null, local, false)
        assertFalse(local.intent.microphone)
        close.applyTo(target, 3u, local, true)
        close.applyTo(target, 3u, local, true)
        assertTrue(local.intent.microphone)
        val open = close.copy(mute = false, revision = local.revision)
        open.applyTo(target, 3u, local, true)
        assertTrue(local.intent.microphone)
        open.applyTo(target, 3u, local, false)
        assertFalse(local.intent.microphone)
        local.toggleMicrophone()
        open.applyTo(target, 3u, local, false)
        assertTrue(local.intent.microphone)
    }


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
