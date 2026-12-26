package org.opents.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

internal data class VoiceNotificationTarget(val tabId: Long, val connectionToken: String)

internal data class VoiceDisconnectRequest(val target: VoiceNotificationTarget, val audioGeneration: ULong) {
    fun matches(connection: VoiceNotificationTarget, currentGeneration: ULong, ready: Boolean): Boolean =
        ready && target == connection && audioGeneration == currentGeneration
}

internal data class VoiceDisconnectConfirmation(
    val request: VoiceDisconnectRequest,
    val server: String,
    val duplicateServer: Boolean,
    val connectionNumber: Int,
    val nickname: String?,
    val room: String?,
    val otherConnectedCount: Int,
)

internal fun hasVoiceServerCollision(
    serverKey: String?, serverName: String, otherServers: List<Pair<String?, String>>,
): Boolean = otherServers.any { (key, name) ->
    (serverKey != null && serverKey == key) || (serverName.isNotBlank() && serverName == name)
}

internal data class VoiceConnectionStatus(
    val target: VoiceNotificationTarget,
    val server: String,
    val room: String?,
    val reconnecting: Boolean,
    val connected: Boolean,
    val connectedAtMillis: Long,
    val hasTalkChannels: Boolean = false,
    val audioGeneration: ULong = 0u,
    val voiceLabel: Int? = null,
    val mute: VoiceMuteIntent = VoiceMuteIntent(),
    val muteRevision: Long = 0L,
)

// Observe availability and configured mode, never levels, packet counters or speech activity.
internal fun voiceStatusLabel(
    room: uniffi.opents_core.Room?, mode: TransmissionMode, mute: VoiceMuteIntent,
    away: Boolean, playback: Boolean, input: Boolean, paused: Boolean,
): Int = when {
    mute.microphone -> R.string.talk_microphone_muted
    mute.output -> R.string.voice_output_muted_short
    away -> R.string.tree_away
    room == null -> R.string.voice_no_room
    !room.audioSupported -> R.string.unsupported_codec
    !room.mayTransmit() -> R.string.voice_talk_power_short
    !playback -> R.string.voice_output_unavailable_short
    !input || room.memberDetails.none { it.isSelf } -> R.string.voice_listen_only
    paused -> R.string.talk_room_paused
    mode == TransmissionMode.PUSH_TO_TALK -> R.string.voice_push_to_talk
    else -> mode.label
}

internal fun VoiceConnectionStatus.detail(text: (Int) -> String): String {
    val name = room?.takeIf(String::isNotBlank)
    if (reconnecting) return listOfNotNull(text(R.string.voice_reconnecting), name).joinToString(" · ")
    if (!connected) return text(R.string.connecting)
    return listOfNotNull(name, voiceLabel?.let(text)).joinToString(" · ").ifBlank { text(R.string.voice_session_active) }
}

internal data class VoiceSessionStatus(val connections: List<VoiceConnectionStatus>)

internal fun VoiceSessionStatus?.notificationConnection(): VoiceConnectionStatus? =
    this?.connections?.firstOrNull()

internal fun VoiceConnectionStatus?.canUseOngoingCall(apiLevel: Int, enabled: Boolean, dismissed: Boolean = false): Boolean =
    enabled && !dismissed && apiLevel >= 31 && this?.connected == true && !reconnecting && connectedAtMillis > 0

// A talk preset can address a different server from the one on the notification.
internal fun List<TalkGroup>.hasTalkTargets(): Boolean = any { it.targets.isNotEmpty() }

internal fun VoiceConnectionStatus?.offersOpenTalk(): Boolean =
    this?.connected == true && !reconnecting && hasTalkChannels

internal fun VoiceSessionStatus?.needsVoiceService(): Boolean =
    this?.connections?.any { it.connected || it.reconnecting } == true

@Composable
internal fun VoiceSessionNotifications(hub: ConnectionHub) {
    val app = LocalContext.current.applicationContext as OpenTsApplication
    val activity = LocalActivity.current
    val notifications = remember(app) { ClientNotifications(app) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var systemAllowed by remember(notifications) { mutableStateOf(notifications.systemAllowsNotifications()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && !systemAllowed) app.refreshVoiceNotification()
        systemAllowed = notifications.systemAllowsNotifications()
    }

    DisposableEffect(hub, app) {
        app.notificationHub = hub
        onDispose { if (app.notificationHub === hub) app.notificationHub = null }
    }

    LaunchedEffect(hub, app) {
        snapshotFlow { hub.voiceSessionStatus() }.collect { status ->
            val firstActive = status != null && app.voiceSessionStatus.value == null
            app.voiceSessionStatus.value = status
            if (firstActive) app.startVoiceSessionService()
            if (status == null) app.stopVoiceServiceWhenIdle()
        }
    }

    val status by app.voiceSessionStatus.collectAsState()
    val needsService = status.needsVoiceService()
    LaunchedEffect(app, needsService, lifecycle, app.voiceServiceRunning) {
        if (!needsService || lifecycle != Lifecycle.State.RESUMED) return@LaunchedEffect
        // Re-check actual capture after asynchronous startup instead of retaining a stale owner.
        if (app.voiceServiceRunning) hub.selected.model.resumeForegroundVoice()
        else app.ensureVoiceService()
    }

    val connected = status?.connections?.any { it.connected } == true
    LaunchedEffect(connected, lifecycle, activity) {
        if (lifecycle != Lifecycle.State.RESUMED) return@LaunchedEffect
        val nowAllowed = notifications.systemAllowsNotifications()
        if (nowAllowed && !systemAllowed) app.refreshVoiceNotification()
        systemAllowed = nowAllowed
        if (!connected || activity == null || Build.VERSION.SDK_INT < 33 ||
            notifications.notificationPermissionRequested) return@LaunchedEffect
        if (activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            notifications.notificationPermissionRequested = true
            return@LaunchedEffect
        }
        // A refusal on an older version may already be known to Android.
        val deniedPreviously = activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        notifications.notificationPermissionRequested = true
        if (!deniedPreviously) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
