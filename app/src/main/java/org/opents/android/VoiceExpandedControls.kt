package org.opents.android

import android.app.PendingIntent
import android.content.Context
import android.widget.RemoteViews

// A fourth action can be dropped from the system action row. Keep audio controls
// together and separate Talk and Hang up, including at larger font scales.
internal fun Context.voiceExpandedControls(
    title: String,
    detail: String,
    call: VoiceConnectionStatus,
    hangup: PendingIntent,
    openTalk: PendingIntent,
): RemoteViews = RemoteViews(packageName, R.layout.voice_notification_controls).apply {
    setTextViewText(R.id.voice_notification_title, title)
    setTextViewText(R.id.voice_notification_detail, detail)
    fun bind(id: Int, control: VoiceMuteControl) {
        val action = voiceMuteAction(call, control)
        setTextViewText(id, action.title)
        setOnClickPendingIntent(id, action.actionIntent)
    }
    bind(R.id.voice_notification_mic, VoiceMuteControl.MICROPHONE)
    bind(R.id.voice_notification_output, VoiceMuteControl.OUTPUT)
    setOnClickPendingIntent(R.id.voice_notification_talk, openTalk)
    setOnClickPendingIntent(R.id.voice_notification_hangup, hangup)
}
