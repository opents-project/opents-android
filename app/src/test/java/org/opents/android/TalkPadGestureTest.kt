package org.opents.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TalkPadGestureTest {
    @Test fun dragAndReturnKeepsHoldButCannotLatch() {
        val gesture = TalkPadGesture(42, 12f)
        assertTrue(gesture.track(42, 1, 13f))
        assertTrue(gesture.track(42, 1, 0f))
        assertFalse(gesture.tapCandidate)
    }

    @Test fun finalPositionCountsEvenWithoutIntermediateMoves() {
        val gesture = TalkPadGesture(42, 12f)
        assertTrue(gesture.track(42, 1, 12f))
        assertTrue(gesture.tapCandidate)
        assertTrue(gesture.track(42, 1, 13f))
        assertFalse(gesture.tapCandidate)
    }

    @Test fun anotherPointerCancelsInsteadOfTakingOver() {
        assertFalse(TalkPadGesture(42, 12f).track(42, 2, 0f))
        assertFalse(TalkPadGesture(42, 12f).track(43, 1, 0f))
    }
}
