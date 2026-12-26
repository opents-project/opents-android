package org.opents.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.os.bundleOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal const val VOICE_SESSION_CHANNEL = "voice_session"

internal fun NotificationManager.registerVoiceSessionChannel(name: String) {
    createNotificationChannel(
        NotificationChannel(VOICE_SESSION_CHANNEL, name, NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        },
    )
}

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
        if (intent?.action != null) {
            // A notification from an older build may still hold a service action.
            if (!foreground) stopSelf(startId)
            return START_NOT_STICKY
        }
        taskRemoval?.cancel()

        val manager = getSystemService(NotificationManager::class.java)
        manager.registerVoiceSessionChannel(getString(R.string.voice_session))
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

    internal fun onCallChipPreferenceChanged(enabled: Boolean) {
        if (enabled) liveUpdateDismissed = false
        refreshNotification()
    }

    internal fun refreshNotification() {
        val status = app.voiceSessionStatus.value ?: return
        postVoiceNotification(getSystemService(NotificationManager::class.java), status)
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
        val ongoingCall = current?.takeIf {
            it.canUseOngoingCall(Build.VERSION.SDK_INT, app.showVoiceCallChip.value, liveUpdateDismissed)
        }
        val promoted = ongoingCall != null && Build.VERSION.SDK_INT >= 36
        val title = current?.server?.ifBlank { getString(R.string.voice_session) } ?: getString(R.string.voice_session)
        val detail = current?.let(::connectionDetail) ?: getString(R.string.voice_session_active)
        val others = connections.size - 1
        val open = Intent(this, MainActivity::class.java).setAction(OPEN_CONNECTION)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        current?.target?.let(open::withVoiceNotificationTarget)
        val target = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, VOICE_SESSION_CHANNEL)
            .setSmallIcon(if (ongoingCall == null) R.drawable.ic_tree_wave else R.drawable.ic_voice_call_notification)
            .setContentTitle(title)
            .setContentText(if (others > 0) {
                getString(R.string.voice_session_more_connections, detail,
                    resources.getQuantityString(R.plurals.voice_session_other_connections, others, others))
            } else detail)
            .setContentIntent(target)
            .setCategory(if (ongoingCall == null) NotificationCompat.CATEGORY_SERVICE else NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .apply {
                if (current != null && current.offersOpenTalk()) {
                    val openTalk = Intent(this@VoiceSessionService, MainActivity::class.java)
                        .setAction(OPEN_TALK)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .withVoiceNotificationTarget(current.target)
                    addAction(R.drawable.ic_voice_call_notification, getString(R.string.voice_session_open_talk),
                        PendingIntent.getActivity(this@VoiceSessionService, 0, openTalk, PendingIntent.FLAG_IMMUTABLE))
                }
                if (ongoingCall != null) {
                    val disconnect = Intent(this@VoiceSessionService, MainActivity::class.java)
                        .setAction(CONFIRM_DISCONNECT_CONNECTION)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .withVoiceDisconnectRequest(ongoingCall)
                    val hangup = PendingIntent.getActivity(this@VoiceSessionService, 0, disconnect, PendingIntent.FLAG_IMMUTABLE)
                    val participant = Person.Builder().setName(title).build()
                    setStyle(NotificationCompat.CallStyle.forOngoingCall(participant, hangup))
                    setWhen(ongoingCall.connectedAtMillis)
                    setShowWhen(true)
                    setUsesChronometer(true)
                    setDeleteIntent(PendingIntent.getService(this@VoiceSessionService, 0,
                        Intent(this@VoiceSessionService, VoiceSessionService::class.java).setAction(DISMISS_LIVE_UPDATE),
                        PendingIntent.FLAG_IMMUTABLE))
                } else if (others > 0) {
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
                }
            }
            .build()
    }

    private fun connectionDetail(connection: VoiceConnectionStatus): String = when {
        connection.reconnecting -> getString(R.string.reconnecting)
        !connection.connected -> getString(R.string.connecting)
        !connection.room.isNullOrBlank() -> connection.room
        else -> getString(R.string.voice_session_active)
    }

    internal companion object {
        const val OPEN_CONNECTION = "org.opents.android.OPEN_VOICE_CONNECTION"
        const val OPEN_TALK = "org.opents.android.OPEN_VOICE_TALK"
        const val CONFIRM_DISCONNECT_CONNECTION = "org.opents.android.CONFIRM_DISCONNECT_VOICE_CONNECTION"
        private const val NOTIFICATION = 30
        private const val REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        private const val DISMISS_LIVE_UPDATE = "org.opents.android.DISMISS_VOICE_LIVE_UPDATE"
    }
}

private const val CONNECTION_TAB = "voice_connection_tab"

private fun Intent.withVoiceNotificationTarget(target: VoiceNotificationTarget): Intent =
    setData(Uri.fromParts("opents-voice", target.connectionToken, null))
        .putExtra(CONNECTION_TAB, target.tabId)

internal fun Intent.voiceNotificationTarget(): VoiceNotificationTarget? {
    val token = data?.takeIf { it.scheme == "opents-voice" }?.schemeSpecificPart ?: return null
    val tabId = getLongExtra(CONNECTION_TAB, 0)
    return if (tabId > 0 && token.isNotBlank()) VoiceNotificationTarget(tabId, token) else null
}

private const val VOICE_DISCONNECT_SCHEME = "opents-voice-disconnect"

private fun Intent.withVoiceDisconnectRequest(call: VoiceConnectionStatus): Intent =
    setData(Uri.Builder().scheme(VOICE_DISCONNECT_SCHEME).authority(call.target.connectionToken)
        .appendPath(call.audioGeneration.toString()).build())
        .putExtra(CONNECTION_TAB, call.target.tabId)

internal fun Intent.voiceDisconnectRequest(): VoiceDisconnectRequest? {
    val uri = data?.takeIf { it.scheme == VOICE_DISCONNECT_SCHEME } ?: return null
    val token = uri.authority?.takeIf(String::isNotBlank) ?: return null
    val generation = uri.pathSegments.singleOrNull()?.toULongOrNull() ?: return null
    val tabId = getLongExtra(CONNECTION_TAB, 0).takeIf { it > 0 } ?: return null
    return VoiceDisconnectRequest(VoiceNotificationTarget(tabId, token), generation)
}
