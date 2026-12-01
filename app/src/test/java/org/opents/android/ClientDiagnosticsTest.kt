package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientDiagnosticsTest {
    private var saved: String? = null

    private fun open() = ClientDiagnostics(saved, save = { saved = it }, now = { 1_000L })

    @Test
    fun retryAndAnotherTabGetDistinctAttemptsWithTheirOwnOutcomes() {
        val diagnostics = open()
        val first = diagnostics.begin()
        val otherTab = diagnostics.begin()
        first.fail()
        first.disconnect()
        val retry = diagnostics.begin()
        retry.disconnect()
        retry.observe(reconnecting = false, ready = true, generation = 0u)
        otherTab.identityUnavailable()
        otherTab.disconnect()

        assertEquals(listOf(
            1L to "connecting", 2L to "connecting", 1L to "connectionFailed", 3L to "connecting",
            3L to "cancelled", 2L to "identityUnavailable",
        ), diagnostics.entries.map { it.connection to it.event.code })

        val afterRestart = open()
        assertEquals(diagnostics.entries, afterRestart.entries)
        afterRestart.begin()
        assertEquals(4L, afterRestart.entries.last().connection)
    }

    @Test
    fun onlyReadyGenerationsAndReconnectTransitionsAreLogged() {
        val diagnostics = open()
        val attempt = diagnostics.begin()
        attempt.observe(reconnecting = false, ready = false, generation = 0u)
        attempt.observe(reconnecting = false, ready = true, generation = 0u)
        attempt.observe(reconnecting = false, ready = true, generation = 0u)
        attempt.observe(reconnecting = true, ready = false, generation = 1u)
        attempt.observe(reconnecting = false, ready = false, generation = 1u)
        attempt.observe(reconnecting = true, ready = false, generation = 1u)
        attempt.observe(reconnecting = false, ready = true, generation = 1u)
        // The poller can miss the reconnecting snapshot between two ready generations.
        attempt.observe(reconnecting = false, ready = true, generation = 2u)
        attempt.disconnect()
        attempt.disconnect()

        assertEquals(listOf("connecting", "connected", "reconnecting", "reconnected", "reconnected", "disconnected"),
            diagnostics.entries.map { it.event.code })
        assertEquals(setOf(1L), diagnostics.entries.map { it.connection }.toSet())
    }

    @Test
    fun retainsOnlyTheLatestFiveHundredEventsAndClearPersists() {
        val diagnostics = open()
        repeat(251) { diagnostics.begin().fail() }
        assertEquals(500, diagnostics.entries.size)
        val afterRestart = open()
        assertEquals(diagnostics.entries, afterRestart.entries)
        assertEquals(2L, afterRestart.entries.first().connection)

        val stillActive = afterRestart.begin()
        afterRestart.clear()
        assertNull(saved)
        assertTrue(open().entries.isEmpty())
        stillActive.disconnect()
        afterRestart.begin()
        assertEquals(listOf(252L, 253L), afterRestart.entries.map { it.connection })
    }

    @Test
    fun reportContainsOnlyAllowedFieldsEvenIfSavedDataContainsUnknownFields() {
        saved = """[
            {"id":1,"time":1000,"connection":9,"event":"connecting","detail":"secret.example:9999"},
            {"id":2,"time":1000,"connection":9,"event":"secret password"}
        ]"""
        val diagnostics = open()
        assertEquals("OpenTS 0.1.0 · Android API 36\n1970-01-01T00:00:01Z [9] connecting",
            diagnostics.report("0.1.0", 36))

        saved = "invalid json"
        assertTrue(open().entries.isEmpty())
    }
}
