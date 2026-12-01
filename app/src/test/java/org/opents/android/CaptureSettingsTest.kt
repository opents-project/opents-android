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

    @Test fun namedProfilesReplaceInPlaceAndClampTheThreshold() {
        val default = CaptureProfile("Desk", TransmissionMode.PUSH_TO_TALK, -40f)
        val travel = CaptureProfile("Travel", TransmissionMode.CONTINUOUS, -30f)
        val replaced = updateProfile(listOf(default, travel),
            CaptureProfile(" Desk ", TransmissionMode.VOICE_ACTIVATION, -100f))
        assertEquals(listOf(CaptureProfile("Desk", TransmissionMode.VOICE_ACTIVATION, -70f), travel), replaced)
        assertEquals(replaced, updateProfile(replaced, default.copy(name = " ")))
    }
}
