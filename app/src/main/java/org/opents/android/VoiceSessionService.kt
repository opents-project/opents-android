package org.opents.android

import android.app.Notification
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
    private var statusUpdates: Job? = null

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
            NotificationChannel(CHANNEL, getString(R.string.voice_session), NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
        val status = (application as OpenTsApplication).voiceSessionStatus
        var displayed = status.value
        val notification = connectionNotification(displayed)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION, notification)
        }

        statusUpdates?.cancel()
        statusUpdates = cleanupScope.launch {
            status.collect { next ->
                if (next != null && next != displayed && manager.areNotificationsEnabled()) {
                    try {
                        manager.notify(NOTIFICATION, connectionNotification(next))
                        displayed = next
                    } catch (_: SecurityException) {
                        // The permission can change between checking it and posting.
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun connectionNotification(status: VoiceSessionStatus?): Notification {
        val connections = status?.connections.orEmpty()
        val current = connections.firstOrNull()
        val title = current?.server?.ifBlank { getString(R.string.voice_session) } ?: getString(R.string.voice_session)
        val detail = current?.let(::connectionDetail) ?: getString(R.string.voice_session_active)
        val others = connections.size - 1
        val open = Intent(this, MainActivity::class.java).setAction(OPEN_CONNECTION)
            .putExtra(CONNECTION_TAB, current?.tabId ?: 0L)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val target = PendingIntent.getActivity(this, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tree_wave)
            .setContentTitle(title)
            .setContentText(if (others > 0) {
                getString(R.string.voice_session_more_connections, detail,
                    resources.getQuantityString(R.plurals.voice_session_other_connections, others, others))
            } else detail)
            .setContentIntent(target)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .apply {
                if (others > 0) {
                    val expanded = NotificationCompat.InboxStyle()
                    connections.forEach { connection ->
                        val server = connection.server.ifBlank { getString(R.string.voice_session) }
                        expanded.addLine(getString(R.string.voice_session_server_detail, server, connectionDetail(connection)))
                    }
                    setStyle(expanded)
                }
            }
            .build()
    }

    private fun connectionDetail(connection: VoiceConnectionStatus): String = when {
        connection.reconnecting -> getString(R.string.reconnecting)
        !connection.connected -> getString(R.string.connecting)
        !connection.channel.isNullOrBlank() -> connection.channel
        else -> getString(R.string.voice_session_active)
    }

    internal companion object {
        const val OPEN_CONNECTION = "org.opents.android.OPEN_VOICE_CONNECTION"
        const val CONNECTION_TAB = "voice_connection_tab"
        private const val CHANNEL = "voice_session"
        private const val NOTIFICATION = 30
    }
}
