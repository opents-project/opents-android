package org.opents.android

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class OpenTsApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val sessionDisconnects = SessionDisconnects(applicationScope, this)
    internal var notificationHub: ConnectionHub? = null
    internal val voiceSessionStatus = MutableStateFlow<VoiceSessionStatus?>(null)

    private val voiceNotificationSettings by lazy { getSharedPreferences("voice_notifications", MODE_PRIVATE) }
    private val callChipEnabled by lazy {
        MutableStateFlow(voiceNotificationSettings.getBoolean("show_call_chip", true))
    }
    internal val showVoiceCallChip: StateFlow<Boolean> get() = callChipEnabled

    internal fun setShowVoiceCallChip(show: Boolean) {
        if (callChipEnabled.value == show) return
        voiceNotificationSettings.edit().putBoolean("show_call_chip", show).apply()
        callChipEnabled.value = show
        voiceService?.onCallChipPreferenceChanged(show)
    }

    internal var voiceActivityResumed = false
    internal val recordAudioAllowed get() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private var voiceService by mutableStateOf<VoiceSessionService?>(null)
    internal val voiceServiceRunning get() = voiceService != null
    private val startup = VoiceServiceStartup()
    internal val showVoiceServiceWarning get() = startup.showWarning
    internal fun dismissVoiceServiceWarning() = startup.dismissWarning()
    private var foregroundMicrophoneOwner: String? = null

    internal fun refreshVoiceNotification() {
        voiceService?.refreshNotification()
    }

    internal fun startVoiceSessionService() {
        if (!voiceServiceRunning) startup.request(::startVoiceService)
    }

    internal suspend fun ensureVoiceService() {
        startup.ensure(
            needed = { voiceActivityResumed && !voiceServiceRunning && voiceSessionStatus.value.needsVoiceService() },
            start = ::startVoiceService,
        )
    }

    private fun startVoiceService() {
        try {
            startForegroundService(Intent(this, VoiceSessionService::class.java))
        } catch (failure: IllegalStateException) {
            android.util.Log.w("OpenTS", "Could not start the voice foreground service.", failure)
        } catch (failure: SecurityException) {
            android.util.Log.w("OpenTS", "Could not start the voice foreground service.", failure)
        }
    }

    internal fun hasForegroundMicrophone(owner: String) = foregroundMicrophoneOwner == owner

    internal fun requestForegroundMicrophone(owner: String) {
        val service = voiceService ?: return
        if (!voiceActivityResumed || !recordAudioAllowed || foregroundMicrophoneOwner == owner) return
        if (service.setForegroundMicrophone(true)) foregroundMicrophoneOwner = owner
    }

    internal fun voiceServiceStarted(service: VoiceSessionService) {
        voiceService = service
        startup.reset()
    }

    internal fun releaseForegroundMicrophone(owner: String) {
        if (foregroundMicrophoneOwner != owner) return
        foregroundMicrophoneOwner = null
        voiceService?.setForegroundMicrophone(false)
    }

    internal fun voiceServiceStopped(service: VoiceSessionService) {
        if (voiceService !== service) return
        voiceService = null
        foregroundMicrophoneOwner = null
    }

    internal fun stopVoiceServiceWhenIdle() {
        startup.reset()
        foregroundMicrophoneOwner?.let(::releaseForegroundMicrophone)
        applicationScope.launch {
            sessionDisconnects.awaitIdle()
            if (sessionDisconnects.isIdle && voiceSessionStatus.value == null) {
                stopService(Intent(this@OpenTsApplication, VoiceSessionService::class.java))
            }
        }
    }

    internal var manualAwayReason by mutableStateOf<String?>(null)
        private set

    internal fun setManualAway(reason: String?) {
        manualAwayReason = reason
    }

    internal val localVoiceMute by lazy {
        val preferences = getSharedPreferences("local_voice_mute", MODE_PRIVATE)
        LocalVoiceMute(
            VoiceMuteIntent(preferences.getBoolean("microphone", false), preferences.getBoolean("output", false)),
            feedback = { key -> RoomSounds.get(this).playEvent(key) },
        ) { intent ->
            if (intent.blocksSending) talkGroups.end()
            if (intent.output) RoomSounds.get(this).stopAll()
            preferences.edit().putBoolean("microphone", intent.microphone).putBoolean("output", intent.output).apply()
        }
    }

    internal val talkGroups by lazy { TalkGroups(this, applicationScope, audioDevice) }

    internal val audioDevice by lazy {
        AndroidAudioDevice(
            getSystemService(AudioManager::class.java),
            getSharedPreferences("audio_devices", MODE_PRIVATE),
            applicationScope,
        )
    }

    internal val awayPreferences by lazy {
        AwayPreferences(getSharedPreferences("away_reasons", MODE_PRIVATE))
    }

    internal val clientDiagnostics by lazy {
        val preferences = getSharedPreferences("client_diagnostics", MODE_PRIVATE)
        val key = "events_v1"
        ClientDiagnostics(preferences.getString(key, null), save = { saved ->
            preferences.edit().apply {
                if (saved == null) remove(key) else putString(key, saved)
            }.apply()
        })
    }

    override fun onCreate() {
        super.onCreate()
        System.loadLibrary("opents_core")
        initializeTls(this)
        applicationScope.launch(Dispatchers.IO) { RoomFileShareCache(cacheDir).cleanExpiredTransfers() }
    }

    private external fun initializeTls(context: Context)
}

// A successful startForegroundService call does not guarantee onStartCommand ran.
internal class VoiceServiceStartup {
    private var pending = false
    var unavailable by mutableStateOf(false)
        private set

    private var dismissed by mutableStateOf(false)
    val showWarning get() = unavailable && !dismissed

    fun dismissWarning() {
        dismissed = true
    }

    fun reset() {
        pending = false
        unavailable = false
        dismissed = false
    }

    fun request(start: () -> Unit) {
        if (pending) return
        pending = true
        start()
    }

    suspend fun ensure(needed: () -> Boolean, start: () -> Unit, waitForCallback: suspend () -> Unit = { delay(1500) }) {
        if (!needed()) return
        request(start)
        waitForCallback()
        if (!needed()) return
        start()
        waitForCallback()
        if (needed()) {
            pending = false
            unavailable = true
        }
    }
}
