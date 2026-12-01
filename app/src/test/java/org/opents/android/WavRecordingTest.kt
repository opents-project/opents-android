package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavRecordingTest {
    @Test
    fun writesStereoPcmHeaderAndDataLength() {
        val bytes = wavHeader(7680)
        val fields = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", bytes.copyOfRange(0, 4).decodeToString())
        assertEquals(7716, fields.getInt(4))
        assertEquals("WAVE", bytes.copyOfRange(8, 12).decodeToString())
        assertEquals(2, fields.getShort(22).toInt())
        assertEquals(48000, fields.getInt(24))
        assertEquals(7680, fields.getInt(40))
    }
}
