package org.opents.android

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class MicrophoneTest(
    private val scope: CoroutineScope,
    private val audioDevice: AndroidAudioDevice,
    private val canStart: () -> Boolean,
    private val pauseSending: () -> Unit,
) {
    enum class State { IDLE, REQUESTING, STARTING, WAITING_FOR_INPUT, RUNNING, STOPPING, FAILED }

    var state by mutableStateOf(State.IDLE)
        private set
    var failure by mutableStateOf(R.string.microphone_test_input_failed)
        private set
    var reading by mutableStateOf<MicrophoneReading?>(null)
        private set
    var inputName by mutableStateOf<String?>(null)
        private set

    var echoCancellation by mutableStateOf(EchoCancellation.IDLE)
        private set

    val busy get() = state != State.IDLE && state != State.FAILED
    val reservesMicrophone get() = busy && state != State.REQUESTING
    private var job: Job? = null
    var automaticGainState by mutableStateOf(AutomaticGainState.IDLE)
        private set
    var playing by mutableStateOf(false)
        private set
    var playbackFailed by mutableStateOf(false)
        private set
    private var audition: Job? = null
    private var recordingScope: CoroutineScope? = null
    private var sample: MicrophoneSample? = null

    fun requestPermission(): Boolean {
        if (busy || !canStart()) return false
        state = State.REQUESTING
        return true
    }

    fun permissionResult(granted: Boolean) {
        if (state != State.REQUESTING) return
        state = State.IDLE
        if (granted) start()
        else fail(R.string.microphone_test_permission_denied)
    }

    fun start() {
        if (busy || !canStart()) return
        state = State.STARTING
        pauseSending()
        playbackFailed = false
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                coroutineScope {
                    val frames = MicrophoneSample()
                    sample = frames
                    val route = StreamRoute()
                    val firstFrame = CompletableDeferred<Unit>()
                    launch {
                        audioDevice.captureAudio(reportEcho = { echo ->
                            echoCancellation = echo
                            if (state == State.STARTING) state = State.WAITING_FOR_INPUT
                        }, reportGain = { automaticGainState = it }, route = route, onReconfigure = {
                            frames.clear()
                            reading = null
                            inputName = null
                            stopPlayback()
                        }) { chunk ->
                            frames.record(chunk)
                            firstFrame.complete(Unit)
                        }
                    }
                    check(withTimeoutOrNull(5_000) { firstFrame.await() } != null) { "Microphone input timed out." }
                    recordingScope = this
                    state = State.RUNNING
                    while (true) {
                        reading = frames.reading()
                        inputName = route.deviceName()
                        delay(100)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                fail(R.string.microphone_test_input_failed)
            } finally {
                recordingScope = null
                sample = null
                audition = null
                playing = false
                reading = null
                inputName = null
                echoCancellation = EchoCancellation.IDLE
                automaticGainState = AutomaticGainState.IDLE
                if (state == State.STOPPING) state = State.IDLE
            }
        }
    }

    fun playRecent() {
        if (state != State.RUNNING || playing) return
        val pcm = sample?.pcm()?.takeIf { it.isNotEmpty() } ?: return
        playing = true
        playbackFailed = false
        audition = recordingScope?.launch {
            try {
                audioDevice.communication.playback {
                    withContext(Dispatchers.IO) { playMicrophoneSample(pcm, audioDevice) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                playbackFailed = true
            } finally {
                playing = false
            }
        }
    }

    fun stopPlayback() { audition?.cancel() }

    fun stop() {
        if (job?.isCompleted == false) {
            state = State.STOPPING
            job?.cancel()
        } else state = State.IDLE
    }

    suspend fun awaitStopped() {
        job?.join()
    }

    private fun fail(message: Int) {
        failure = message
        state = State.FAILED
    }
}

private suspend fun playMicrophoneSample(pcm: ShortArray, device: AndroidAudioDevice) {
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(pcm.size * Short.SIZE_BYTES)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()
    try {
        check(track.write(pcm, 0, pcm.size) == pcm.size) { "Microphone sample could not be queued." }
        var volume = device.playbackVolume
        track.setVolume(volume)
        track.play()
        check(withTimeoutOrNull(pcm.size * 1_000L / SAMPLE_RATE + 2_000L) {
            while (track.playbackHeadPosition < pcm.size) {
                delay(20)
                val next = device.playbackVolume
                if (next != volume) {
                    track.setVolume(next)
                    volume = next
                }
            }
        } != null) { "Microphone playback timed out." }
    } finally {
        track.release()
    }
}
