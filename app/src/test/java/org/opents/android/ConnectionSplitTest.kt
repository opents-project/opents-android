package org.opents.android

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionSplitTest {
    @Test fun mediumWidthKeepsBothPanesUsableWithoutLosingThePreferredSplit() {
        var preferred = 0f
        var saves = 0
        fun at(width: Int) = ConnectionSplit(width.dp, { preferred }, { preferred = it }, { saves++ })
        val large = at(1024)
        large.resize(470.dp)
        large.save()

        val medium = at(connectionSplitMinimumWidth.value.toInt())
        assertTrue(medium.sidebarWidth >= 224.dp)
        assertTrue(medium.detailWidth >= 320.dp)
        assertEquals(470f, at(1024).sidebarWidth.value, 0.01f)

        medium.setFraction(-1f)
        assertEquals(224.dp, medium.sidebarWidth)
        medium.setFraction(2f)
        assertEquals(320.dp, medium.detailWidth)
        assertEquals(3, saves)
    }
}
