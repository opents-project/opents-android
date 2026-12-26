package org.opents.android

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat

internal enum class VoiceMuteControl(val action: String, val muteLabel: Int, val restoreLabel: Int) {
    MICROPHONE("org.opents.android.SET_VOICE_MUTE", R.string.voice_mute_mic_action, R.string.voice_unmute_mic_action),
    OUTPUT("org.opents.android.SET_OUTPUT_MUTE", R.string.voice_mute_output_action, R.string.voice_restore_output_action);

    fun icon(intent: VoiceMuteIntent) = when (this) {
        MICROPHONE -> intent.microphoneIcon
        OUTPUT -> if (intent.output) R.drawable.ic_voice_output_off else R.drawable.ic_voice_output
    }

    fun label(intent: VoiceMuteIntent) = when {
        this == MICROPHONE && intent.microphone && intent.output -> R.string.voice_unmute_only_action
        muted(intent) -> restoreLabel
        else -> muteLabel
    }

    fun muted(intent: VoiceMuteIntent) = when (this) {
        MICROPHONE -> intent.microphone
        OUTPUT -> intent.output
    }
}

private const val MUTE_SCHEME = "opents-voice-mute"

internal data class VoiceMuteRequest(
    val target: VoiceNotificationTarget, val generation: ULong, val revision: Long, val mute: Boolean,
    val control: VoiceMuteControl = VoiceMuteControl.MICROPHONE,
) {
    fun applyTo(selected: VoiceNotificationTarget, liveGeneration: ULong?, local: LocalVoiceMute, locked: Boolean) {
        if (selected != target || liveGeneration != generation || local.revision != revision) return
        if (!mute && locked) return
        if (mute == control.muted(local.intent)) return
        when (control) {
            VoiceMuteControl.MICROPHONE -> local.setMicrophoneMuted(mute)
            VoiceMuteControl.OUTPUT -> local.toggleOutput()
        }
    }
}

internal fun Context.voiceMuteAction(call: VoiceConnectionStatus, control: VoiceMuteControl): NotificationCompat.Action {
    val mute = !control.muted(call.mute)
    // PendingIntent identity includes the requested state as well as the exact session.
    val uri = Uri.Builder().scheme(MUTE_SCHEME).authority(call.target.connectionToken)
        .appendPath(call.target.tabId.toString()).appendPath(call.audioGeneration.toString())
        .appendPath(call.muteRevision.toString()).appendPath(mute.toString()).build()
    val intent = Intent(this, VoiceMuteReceiver::class.java).setAction(control.action).setData(uri)
    val pending = PendingIntent.getBroadcast(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    return NotificationCompat.Action.Builder(
        control.icon(call.mute), getString(control.label(call.mute)), pending,
    ).setAuthenticationRequired(!mute).build()
}

class VoiceMuteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val control = VoiceMuteControl.entries.firstOrNull { it.action == intent.action } ?: return
        val uri = intent.data?.takeIf { it.scheme == MUTE_SCHEME } ?: return
        val token = uri.authority?.takeIf(String::isNotBlank) ?: return
        val parts = uri.pathSegments.takeIf { it.size == 4 } ?: return
        val request = VoiceMuteRequest(
            VoiceNotificationTarget(parts[0].toLongOrNull() ?: return, token),
            parts[1].toULongOrNull() ?: return, parts[2].toLongOrNull() ?: return,
            parts[3].toBooleanStrictOrNull() ?: return, control,
        )
        val app = context.applicationContext as OpenTsApplication
        if (!app.voiceServiceRunning) return
        if (control == VoiceMuteControl.OUTPUT && app.talkGroups.groups.hasTalkTargets()) return
        val tab = app.notificationHub?.selected ?: return
        request.applyTo(
            VoiceNotificationTarget(tab.id, tab.model.notificationConnection),
            tab.model.currentTalkSnapshot()?.audioGeneration, app.localVoiceMute,
            context.getSystemService(KeyguardManager::class.java).isDeviceLocked,
        )
    }
}
