package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Test

class RoomSoundsTest {
    @Test fun limitsPokeSoundsPerConnectionWithoutExtendingTheCooldown() {
        val tracker = RoomCueTracker()
        assertEquals(true, tracker.allowPoke(100L))
        assertEquals(false, tracker.allowPoke(100L))
        assertEquals(false, tracker.allowPoke(2_099L))
        assertEquals(true, RoomCueTracker().allowPoke(100L))
        assertEquals(true, tracker.allowPoke(2_100L))
    }

    @Test fun emitsOnlyRealTransitionsAndRebasesAfterReconnect() {
        val tracker = RoomCueTracker()
        assertEquals(emptyList<RoomCue>(), tracker.update(null))
        assertEquals(listOf(RoomCue.CONNECTED), tracker.update(RoomPresence(1uL, setOf(1u))))
        assertEquals(emptyList<RoomCue>(), tracker.update(RoomPresence(1uL, setOf(1u))))
        assertEquals(listOf(RoomCue.MEMBER_LEFT, RoomCue.MEMBER_JOINED),
            tracker.update(RoomPresence(1uL, setOf(2u))))
        assertEquals(listOf(RoomCue.ROOM_CHANGED), tracker.update(RoomPresence(2uL, emptySet())))
        assertEquals(listOf(RoomCue.DISCONNECTED), tracker.update(null))
        assertEquals(emptyList<RoomCue>(), tracker.update(null))
        assertEquals(listOf(RoomCue.CONNECTED), tracker.update(RoomPresence(2uL, setOf(9u))))
    }
}
