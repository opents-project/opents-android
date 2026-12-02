package org.opents.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class VoiceSessionService : Service() {
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var taskRemoval: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (taskRemoval?.isActive == true) return
        val requests = (application as OpenTsApplication).sessionDisconnects.disconnectAll()
        taskRemoval = cleanupScope.launch {
            withTimeoutOrNull(3_000) { requests.joinAll() }
            stopSelf()
        }
    }

    override fun onDestroy() {
        cleanupScope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        taskRemoval?.cancel()

        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.voice_session), NotificationManager.IMPORTANCE_LOW),
        )
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val target = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE)
        val status = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle(getString(R.string.voice_session))
            .setContentText(getString(R.string.voice_session_active))
            .setContentIntent(target)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION, status, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION, status)
        }
        return START_NOT_STICKY
    }

    private companion object {
        const val CHANNEL = "voice_session"
        const val NOTIFICATION = 30
    }
}
