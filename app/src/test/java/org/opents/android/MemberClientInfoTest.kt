package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MemberClientInfoTest {
    @Test
    fun openTsMetadataTakesPriorityOverTheAdvertisedProtocolVersion() {
        assertEquals("OpenTS 0.1.0", memberVersionLabel("0.1.0", "3.?.? [Build: 5680278000]"))
        assertEquals("3.6.2 [Build: 123]", memberVersionLabel(null, "3.6.2 [Build: 123]"))
        assertEquals("3.6.2", memberVersionLabel(" ", "3.6.2"))
        assertNull(memberVersionLabel(null, " "))
    }

    @Test
    fun platformUsesTheSameDisplayNamesAsIos() {
        assertEquals("macOS", memberPlatformLabel("OS X"))
        assertEquals("Android", memberPlatformLabel("Android"))
        assertNull(memberPlatformLabel(""))
    }
}
