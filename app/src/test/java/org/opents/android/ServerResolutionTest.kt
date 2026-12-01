package org.opents.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.IOException
import org.junit.Test

class ServerResolutionTest {
    @Test
    fun distinguishesNicknameMissFromServiceFailure() = runBlocking {
        val name = "OpenTS Test Server"
        assertTrue(isMissingServerNickname(name) {
            assertEquals(name, it)
            404
        })
        assertFalse(isMissingServerNickname(name) { 200 })
        assertFalse(isMissingServerNickname(name) { 503 })
        assertFalse(isMissingServerNickname(name) { throw IOException() })
    }

    @Test
    fun keepsOrdinaryAddressesOnExistingResolver() = runBlocking {
        for (address in listOf("127.0.0.1:9987", "[::1]:9987", "example.org", "localhost", "intranet")) {
            assertFalse(isMissingServerNickname(address) { error("Unexpected lookup: $it") })
        }
    }

    @Test
    fun readsServiceAndCompressedTarget() {
        val reply = byteArrayOf(0, 1, -127, -128, 0, 1, 0, 1, 0, 0, 0, 0) +
            byteArrayOf(7) + "example".toByteArray() + byteArrayOf(4) + "test".toByteArray() +
            byteArrayOf(0, 0, 33, 0, 1) +
            byteArrayOf(-64, 12, 0, 33, 0, 1, 0, 0, 0, 60, 0, 8, 0, 10, 0, 0, 39, 10, -64, 12)
        assertEquals(listOf(DnsService(10, 9994, "example.test")), parseDnsServices(reply))
        assertEquals(emptyList<DnsService>(), parseDnsServices(reply.copyOf(reply.size - 1)))
        val loopingPointer = reply.copyOf().apply { this[lastIndex] = (size - 2).toByte() }
        assertEquals(emptyList<DnsService>(), parseDnsServices(loopingPointer))
    }
}
