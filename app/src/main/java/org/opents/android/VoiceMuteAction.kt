package org.opents.android

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat

private const val MUTE_ACTION = "org.opents.android.SET_VOICE_MUTE"
private const val MUTE_SCHEME = "opents-voice-mute"

internal data class VoiceMuteRequest(
    val target: VoiceNotificationTarget, val generation: ULong, val revision: Long, val mute: Boolean,
) {
    fun applyTo(selected: VoiceNotificationTarget, liveGeneration: ULong?, local: LocalVoiceMute, locked: Boolean) {
        if (selected != target || liveGeneration != generation || local.revision != revision) return
        if (!mute && locked) return
        if (mute != local.intent.microphone) local.toggleMicrophone()
    }
}

internal fun Context.voiceMuteAction(call: VoiceConnectionStatus): NotificationCompat.Action {
    val mute = !call.mute.microphone
    // PendingIntent identity includes the requested state as well as the exact session.
    val uri = Uri.Builder().scheme(MUTE_SCHEME).authority(call.target.connectionToken)
        .appendPath(call.target.tabId.toString()).appendPath(call.audioGeneration.toString())
        .appendPath(call.muteRevision.toString()).appendPath(mute.toString()).build()
    val intent = Intent(this, VoiceMuteReceiver::class.java).setAction(MUTE_ACTION).setData(uri)
    val pending = PendingIntent.getBroadcast(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    return NotificationCompat.Action.Builder(
        if (mute) R.drawable.ic_tree_mic_off else R.drawable.ic_tree_mic,
        getString(if (mute) R.string.voice_mute_mic_action else R.string.voice_unmute_mic_action), pending,
    ).setAuthenticationRequired(!mute).build()
}

class VoiceMuteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MUTE_ACTION) return
        val uri = intent.data?.takeIf { it.scheme == MUTE_SCHEME } ?: return
        val token = uri.authority?.takeIf(String::isNotBlank) ?: return
        val parts = uri.pathSegments.takeIf { it.size == 4 } ?: return
        val request = VoiceMuteRequest(
            VoiceNotificationTarget(parts[0].toLongOrNull() ?: return, token),
            parts[1].toULongOrNull() ?: return, parts[2].toLongOrNull() ?: return,
            parts[3].toBooleanStrictOrNull() ?: return,
        )
        val app = context.applicationContext as OpenTsApplication
        if (!app.voiceServiceRunning) return
        val tab = app.notificationHub?.selected ?: return
        request.applyTo(
            VoiceNotificationTarget(tab.id, tab.model.notificationConnection),
            tab.model.currentTalkSnapshot()?.audioGeneration, app.localVoiceMute,
            context.getSystemService(KeyguardManager::class.java).isDeviceLocked,
        )
    }
}
