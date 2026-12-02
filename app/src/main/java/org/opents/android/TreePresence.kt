package org.opents.android

internal enum class TreePresence { AWAY, OUTPUT_OFF, MICROPHONE_OFF, SPEAKING, IDLE }

internal fun treePresence(isAway: Boolean, outputOff: Boolean, microphoneOff: Boolean, speaking: Boolean) = when {
    isAway -> TreePresence.AWAY
    outputOff -> TreePresence.OUTPUT_OFF
    microphoneOff -> TreePresence.MICROPHONE_OFF
    speaking -> TreePresence.SPEAKING
    else -> TreePresence.IDLE
}

internal fun treeAwayReason(message: String?): String? = message?.lineSequence()
    ?.map(String::trim)
    ?.filter(String::isNotEmpty)
    ?.joinToString(" ")
    ?.takeIf(String::isNotEmpty)
