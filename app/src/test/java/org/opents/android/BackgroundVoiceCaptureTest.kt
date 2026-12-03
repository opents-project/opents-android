package org.opents.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundVoiceCaptureTest {
    @Test
    fun onlyAnActiveAutomaticCaptureInTheSameSelectedSessionCanContinue() {
        for (mode in listOf(TransmissionMode.VOICE_ACTIVATION, TransmissionMode.CONTINUOUS)) {
            assertTrue(mayRetainBackgroundCapture(true, mode, true, true, true))
            assertFalse(mayRetainBackgroundCapture(false, mode, true, true, true))
            assertFalse(mayRetainBackgroundCapture(true, mode, false, true, true))
            assertFalse(mayRetainBackgroundCapture(true, mode, true, false, true))
            assertFalse(mayRetainBackgroundCapture(true, mode, true, true, false))
        }
        assertFalse(mayRetainBackgroundCapture(true, TransmissionMode.PUSH_TO_TALK, true, true, true))
    }
}
