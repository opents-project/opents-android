package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SoundTransitionsTest {
    @Test
    fun globalMuteFeedbackFollowsAllSessionsAndNeverRepeatsOnAttach() {
        val events = mutableListOf<String>()
        val local = LocalVoiceMute(VoiceMuteIntent(), feedback = { events += it }) {}
        local.add { events += "session1" }
        local.add { events += "session2" }
        assertEquals(listOf("session1", "session2"), events)
        events.clear()
        local.toggleMicrophone()
        assertEquals(listOf("session1", "session2", "mic.muted"), events)
        local.toggleOutput()
        local.toggleMicrophone()
        local.toggleOutput()
        local.toggleMicrophone()
        local.toggleMicrophone()
        assertEquals(
            listOf("mic.muted", "speaker.muted", "speaker.unmuted", "mic.muted", "mic.unmuted"),
            events.filterNot { it.startsWith("session") },
        )
    }

    @Test
    fun roomAndDisconnectReasonsApplyOnlyToMatchingTransitions() {
        assertEquals("self.moved", RoomCue.ROOM_CHANGED.specificEvent("self.moved"))
        assertEquals("self.kicked", RoomCue.ROOM_CHANGED.specificEvent("self.kicked"))
        assertEquals("self.kicked", RoomCue.DISCONNECTED.specificEvent("self.kicked"))
        assertEquals("server.lost", RoomCue.DISCONNECTED.specificEvent("server.lost"))
        assertEquals("server.reconnected", RoomCue.CONNECTED.specificEvent("server.reconnected"))
        assertNull(RoomCue.DISCONNECTED.specificEvent(null))
        assertNull(RoomCue.CONNECTED.specificEvent("self.moved"))
        assertNull(RoomCue.MEMBER_JOINED.specificEvent("self.moved"))
        assertNull(RoomCue.MEMBER_LEFT.specificEvent("self.kicked"))
    }
}
