package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerResolutionTest {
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
