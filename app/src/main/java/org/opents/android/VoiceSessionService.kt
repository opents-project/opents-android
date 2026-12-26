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
    private val hangupPrompt = VoiceHangup(this, cleanupScope)
    private var taskRemoval: Job? = null
    private var statusUpdates: Job? = null
    private var foreground = false
    private var microphoneForeground = false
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
        if (intent?.action != null) {
            if (foreground) hangupPrompt.handle(intent, app.notificationHub)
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
                if (next != displayed) {
                    postVoiceNotification(manager, next)
                    displayed = next
                }
            }
        }
        return START_NOT_STICKY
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
        val title = current?.server?.ifBlank { getString(R.string.voice_session) } ?: getString(R.string.voice_session)
        val state = current?.detail(::getString) ?: getString(R.string.voice_session_active)
        val others = connections.size - 1
        val detail = if (others > 0) {
            getString(R.string.voice_session_more_connections, state,
                resources.getQuantityString(R.plurals.voice_session_other_connections, others, others))
        } else state
        val open = Intent(this, MainActivity::class.java).setAction(OPEN_CONNECTION)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        current?.target?.let(open::withVoiceNotificationTarget)
        val target = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, VOICE_SESSION_CHANNEL)
            .setSmallIcon(R.drawable.ic_tree_wave)
            .setContentTitle(title)
            .setContentText(detail)
            .setContentIntent(target)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .apply {
                val call = current.actionableCall()
                if (hangupPrompt.render(this, call, connections)) return@apply
                if (call != null) {
                    if (call.connectedAtMillis > 0) {
                        setWhen(call.connectedAtMillis)
                        setShowWhen(true)
                        setUsesChronometer(true)
                    }
                    val hangup = hangupPrompt.action(call)
                    if (call.hasTalkChannels) {
                        val openTalk = Intent(this@VoiceSessionService, MainActivity::class.java)
                            .setAction(OPEN_TALK)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            .withVoiceNotificationTarget(call.target)
                        val talk = PendingIntent.getActivity(this@VoiceSessionService, 0, openTalk, PendingIntent.FLAG_IMMUTABLE)
                        setStyle(NotificationCompat.DecoratedCustomViewStyle())
                        setCustomBigContentView(voiceExpandedControls(title, detail, call, hangup, talk))
                        return@apply
                    }
                    addAction(voiceMuteAction(call, VoiceMuteControl.MICROPHONE))
                    addAction(voiceMuteAction(call, VoiceMuteControl.OUTPUT))
                    addAction(R.drawable.ic_voice_call_notification, getString(R.string.voice_hangup), hangup)
                }
                val expanded = if (others > 0) {
                    connections.joinToString("\n") { connection ->
                        val server = connection.server.ifBlank { getString(R.string.voice_session) }
                        getString(R.string.voice_session_server_detail, server, connection.detail(::getString))
                    }
                } else detail
                setStyle(NotificationCompat.BigTextStyle().bigText(expanded))
            }
            .build()
    }

    internal companion object {
        const val OPEN_CONNECTION = "org.opents.android.OPEN_VOICE_CONNECTION"
        const val OPEN_TALK = "org.opents.android.OPEN_VOICE_TALK"
        const val CONFIRM_DISCONNECT_CONNECTION = "org.opents.android.CONFIRM_DISCONNECT_VOICE_CONNECTION"
        private const val NOTIFICATION = 30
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

internal fun Intent.withVoiceDisconnectRequest(call: VoiceConnectionStatus): Intent =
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
