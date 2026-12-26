package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityHistoryTest {
    @Test
    fun diagnosticsUseOnlyValidObservationsInTheCurrentWindow() {
        val gap = QualitySample(Double.NaN, -1.0, Float.POSITIVE_INFINITY, 2f)
        val history = QualityHistory()
        history.observe(gap, 0)
        assertNull(history.diagnostics())
        for (second in 1..61) {
            val sample = QualitySample(62.0 - second, 1.25, 0.125f, null)
            assertTrue(history.observe(sample, second * 1000L))
            assertTrue(!history.observe(gap, second * 1000L))
        }
        assertEquals(60, history.samples.size)
        assertEquals(
            """
            OpenTS · latest / peak
            Ping (ms)  1.00 / 60.00  (n=60)
            RTT deviation (ms)  1.25 / 1.25  (n=60)
            Incoming loss (%)  12.50 / 12.50  (n=60)
            """.trimIndent(),
            history.diagnostics(),
        )
        val previous = history.samples
        history.observe(gap, 62_000)
        assertEquals(1.0, previous.last().ping)
        assertTrue(history.diagnostics()!!.contains("— / 59.00"))
        history.observe(gap, 70_000)
        assertEquals(1, history.samples.size)
        assertNull(history.diagnostics())
    }
}
