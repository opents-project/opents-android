package org.opents.android

import android.annotation.SuppressLint
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs
import uniffi.opents_core.Voice
import uniffi.opents_core.WhisperTargets

enum class EchoCancellation(val label: Int) {
    IDLE(0), ENABLED(R.string.aec_enabled), UNAVAILABLE(R.string.aec_unavailable),
    DISABLED(R.string.aec_disabled),
}

enum class AutomaticGainState { IDLE, ENABLED, DISABLED, UNAVAILABLE }

// Ignore near-silent PCM and codec noise when deciding whether to duck other apps.
private const val VOICE_ACTIVITY_PEAK = 0.002f
internal fun ShortArray.hasAudibleVoice() = any { abs(it.toInt()) > VOICE_ACTIVITY_PEAK * 32768f }
internal fun FloatArray.hasAudibleVoice() = any { abs(it) > VOICE_ACTIVITY_PEAK }

// Controlling coroutines enter and leave on their main-thread scopes.
internal class CommunicationAudioUse(
    private val firstUser: () -> Unit,
    private val lastUser: () -> Unit,
) {
    private val captureLock = Mutex()
    private var users = 0
    val active get() = users != 0

    fun attach() {
        if (!active) firstUser()
        users++
    }

    fun detach() {
        check(active)
        users--
        if (!active) lastUser()
    }

    suspend fun <T> playback(operation: suspend () -> T): T {
        attach()
        try {
            return operation()
        } finally {
            detach()
        }
    }

    suspend fun <T> captureExclusive(operation: suspend () -> T): T =
        captureLock.withLock { operation() }
}

internal class AndroidVoice(
    private val device: AndroidAudioDevice,
    private val voice: Voice,
    private val scope: CoroutineScope,
    private val reportEcho: (EchoCancellation) -> Unit,
    private val stopSessionRecording: () -> Unit,
    private val reportGain: (AutomaticGainState) -> Unit,
    private val sounds: RoomSounds,
) {
    private val updateIntercomReceiveTone = voice::setIntercomReceiveToneEnabled

    init {
        sounds.addIntercomListener(updateIntercomReceiveTone)
    }

    private val inputRoute = StreamRoute()
    private val outputRoute = StreamRoute()
    internal fun routes() = VoiceRoutes(inputRoute.deviceType(), outputRoute.deviceType())

    private var playbackJob: Job? = null
    private var captureJob: Job? = null
    var outputEnabled by mutableStateOf(false)
        private set
    private var inputAccess by mutableStateOf(false)
    private var inputMuted = false
    private var captureFault by mutableStateOf(false)
    private var captureRunning = false
    private var muted = false
    private var recording = false
    private var sentBeforeCapture: ULong? = null
    private var activationGate: VoiceActivity? = null
    @Volatile private var wavRecording: WavRecording? = null

    val isRecording get() = recording
    var errorLabel by mutableStateOf<Int?>(null)
        private set
    val captureFailed get() = errorLabel == R.string.voice_microphone_interrupted
    val locallySpeaking: Boolean
        get() {
            if (!recording || !voice.isLocallySpeaking()) return false
            val previousSent = sentBeforeCapture
            if (previousSent != null && voice.diagnostics().txSent == previousSent) return false
            sentBeforeCapture = null
            return true
        }
    internal val captureIdle get() = !recording && captureJob?.isCompleted != false
    internal val canRecord get() = outputEnabled && !muted && playbackJob?.isActive == true
    internal val canCapture get() = inputAccess && !inputMuted && canRecord
    internal val microphoneAvailable get() = inputAccess && !captureFault

    fun talkHistory(finish: Boolean) = voice.takeTalkHistory(finish)
    fun clearTalkHistory() = voice.clearTalkHistory()
    fun filterTalkSenders(uids: Set<String>) = voice.setFilteredTalkSenders(uids.toList())
    fun suppressRoom(suppressed: Boolean) = voice.setRoomCaptureSuppressed(suppressed)
    fun beginGroupWhisper(targets: WhisperTargets) = voice.beginGroupWhisper(targets)
    fun groupWhisperActive(token: ULong) = voice.groupWhisperActive(token)
    fun groupWhisperHasSent(token: ULong) = voice.groupWhisperHasSent(token)
    fun endGroupWhisper(token: ULong) = voice.endGroupWhisper(token)
    fun groupWhisperReceipt(token: ULong, segment: ULong) = voice.groupWhisperReceipt(token, segment)
    fun submitGroupPcm(token: ULong, segment: ULong, frame: ByteArray) = voice.submitGroupPcmI16(token, segment, frame)
    fun blockSpeakers(uids: Set<String>) = voice.setBlockedSpeakerUids(uids.toList())
    fun memberQuality(member: uniffi.opents_core.RoomMember) = if (member.isSelf) {
        voice.connectionQuality()
    } else {
        voice.memberConnectionQuality(member.clientId, member.databaseId)
    }
    internal fun setRecorder(recorder: WavRecording?) {
        val previous = wavRecording
        wavRecording = recorder
        previous?.close()
    }

    fun diagnostics() = voice.diagnostics()
    fun connectionQuality() = voice.connectionQuality()
    fun spatialPosition(memberId: ULong) = voice.speakerSpatialPosition(memberId)
    fun setSpatialPosition(memberId: ULong, position: uniffi.opents_core.SpeakerSpatialPosition?) =
        voice.setSpeakerSpatialPosition(memberId, position)
    fun speakerMix(member: uniffi.opents_core.RoomMember) = voice.speakerMix(member.databaseId)
    fun setSpeakerMix(member: uniffi.opents_core.RoomMember, mix: uniffi.opents_core.SpeakerMix) =
        voice.setSpeakerMix(member.databaseId, mix)
    fun speaking(member: uniffi.opents_core.RoomMember) =
        if (member.isSelf) voice.isLocallySpeaking()
        else voice.memberIsSpeaking(member.clientId, member.databaseId)

    fun playback(enabled: Boolean, outputMuted: Boolean) {
        if (outputEnabled == enabled && muted == outputMuted) return
        // Keep route controls available until the session closes, including while muted.
        if (outputEnabled != enabled) {
            if (enabled) device.attachSession() else device.detachSession()
        }
        outputEnabled = enabled
        muted = outputMuted
        if (enabled && !muted) {
            if (playbackJob?.isActive != true) {
                if (errorLabel == R.string.voice_output_unavailable) errorLabel = null
                playbackJob = scope.launch {
                    try {
                        device.communication.playback { withContext(Dispatchers.IO) { play() } }
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        ensureActive()
                        stopTalking()
                        playback(false, muted)
                        stopSessionRecording()
                        android.util.Log.w("OpenTS.Audio", "Playback failed", failure)
                        errorLabel = R.string.voice_output_unavailable
                    }
                }
            }
        } else {
            playbackJob?.cancel()
            playbackJob = null
        }
        updateDevices()
    }

    private suspend fun play() {
        val channels = AudioFormat.CHANNEL_OUT_STEREO
        val encoding = AudioFormat.ENCODING_PCM_FLOAT
        val minimum = AudioTrack.getMinBufferSize(SAMPLE_RATE, channels, encoding)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                .setChannelMask(channels).setEncoding(encoding).build())
            .setBufferSizeInBytes(maxOf(minimum, CAPTURE_FRAME * 2 * Float.SIZE_BYTES * 2))
            .build()
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED) { "Audio output unavailable." }
            var volume = device.playbackVolume
            track.setVolume(volume)
            track.play()
            val pcm = PlaybackPcm()
            outputRoute.attach(track)
            while (kotlin.coroutines.coroutineContext.isActive) {
                val latestVolume = device.playbackVolume
                if (latestVolume != volume) {
                    track.setVolume(latestVolume)
                    volume = latestVolume
                }
                val bytes = voice.playbackPcm()
                val frame = pcm.decode(bytes)
                wavRecording?.render(frame)
                if (bytes.isNotEmpty() && volume > 0f && frame.hasAudibleVoice()) device.noteVoiceActivity()
                check(track.write(frame, 0, frame.size, AudioTrack.WRITE_BLOCKING) == frame.size) {
                    "Audio output was interrupted."
                }
            }
        } finally {
            outputRoute.detach(track)
            track.release()
        }
    }

    @SuppressLint("MissingPermission")
    internal fun talk(gate: VoiceActivity?, reportLevel: (Float) -> Unit): Boolean {
        if (!canCapture) return false
        if (recording) return true
        if (captureJob?.isCompleted == false) return false
        // The core keeps a short speaking hold after the last packet. Require a fresh
        // packet after this capture starts so a quick re-press or route change starts ready.
        sentBeforeCapture = voice.diagnostics().txSent
        recording = true
        errorLabel = null
        activationGate = gate
        captureJob = scope.launch {
            try {
                val pcm = CapturePcm()
                var levelFrame = 0
                var epoch = 0uL
                device.captureAudio(
                    reportEcho = { echo ->
                        captureFault = false
                        captureRunning = true
                        updateDevices()
                        epoch = voice.captureEpoch()
                        reportEcho(echo)
                    },
                    reportGain = reportGain,
                    route = inputRoute,
                    onReconfigure = {
                        captureRunning = false
                        gate?.reset()
                        updateDevices()
                        reportLevel(-100f)
                    },
                ) { samples ->
                    if (gate != null && ++levelFrame % 4 == 0) {
                        val level = levelDbfs(rms(samples))
                        val reportedEpoch = epoch
                        scope.launch {
                            if (recording && voice.captureEpoch() == reportedEpoch) reportLevel(level)
                        }
                    }
                    if (gate?.shouldSend(samples) != false) {
                        wavRecording?.capture(samples)
                        voice.submitPcmI16(epoch, pcm.encode(samples))
                        if (samples.hasAudibleVoice() && voice.captureEpoch() == epoch) device.noteVoiceActivity()
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                ensureActive()
                captureFault = true
                android.util.Log.w("OpenTS.Audio", "Capture failed", failure)
                errorLabel = R.string.voice_microphone_interrupted
            } finally {
                if (recording) stopTalking()
                reportLevel(-100f)
            }
        }
        return true
    }

    fun changeThreshold(db: Float) { activationGate?.changeThreshold(db) }

    suspend fun awaitCaptureStopped() { captureJob?.join() }

    fun stopTalking() {
        if (!recording) return
        recording = false
        captureRunning = false
        activationGate = null
        reportEcho(EchoCancellation.IDLE)
        reportGain(AutomaticGainState.IDLE)
        updateDevices()
        captureJob?.cancel()
    }

    fun setInputAccess(available: Boolean): Boolean {
        if (inputAccess == available) return false
        inputAccess = available
        if (!available) stopTalking()
        updateDevices()
        return true
    }

    fun muteInput(mute: Boolean) {
        if (inputMuted == mute) return
        inputMuted = mute
        updateDevices()
    }

    private fun updateDevices() {
        voice.setDevicesWithCapture(microphoneAvailable, captureRunning, outputEnabled, inputMuted, muted)
    }

    fun close() {
        sounds.removeIntercomListener(updateIntercomReceiveTone)
        setRecorder(null)
        setInputAccess(false)
        stopTalking()
        playback(false, muted)
        // A blocking PCM read or write may still be unwinding on the audio thread.
        // UniFFI retains the Voice handle until those calls and their owner are released.
    }
}

private data class CaptureConfiguration(
    val mode: AudioInputMode,
    val inputRevision: Int,
    val preferredInputKey: String?,
)

private fun AndroidAudioDevice.captureConfiguration(): CaptureConfiguration {
    val mode = inputMode
    return if (mode == AudioInputMode.STANDARD) {
        CaptureConfiguration(mode, inputDevicesRevision, preferredInputKey)
    } else {
        CaptureConfiguration(mode, 0, null)
    }
}

private fun AndroidAudioDevice.matches(configuration: CaptureConfiguration): Boolean =
    inputMode == configuration.mode && (configuration.mode != AudioInputMode.STANDARD ||
        (inputDevicesRevision == configuration.inputRevision && preferredInputKey == configuration.preferredInputKey))

internal suspend fun AndroidAudioDevice.captureAudio(
    reportEcho: (EchoCancellation) -> Unit = {},
    reportGain: (AutomaticGainState) -> Unit = {},
    route: StreamRoute? = null,
    onReconfigure: () -> Unit = {},
    frame: (ShortArray) -> Unit,
) = communication.captureExclusive {
    while (kotlin.coroutines.coroutineContext.isActive) {
        val configuration = captureConfiguration()
        val record: suspend () -> Unit = {
            withContext(Dispatchers.IO) {
                captureAudioRecord(configuration, reportEcho, reportGain, route, frame)
            }
        }
        if (configuration.mode == AudioInputMode.SYSTEM_CALL) communication.playback(record)
        else record()
        kotlin.coroutines.coroutineContext.ensureActive()
        onReconfigure()
    }
}

@SuppressLint("MissingPermission")
private suspend fun AndroidAudioDevice.captureAudioRecord(
    configuration: CaptureConfiguration,
    reportEcho: (EchoCancellation) -> Unit,
    reportGain: (AutomaticGainState) -> Unit,
    route: StreamRoute?,
    frame: (ShortArray) -> Unit,
) {
    val channels = AudioFormat.CHANNEL_IN_MONO
    val encoding = AudioFormat.ENCODING_PCM_16BIT
    val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, channels, encoding)
    val systemCall = configuration.mode == AudioInputMode.SYSTEM_CALL
    val source = if (systemCall) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC
    val input = AudioRecord(source, SAMPLE_RATE,
        channels, encoding, maxOf(minimum, CAPTURE_FRAME * Short.SIZE_BYTES * 2))
    try {
        check(input.state == AudioRecord.STATE_INITIALIZED) { "Microphone unavailable." }
        if (!systemCall) preferredInputDevice()?.let { input.setPreferredDevice(it) }
        if (!matches(configuration)) return
        val echo = runCatching {
            if (systemCall && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(input.audioSessionId) else null
        }.getOrNull()
        val noise = runCatching { if (systemCall) NoiseSuppressor.create(input.audioSessionId) else null }.getOrNull()
        val gain = runCatching {
            if (systemCall && AutomaticGainControl.isAvailable()) AutomaticGainControl.create(input.audioSessionId) else null
        }.getOrNull()
        try {
            val aec = if (!systemCall) EchoCancellation.DISABLED else if (echo == null) {
                EchoCancellation.UNAVAILABLE
            } else {
                runCatching {
                    if (!echo.enabled && echo.hasControl()) echo.enabled = true
                    if (echo.enabled) EchoCancellation.ENABLED else EchoCancellation.DISABLED
                }.getOrDefault(EchoCancellation.DISABLED)
            }
            runCatching { if (noise?.hasControl() == true) noise.enabled = true }
            var requestedGain = automaticGain
            var gainState = if (systemCall) applyAutomaticGain(gain, requestedGain) else AutomaticGainState.IDLE
            input.startRecording()
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone did not start." }
            fun checkInputActive() {
                if (Build.VERSION.SDK_INT >= 29) {
                    check(input.activeRecordingConfiguration?.isClientSilenced != true) { "Microphone input is silenced." }
                }
            }
            checkInputActive()
            route?.attach(input)
            withContext(Dispatchers.Main.immediate) {
                reportEcho(aec)
                reportGain(gainState)
            }
            val samples = ShortArray(CAPTURE_FRAME)
            var frames = 0
            while (kotlin.coroutines.coroutineContext.isActive && matches(configuration)) {
                val latestGain = automaticGain
                if (systemCall && (latestGain != requestedGain || frames % 10 == 0)) {
                    requestedGain = latestGain
                    val currentGain = applyAutomaticGain(gain, requestedGain)
                    if (currentGain != gainState) {
                        gainState = currentGain
                        withContext(Dispatchers.Main.immediate) { reportGain(currentGain) }
                    }
                }
                var filled = 0
                while (filled < samples.size && kotlin.coroutines.coroutineContext.isActive) {
                    val read = input.read(samples, filled, samples.size - filled)
                    if (!matches(configuration)) break
                    check(read > 0) { "Microphone read failed." }
                    filled += read
                }
                if (!matches(configuration)) break
                if (filled == samples.size && kotlin.coroutines.coroutineContext.isActive) {
                    if (frames++ % 10 == 0) checkInputActive()
                    frame(samples)
                }
            }
        } finally {
            echo?.release()
            noise?.release()
            gain?.release()
        }
    } finally {
        route?.detach(input)
        input.release()
    }
}

private fun applyAutomaticGain(effect: AutomaticGainControl?, enabled: Boolean): AutomaticGainState {
    if (effect == null) return AutomaticGainState.UNAVAILABLE
    return runCatching {
        if (!effect.hasControl()) return AutomaticGainState.UNAVAILABLE
        if (effect.enabled != enabled) effect.enabled = enabled
        if (effect.enabled) AutomaticGainState.ENABLED else AutomaticGainState.DISABLED
    }.getOrDefault(AutomaticGainState.UNAVAILABLE)
}
