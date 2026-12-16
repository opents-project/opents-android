package org.opents.android

import org.junit.Assert.*
import org.junit.Test
import uniffi.opents_core.ServerProperties
import uniffi.opents_core.ServerPropertyPatch

class ServerRecordsTest {
    @Test fun sendOnlyChangedValidProperties() {
        val data = ServerProperties("Lobby", "Hello", 50u, null)
        assertNull(data.patch(" Lobby ", "Hello", "50"))
        assertNull(data.patch(" ", "Welcome", "50"))
        assertNull(data.patch("Lobby", "Welcome", "65536"))
        assertEquals(ServerPropertyPatch(null, "", null), data.patch("Lobby", "", "50"))
        assertEquals(ServerPropertyPatch("Chat", null, 0u), data.patch(" Chat ", "Hello", "0"))
    }

    @Test fun logPagingDropsBoundaryOverlapOnly() {
        val line = LogLine("time | INFO | Server | 1 | message | more")
        assertEquals("INFO", line.level)
        assertEquals("Server", line.category)
        val first = listOf(LogLine("other"), line)
        assertEquals(first + line, mergeLogs(first, listOf(line.text, line.text)))
        assertEquals(first, mergeLogs(first, first.map { it.text }))
    }
}
