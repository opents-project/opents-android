package org.opents.android

import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.isOutOfBounds

// A drag may continue a hold, but returning to the starting point cannot turn it into a tap.
internal class TalkPadGesture(private val pointer: Long, private val touchSlop: Float) {
    var tapCandidate = true
        private set

    fun track(id: Long, pointerCount: Int, distance: Float): Boolean {
        if (pointerCount != 1 || id != pointer) return false
        if (distance > touchSlop) tapCandidate = false
        return true
    }
}

// Never transfer a live microphone to a second finger. Observe the final pass as well
// so scrolling the channel list still cancels a press consumed by its parent.
internal suspend fun AwaitPointerEventScope.awaitTalkRelease(
    down: PointerInputChange, gesture: TalkPadGesture,
): PointerInputChange? {
    while (true) {
        val changes = awaitPointerEvent().changes
        val change = changes.firstOrNull() ?: return null
        if (change.isConsumed || change.isOutOfBounds(size, extendedTouchPadding)) return null
        if (!gesture.track(change.id.value, changes.size, (change.position - down.position).getDistance())) return null
        if (!change.pressed) return change
        if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) return null
    }
}
