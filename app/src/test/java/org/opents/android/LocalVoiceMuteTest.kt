package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalVoiceMuteTest {
    @Test
    fun playbackPauseAndExplicitMuteStayDistinctOnTheToolbarAndNotification() {
        val local = LocalVoiceMute(VoiceMuteIntent()) {}
        val mic = VoiceMuteControl.MICROPHONE
        assertEquals(R.drawable.ic_tree_mic, local.intent.microphoneIcon)
        local.toggleOutput()
        assertTrue(local.intent.pausedByPlayback)
        assertEquals(R.drawable.ic_voice_mic_paused, local.intent.microphoneIcon)
        assertEquals(local.intent.microphoneIcon, mic.icon(local.intent))
        assertEquals(R.string.voice_mute_mic_action, mic.label(local.intent))
        assertEquals(R.string.voice_output_paused, local.intent.blockedNotice)
        local.setMicrophoneMuted(true)
        local.setMicrophoneMuted(true)
        assertFalse(local.intent.pausedByPlayback)
        assertEquals(R.drawable.ic_tree_mic_off, mic.icon(local.intent))
        assertEquals(R.string.voice_unmute_only_action, mic.label(local.intent))
        assertEquals(R.string.voice_both_muted, local.intent.blockedNotice)
        assertEquals(R.string.voice_both_muted, talkBlockedNotice(false, true, true))
        local.toggleOutput()
        assertEquals(VoiceMuteIntent(microphone = true), local.intent)
        assertEquals(R.string.talk_microphone_muted, local.intent.blockedNotice)
        assertEquals(R.drawable.ic_tree_mic_off, mic.icon(local.intent))
    }

    @Test
    fun unmutingFromTheNotificationNeverRestoresPlayback() {
        val target = VoiceNotificationTarget(1, "current")
        val local = LocalVoiceMute(VoiceMuteIntent(microphone = true, output = true)) {}
        VoiceMuteRequest(target, 3u, local.revision, mute = false).applyTo(target, 3u, local)
        assertEquals(VoiceMuteIntent(output = true), local.intent)
        assertTrue(local.intent.blocksSending)
        assertTrue(local.intent.pausedByPlayback)
        assertEquals(R.string.voice_output_paused, local.intent.blockedNotice)
    }


    @Test
    fun restoreActionsNeedOnlyTheCurrentSessionGenerationAndRevision() {
        val target = VoiceNotificationTarget(1, "current")
        for (control in VoiceMuteControl.entries) {
            val local = LocalVoiceMute(VoiceMuteIntent(microphone = true, output = true)) {}
            val restore = VoiceMuteRequest(target, 8u, local.revision, mute = false, control = control)
            restore.applyTo(target.copy(connectionToken = "old"), 8u, local)
            restore.applyTo(target.copy(tabId = 2), 8u, local)
            restore.applyTo(target, null, local)
            restore.applyTo(target, 9u, local)
            assertTrue(control.muted(local.intent))
            restore.applyTo(target, 8u, local)
            assertFalse(control.muted(local.intent))
            restore.copy(mute = true, revision = local.revision).applyTo(target, 8u, local)
            restore.applyTo(target, 8u, local)
            assertTrue(control.muted(local.intent))
        }
    }

    @Test
    fun notificationPlaybackMuteBlocksSendingAndPreservesMicrophoneChoice() {
        val target = VoiceNotificationTarget(1, "token")
        val local = LocalVoiceMute(VoiceMuteIntent()) {}
        val mute = VoiceMuteRequest(target, 8u, local.revision, true, VoiceMuteControl.OUTPUT)
        mute.applyTo(target, 8u, local)
        assertTrue(local.intent.blocksSending)
        assertEquals(VoiceMuteIntent(output = true), local.intent)
        val restore = mute.copy(mute = false, revision = local.revision)
        local.toggleMicrophone()
        restore.applyTo(target, 8u, local)
        assertTrue(local.intent.output)
        restore.copy(revision = local.revision).applyTo(target, 8u, local)
        assertEquals(VoiceMuteIntent(microphone = true), local.intent)
        assertTrue(local.intent.blocksSending)
    }


    @Test
    fun notificationMuteRequiresCurrentSessionAndNeverReversesOnRepeat() {
        val target = VoiceNotificationTarget(7, "one")
        val local = LocalVoiceMute(VoiceMuteIntent()) {}
        val close = VoiceMuteRequest(target, 3u, local.revision, true)
        close.applyTo(target.copy(tabId = 8), 3u, local)
        close.applyTo(target.copy(connectionToken = "new"), 3u, local)
        close.applyTo(target, 4u, local)
        close.applyTo(target, null, local)
        assertFalse(local.intent.microphone)
        close.applyTo(target, 3u, local)
        close.applyTo(target, 3u, local)
        assertTrue(local.intent.microphone)
        val open = close.copy(mute = false, revision = local.revision)
        open.applyTo(target, 3u, local)
        assertFalse(local.intent.microphone)
        local.toggleMicrophone()
        open.applyTo(target, 3u, local)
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
