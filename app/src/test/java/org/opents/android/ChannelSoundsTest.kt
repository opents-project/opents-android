package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelSoundsTest {
    @Test fun emitsOnlyRealTransitionsAndRebasesAfterReconnect() {
        val tracker = ChannelCueTracker()
        assertEquals(emptyList<ChannelCue>(), tracker.update(null))
        assertEquals(listOf(ChannelCue.CONNECTED), tracker.update(ChannelPresence(1uL, setOf(1u))))
        assertEquals(emptyList<ChannelCue>(), tracker.update(ChannelPresence(1uL, setOf(1u))))
        assertEquals(listOf(ChannelCue.MEMBER_LEFT, ChannelCue.MEMBER_JOINED),
            tracker.update(ChannelPresence(1uL, setOf(2u))))
        assertEquals(listOf(ChannelCue.CHANNEL_CHANGED), tracker.update(ChannelPresence(2uL, emptySet())))
        assertEquals(listOf(ChannelCue.DISCONNECTED), tracker.update(null))
        assertEquals(emptyList<ChannelCue>(), tracker.update(null))
        assertEquals(listOf(ChannelCue.CONNECTED), tracker.update(ChannelPresence(2uL, setOf(9u))))
    }
}
