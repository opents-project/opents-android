package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultRouteTest {
    @Test
    fun switchWakesOnceAndLateLossOfOldNetworkIsIgnored() {
        val events = mutableListOf<Boolean>()
        val route = DefaultRoute("wifi") { events += it }
        route.available("wifi")
        route.available("mobile")
        route.lost("wifi")
        route.available("mobile")
        assertFalse(route.offline)
        assertEquals(listOf(true), events)
        route.lost("mobile")
        route.lost("mobile")
        assertTrue(route.offline)
        route.available("mobile")
        assertEquals(listOf(true, false, true), events)
    }

    @Test
    fun firstNetworkAfterOfflineStartWakesRetries() {
        val events = mutableListOf<Boolean>()
        val route = DefaultRoute<String>(null) { events += it }
        assertTrue(route.offline)
        route.lost("old")
        route.available("local")
        assertFalse(route.offline)
        assertEquals(listOf(true), events)
    }
}
