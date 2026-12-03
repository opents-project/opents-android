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
import androidx.core.os.bundleOf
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
    private var foreground = false
    private var microphoneForeground = false
    private var liveUpdateDismissed = false
    private val app get() = application as OpenTsApplication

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
        app.voiceServiceStopped(this)
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        cleanupScope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == DISMISS_LIVE_UPDATE) {
            liveUpdateDismissed = true
            if (!foreground) stopSelf(startId)
            return START_NOT_STICKY
        }
        taskRemoval?.cancel()

        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.voice_session), NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
        val status = app.voiceSessionStatus
        var displayed = status.value
        if (foreground) {
            postVoiceNotification(manager, displayed)
        } else if (!setForegroundMicrophone(false)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        app.voiceServiceStarted(this)

        statusUpdates?.cancel()
        statusUpdates = cleanupScope.launch {
            status.collect { next ->
                if (next == null) liveUpdateDismissed = false
                if (next != displayed) {
                    postVoiceNotification(manager, next)
                    displayed = next
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun postVoiceNotification(manager: NotificationManager, status: VoiceSessionStatus?) {
        if (!manager.areNotificationsEnabled()) return
        try {
            manager.notify(NOTIFICATION, connectionNotification(status))
        } catch (_: SecurityException) {
            // The permission can change between checking it and posting.
        }
    }

    internal fun setForegroundMicrophone(enabled: Boolean): Boolean {
        if (foreground && microphoneForeground == enabled) return true
        val notification = connectionNotification(app.voiceSessionStatus.value)
        return try {
            when {
                Build.VERSION.SDK_INT >= 30 -> {
                    val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                        if (enabled) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
                    startForeground(NOTIFICATION, notification, types)
                }
                Build.VERSION.SDK_INT >= 29 ->
                    startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                else -> startForeground(NOTIFICATION, notification)
            }
            foreground = true
            microphoneForeground = enabled
            true
        } catch (failure: SecurityException) {
            android.util.Log.w("OpenTS", "Could not change the voice foreground service type.", failure)
            false
        } catch (failure: IllegalStateException) {
            android.util.Log.w("OpenTS", "Could not change the voice foreground service type.", failure)
            false
        }
    }

    private fun connectionNotification(status: VoiceSessionStatus?): Notification {
        val connections = status?.connections.orEmpty()
        val current = status.notificationConnection()
        val promoted = !liveUpdateDismissed && current.canRequestLiveUpdate(Build.VERSION.SDK_INT)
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
                    val lines = (listOfNotNull(current) + connections.filterNot { it == current }).map { connection ->
                        val server = connection.server.ifBlank { getString(R.string.voice_session) }
                        getString(R.string.voice_session_server_detail, server, connectionDetail(connection))
                    }
                    setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
                }
                if (promoted) {
                    // AndroidX Core 1.16 does not expose the API 36.1 setter.
                    // The public framework extra is the equivalent request.
                    addExtras(bundleOf(REQUEST_PROMOTED_ONGOING to true))
                    setShowWhen(false)
                    setDeleteIntent(PendingIntent.getService(this@VoiceSessionService, 0,
                        Intent(this@VoiceSessionService, VoiceSessionService::class.java).setAction(DISMISS_LIVE_UPDATE),
                        PendingIntent.FLAG_IMMUTABLE))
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
        private const val REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        private const val DISMISS_LIVE_UPDATE = "org.opents.android.DISMISS_VOICE_LIVE_UPDATE"
    }
}
