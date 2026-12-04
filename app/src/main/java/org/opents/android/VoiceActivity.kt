package org.opents.android

import kotlin.math.pow
import kotlin.math.sqrt

enum class TransmissionMode(val label: Int) {
    PUSH_TO_TALK(R.string.push_to_talk),
    VOICE_ACTIVATION(R.string.voice_activation),
    CONTINUOUS(R.string.continuous),
}

internal val TransmissionMode.keepsCaptureInBackground: Boolean
    get() = this == TransmissionMode.VOICE_ACTIVATION || this == TransmissionMode.CONTINUOUS

internal fun mayRetainBackgroundCapture(
    selected: Boolean,
    mode: TransmissionMode,
    capturing: Boolean,
    microphoneForeground: Boolean,
    permissionGranted: Boolean,
): Boolean = selected && mode.keepsCaptureInBackground && capturing && microphoneForeground && permissionGranted

internal fun rms(samples: ShortArray): Float {
    if (samples.isEmpty()) return 0f
    return sqrt(samples.sumOf { (it / 32768.0).pow(2) } / samples.size).toFloat()
}

/** A capture frame is 20 ms. Include 240 ms after the most recent loud frame. */
internal class VoiceActivity(thresholdDb: Float) {
    @Volatile private var threshold = 10f.pow(thresholdDb / 20f)

    fun changeThreshold(db: Float) {
        threshold = 10f.pow(db / 20f)
    }
    private var tail = 0

    fun reset() { tail = 0 }

    fun shouldSend(samples: ShortArray): Boolean {
        if (rms(samples) >= threshold) {
            tail = 12
            return true
        }
        if (tail == 0) return false
        tail--
        return true
    }
}
