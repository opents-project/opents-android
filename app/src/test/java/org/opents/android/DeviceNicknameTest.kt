package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceNicknameTest {
    @Test
    fun prefersDeviceNameThenModel() {
        assertEquals("测试设备", deviceNickname(" 测试设备 ", "Example Model"))
        assertEquals("Example Model", deviceNickname(null, "Example Model"))
        assertEquals("Example Model", deviceNickname("  ", "Example Model"))
        assertEquals("OpenTS", deviceNickname(null, "unknown"))
        assertEquals("OpenTS", deviceNickname("", null))
    }
}
