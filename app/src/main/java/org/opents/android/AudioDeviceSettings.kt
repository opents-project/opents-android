package org.opents.android

import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class AudioInputMode { SYSTEM_CALL, STANDARD }

internal data class AudioRouteOption(val key: String, val label: String, val type: Int)
internal data class AudioDeviceRoutes(
    val inputs: List<AudioRouteOption> = emptyList(),
    val communicationDevices: List<AudioRouteOption> = emptyList(),
    val communicationDevice: AudioRouteOption? = null,
)

internal class AndroidAudioDevice(
    private val manager: AudioManager,
    private val preferences: SharedPreferences,
    scope: CoroutineScope,
) {
    private var savedInputMode by mutableStateOf(
        AudioInputMode.entries.firstOrNull { it.name == preferences.getString("input_mode", null) }
            ?: AudioInputMode.SYSTEM_CALL,
    )
    val inputMode get() = savedInputMode
    private var savedAutomaticGain by mutableStateOf(preferences.getBoolean("automatic_gain", true))
    val automaticGain get() = savedAutomaticGain
    private var savedPlaybackVolume by mutableStateOf(preferences.getFloat("playback_volume", 1f))
    val playbackVolume get() = savedPlaybackVolume
    private var savedReduceOtherApps by mutableStateOf(preferences.getBoolean("reduce_other_apps", false))
    val reduceOtherApps get() = savedReduceOtherApps
    private var savedAdaptiveDucking by mutableStateOf(preferences.getBoolean("adaptive_ducking", false))
    val adaptiveDucking get() = savedAdaptiveDucking
    var preferredInputKey by mutableStateOf(preferences.getString("preferred_input", null))
        private set
    var communicationDeviceKey by mutableStateOf(preferences.getString("communication_device", null))
        private set
    var routes by mutableStateOf(AudioDeviceRoutes())
        private set
    var inputDevicesRevision by mutableStateOf(0)
        private set
    var speakerRequested by mutableStateOf(false)
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private var previousMode = AudioManager.MODE_NORMAL
    private var sessionUsers = 0
    private var focusRequest: AudioFocusRequest? = null
    @Volatile private var listenForSpeech = false
    private val speech = SpeechDuckingWindow()
    private val checkFocus = Runnable { updateFocus() }
    private var focusAttempted = false
    private var selectedDeviceId: Int? = null
    private var previousSpeakerRoute: Boolean? = null

    val communication = CommunicationAudioUse(
        firstUser = {
            previousMode = manager.mode
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            applyCommunicationRoute(speakerRequested, communicationDeviceKey)
            refreshRoutes()
        },
        lastUser = {
            applyCommunicationRoute(false, null)
            speakerRequested = false
            if (manager.mode == AudioManager.MODE_IN_COMMUNICATION) manager.mode = previousMode
            refreshRoutes()
        },
    )

    val outputRoute = StreamRoute()
    val playback = SharedPlayback(scope) { mixer ->
        communication.playback { withContext(Dispatchers.IO) { playMixed(mixer) } }
    }

    init {
        refreshRoutes()
        manager.registerAudioDeviceCallback(
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) =
                    deviceListChanged(addedDevices)

                override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) =
                    deviceListChanged(removedDevices)
            },
            mainHandler,
        )
        if (Build.VERSION.SDK_INT >= 31) {
            manager.addOnCommunicationDeviceChangedListener({ mainHandler.post(it) }) {
                refreshRoutes()
            }
        }
    }

    private fun deviceListChanged(devices: Array<AudioDeviceInfo>) {
        if (devices.any { it.isSource }) inputDevicesRevision++
        if (communication.active) applyCommunicationRoute(speakerRequested, communicationDeviceKey)
        refreshRoutes()
    }

    fun setInputMode(mode: AudioInputMode) {
        savedInputMode = mode
        preferences.edit().putString("input_mode", mode.name).apply()
    }

    fun setAutomaticGain(enabled: Boolean) {
        savedAutomaticGain = enabled
        preferences.edit().putBoolean("automatic_gain", enabled).apply()
    }

    fun setPlaybackVolume(volume: Float) {
        if (!volume.isFinite()) return
        savedPlaybackVolume = volume.coerceIn(0f, 1f)
        preferences.edit().putFloat("playback_volume", playbackVolume).apply()
    }

    fun setReduceOtherApps(enabled: Boolean) {
        savedReduceOtherApps = enabled
        preferences.edit().putBoolean("reduce_other_apps", enabled).apply()
        updateFocus()
    }

    fun setAdaptiveDucking(enabled: Boolean) {
        savedAdaptiveDucking = enabled
        preferences.edit().putBoolean("adaptive_ducking", enabled).apply()
        updateFocus()
    }

    // Audio threads extend one shared deadline. Only the start of a speech burst wakes the main thread.
    fun noteVoiceActivity() {
        if (!listenForSpeech) return
        val now = SystemClock.uptimeMillis()
        if (speech.note(now)) mainHandler.post(checkFocus)
    }

    fun setPreferredInput(key: String?) {
        preferredInputKey = key
        preferences.edit().putString("preferred_input", key).apply()
    }

    fun setCommunicationDevice(key: String?): Boolean {
        if (key != null && routes.communicationDevices.none { it.key == key }) return false
        if (communication.active && !applyCommunicationRoute(false, key)) return false
        communicationDeviceKey = key
        speakerRequested = false
        preferences.edit().putString("communication_device", key).apply()
        refreshRoutes()
        return true
    }

    fun preferredInputDevice(): AudioDeviceInfo? {
        val key = preferredInputKey ?: return null
        return runCatching {
            manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.routeKey() == key }
        }.getOrNull()
    }

    fun microphoneAvailable(): Boolean = runCatching {
        !manager.isMicrophoneMute && manager.getDevices(AudioManager.GET_DEVICES_INPUTS).isNotEmpty()
    }.getOrDefault(false)

    fun requestSpeaker(enabled: Boolean): Boolean {
        if (speakerRequested == enabled) return true
        if (!communication.active || !applyCommunicationRoute(enabled, communicationDeviceKey)) return false
        speakerRequested = enabled
        refreshRoutes()
        return true
    }

    fun attachSession() {
        communication.attach()
        sessionUsers++
        updateFocus()
    }

    fun detachSession() {
        check(sessionUsers > 0)
        sessionUsers--
        updateFocus()
        communication.detach()
    }

    private fun updateFocus() {
        val enabled = sessionUsers > 0 && reduceOtherApps
        listenForSpeech = enabled && adaptiveDucking
        if (!listenForSpeech) speech.clear()
        val now = SystemClock.uptimeMillis()
        val until = speech.until
        val shouldRequest = enabled && (!adaptiveDucking || until > now)
        mainHandler.removeCallbacks(checkFocus)
        if (listenForSpeech && until > now) mainHandler.postAtTime(checkFocus, until)
        if (shouldRequest && !focusAttempted) {
            focusAttempted = true
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                )
                .build()
            if (runCatching { manager.requestAudioFocus(request) }.getOrNull() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                focusRequest = request
            }
        } else if (!shouldRequest) {
            focusAttempted = false
            focusRequest?.let { runCatching { manager.abandonAudioFocusRequest(it) } }
            focusRequest = null
        }
    }

    @Suppress("DEPRECATION")
    private fun applyCommunicationRoute(forceSpeaker: Boolean, key: String?): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 31) {
            val target = manager.availableCommunicationDevices.firstOrNull {
                if (forceSpeaker) it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else it.routeKey() == key
            }
            if (target == null) {
                if (selectedDeviceId != null) manager.clearCommunicationDevice()
                selectedDeviceId = null
                return@runCatching !forceSpeaker
            }
            if (selectedDeviceId != target.id || manager.communicationDevice?.id != target.id) {
                if (!manager.setCommunicationDevice(target)) return@runCatching false
                selectedDeviceId = target.id
            }
        } else {
            val useSpeaker = forceSpeaker || key == LEGACY_SPEAKER
            if (useSpeaker) {
                if (previousSpeakerRoute == null) previousSpeakerRoute = manager.isSpeakerphoneOn
                manager.isSpeakerphoneOn = true
            } else {
                previousSpeakerRoute?.let { manager.isSpeakerphoneOn = it }
                previousSpeakerRoute = null
            }
        }
        true
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun refreshRoutes() {
        routes = runCatching {
            val inputs = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .map { it.routeOption() }.distinctBy { it.key }
            if (Build.VERSION.SDK_INT >= 31) {
                AudioDeviceRoutes(
                    inputs,
                    manager.availableCommunicationDevices.map { it.routeOption() }.distinctBy { it.key },
                    manager.communicationDevice?.routeOption(),
                )
            } else {
                val speaker = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.let { AudioRouteOption(LEGACY_SPEAKER, it.productName.toString(), it.type) }
                AudioDeviceRoutes(inputs, listOfNotNull(speaker), speaker?.takeIf { manager.isSpeakerphoneOn })
            }
        }.getOrDefault(routes)
    }

    private fun AudioDeviceInfo.routeKey(): String {
        val stableAddress = if (Build.VERSION.SDK_INT >= 28) address else ""
        return "$type|$stableAddress|$productName"
    }

    private fun AudioDeviceInfo.routeOption() = AudioRouteOption(routeKey(), productName.toString(), type)

    private companion object {
        const val LEGACY_SPEAKER = "legacy_speaker"
    }
}

/** Audio streams share a release deadline so pauses between words do not repeatedly change focus. */
internal class SpeechDuckingWindow {
    private val deadline = AtomicLong(0)
    val until: Long get() = deadline.get()

    fun note(now: Long): Boolean {
        val next = now + 1000
        val previous = deadline.get()
        if (next - previous < 100) return false
        return deadline.compareAndSet(previous, next) && previous <= now
    }

    fun clear() { deadline.set(0) }
}
