package org.opents.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MemberGroupAccessCacheTest {
    @Test
    fun publishesBothPermissionsTogetherAndRetainsKnownStateWhileRefreshing() = runBlocking {
        var now = 0L
        val cache = MemberGroupAccessCache<String>(this) { now }
        val known = MemberGroupAccess(server = true, channel = true)
        val changed = MemberGroupAccess(server = false, channel = true)
        assertEquals(known, cache.refresh("same") { known })
        assertEquals(known, cache.refresh("same") { error("fresh cache should be reused") })
        now = 30_000
        val reply = CompletableDeferred<MemberGroupAccess>()
        val first = async(start = CoroutineStart.UNDISPATCHED) { cache.refresh("same") { reply.await() } }
        val second = async(start = CoroutineStart.UNDISPATCHED) { cache.refresh("same") { error("already in flight") } }
        assertEquals(known, cache.access("same"))
        reply.complete(changed)
        assertEquals(changed, first.await())
        assertEquals(changed, second.await())
        assertEquals(changed, cache.access("same"))
    }

    @Test
    fun invalidatingContextDiscardsPendingResponse() = runBlocking {
        val cache = MemberGroupAccessCache<String>(this) { 0 }
        val reply = CompletableDeferred<MemberGroupAccess>()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { cache.refresh("old generation") { reply.await() } }
        cache.retain { it == "new generation" }
        reply.complete(MemberGroupAccess(server = true, channel = true))
        assertNull(pending.await())
        assertNull(cache.access("old generation"))
        assertNull(cache.access("new generation"))
    }
}
