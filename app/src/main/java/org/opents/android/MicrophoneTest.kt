package org.opents.android

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class MicrophoneTest(
    private val scope: CoroutineScope,
    private val audioManager: AudioManager,
    private val canStart: () -> Boolean,
) {
    enum class State { IDLE, REQUESTING, STARTING, WAITING_FOR_INPUT, RUNNING, PLAYING, STOPPING, FAILED }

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
    private var job: Job? = null
    private var playback: CompletableDeferred<Unit>? = null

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
        val play = CompletableDeferred<Unit>()
        playback = play
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val frames = MicrophoneSample()
                val pcm = capture(frames, play)
                reading = null
                inputName = null
                echoCancellation = EchoCancellation.IDLE
                state = State.PLAYING
                withContext(Dispatchers.IO) { playMicrophoneSample(pcm) }
                state = State.IDLE
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                fail(if (state == State.PLAYING) R.string.microphone_test_playback_failed else R.string.microphone_test_input_failed)
            } finally {
                reading = null
                inputName = null
                echoCancellation = EchoCancellation.IDLE
                playback = null
                if (state == State.STOPPING) state = State.IDLE
            }
        }
    }

    private suspend fun capture(
        frames: MicrophoneSample,
        play: CompletableDeferred<Unit>,
    ): ShortArray {
        val previousMode = audioManager.mode
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            return coroutineScope {
                val route = StreamRoute()
                val firstFrame = CompletableDeferred<Unit>()
                val capture = launch(Dispatchers.IO) {
                    captureCommunicationAudio(reportEcho = {
                        if (state == State.STARTING) {
                            echoCancellation = it
                            state = State.WAITING_FOR_INPUT
                        }
                    }, route = route) { samples ->
                        frames.record(samples)
                        firstFrame.complete(Unit)
                    }
                }
                check(withTimeoutOrNull(5_000) { firstFrame.await() } != null) { "Microphone input timed out." }
                reading = frames.reading()
                inputName = route.deviceName()
                state = State.RUNNING
                val meter = launch {
                    while (true) {
                        delay(100)
                        reading = frames.reading()
                        inputName = route.deviceName()
                    }
                }
                play.await()
                capture.cancelAndJoin()
                meter.cancelAndJoin()
                frames.pcm()
            }
        } finally {
            if (audioManager.mode == AudioManager.MODE_IN_COMMUNICATION) audioManager.mode = previousMode
        }
    }

    fun playRecent() {
        if (state == State.RUNNING) playback?.complete(Unit)
    }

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

private suspend fun playMicrophoneSample(pcm: ShortArray) {
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(pcm.size * Short.SIZE_BYTES)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()
    try {
        check(track.write(pcm, 0, pcm.size) == pcm.size) { "Microphone sample could not be queued." }
        track.play()
        check(withTimeoutOrNull(pcm.size * 1_000L / SAMPLE_RATE + 2_000L) {
            while (track.playbackHeadPosition < pcm.size) delay(20)
        } != null) { "Microphone playback timed out." }
    } finally {
        track.release()
    }
}
