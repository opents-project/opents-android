package org.opents.android

import org.junit.Assert.*
import org.junit.Test

class SpeechDuckingWindowTest {
    @Test fun overlappingSpeakersShareOneFocusRequestUntilTheLastSpeakerStops() {
        val speech = SpeechDuckingWindow()
        assertTrue(speech.note(100))
        assertFalse(speech.note(140))
        assertFalse(speech.note(920))
        assertEquals(1920L, speech.until)
        assertTrue(speech.note(2000))
        speech.clear()
        assertEquals(0L, speech.until)
        assertTrue(speech.note(2010))
    }
}
