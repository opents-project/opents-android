package org.opents.android

import kotlin.math.pow
import kotlin.math.sqrt

enum class TransmissionMode(val label: String) {
    PUSH_TO_TALK("Push to talk"),
    VOICE_ACTIVATION("Voice activation"),
    CONTINUOUS("Continuous"),
}

internal fun rms(samples: ShortArray): Float {
    if (samples.isEmpty()) return 0f
    return sqrt(samples.sumOf { (it / 32768.0).pow(2) } / samples.size).toFloat()
}

/** A capture frame is 20 ms. Include 240 ms after the most recent loud frame. */
internal class VoiceActivity(thresholdDb: Float) {
    private val threshold = 10f.pow(thresholdDb / 20f)
    private var tail = 0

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
