package org.opents.android

import androidx.compose.runtime.mutableStateMapOf
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive

internal data class MemberGroupAccess(val server: Boolean, val channel: Boolean)

internal class MemberGroupAccessCache<Key : Any>(
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    private data class Entry(val access: MemberGroupAccess, val checkedAt: Long)

    private val entries = mutableStateMapOf<Key, Entry>()
    private val inFlight = mutableMapOf<Key, Deferred<MemberGroupAccess?>>()

    fun access(key: Key): MemberGroupAccess? = entries[key]?.access

    suspend fun refresh(key: Key, read: suspend () -> MemberGroupAccess?): MemberGroupAccess? {
        entries[key]?.takeIf { now() - it.checkedAt < 30_000 }?.let { return it.access }
        inFlight[key]?.let { return awaitCurrent(it) }
        val request = scope.async(start = CoroutineStart.LAZY) {
            val access = read()
            coroutineContext.ensureActive()
            if (access != null) entries[key] = Entry(access, now())
            access
        }
        inFlight[key] = request
        request.invokeOnCompletion { if (inFlight[key] === request) inFlight.remove(key) }
        return awaitCurrent(request)
    }

    private suspend fun awaitCurrent(request: Deferred<MemberGroupAccess?>): MemberGroupAccess? = try {
        request.await()
    } catch (cancelled: CancellationException) {
        coroutineContext.ensureActive()
        null
    }

    fun retain(valid: (Key) -> Boolean) {
        entries.keys.filterNot(valid).forEach(entries::remove)
        inFlight.keys.filterNot(valid).forEach { key -> inFlight.remove(key)?.cancel() }
    }
}
