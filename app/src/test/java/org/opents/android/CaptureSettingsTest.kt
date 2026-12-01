package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureSettingsTest {
    @Test fun calibrationUsesQuietSamplesAndRejectsInvalidInputs() {
        assertNull(calibratedThreshold(List(49) { -48f }))
        assertNull(calibratedThreshold(List(150) { -22f }))
        assertNull(calibratedThreshold(List(150) { Float.NaN }))
        assertEquals(-35f, calibratedThreshold(List(135) { -47.5f } + List(15) { -10f }))
        assertEquals(-70f, calibratedThreshold(List(150) { levelDbfs(0f) }))
    }

    @Test fun migrationCopiesTheGlobalThresholdOnlyToPreviouslyConfiguredServers() {
        val stored = mapOf("threshold" to -47f, "mode:first" to "VOICE_ACTIVATION",
            "mode:second" to "CONTINUOUS", "threshold:second" to -31f, "profiles" to "[]")
        assertEquals(mapOf("threshold:first" to -47f), migrateCaptureThresholds(stored))
        assertEquals(emptyMap<String, Float>(), migrateCaptureThresholds(stored - "threshold"))
    }

    @Test fun migrationClampsInvalidLegacyThresholds() {
        fun migrate(value: Float) = migrateCaptureThresholds(mapOf("mode:server" to "PUSH_TO_TALK", "threshold" to value))
        assertEquals(mapOf("threshold:server" to MIN_THRESHOLD), migrate(-100f))
        assertEquals(mapOf("threshold:server" to DEFAULT_THRESHOLD), migrate(Float.NaN))
    }
}
