package org.opents.android

import java.util.Locale

/** UI observations only. No member, endpoint or session identifiers. */
internal class QualitySample(ping: Double?, variation: Double?, incoming: Float?, outgoing: Float?) {
    val ping = ping?.takeIf { it.isFinite() && it >= 0 }
    val variation = variation?.takeIf { it.isFinite() && it >= 0 }
    val incoming = incoming?.takeIf { it in 0f..1f }?.times(100.0)
    val outgoing = outgoing?.takeIf { it in 0f..1f }?.times(100.0)
    val available get() = ping != null || variation != null || incoming != null || outgoing != null
}

internal class QualityHistory {
    // One main-thread writer per visible member. Only materialize a stable copy for an open chart.
    private val window = ArrayDeque<QualitySample>(CAPACITY)
    private var lastTick: Long? = null
    val samples: List<QualitySample> get() = window.toList()

    fun observe(sample: QualitySample, tick: Long): Boolean {
        val interval = lastTick?.let { tick - it }
        if (interval != null && interval in 0L..499L) return false
        if (interval != null && interval !in 500L..2000L) window.clear()
        if (window.size == CAPACITY) window.removeFirst()
        window.addLast(sample)
        lastTick = tick
        return true
    }

    fun diagnostics(): String? {
        val samples = this.samples
        fun format(value: Double?) = value?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "—"
        fun line(label: String, field: (QualitySample) -> Double?): String? {
            val values = samples.mapNotNull(field)
            val peak = values.maxOrNull() ?: return null
            return "$label  ${format(field(samples.last()))} / ${format(peak)}  (n=${values.size})"
        }
        val lines = listOfNotNull(
            line("Ping (ms)", QualitySample::ping),
            line("RTT deviation (ms)", QualitySample::variation),
            line("Incoming loss (%)", QualitySample::incoming),
            line("Outgoing loss (%)", QualitySample::outgoing),
        )
        if (lines.isEmpty()) return null
        return lines.joinToString("\n", prefix = "OpenTS · latest / peak\n")
    }

    companion object {
        const val CAPACITY = 60
    }
}
