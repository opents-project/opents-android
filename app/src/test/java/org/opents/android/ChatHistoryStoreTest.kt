package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor
import uniffi.opents_core.ChatLine
import uniffi.opents_core.ChatScope

class ChatHistoryStoreTest {
    private val disk = mutableMapOf<String, MutableMap<String, String>>()
    private val account = ChatHistoryAccount("server", "identity")
    private val direct = ChatScope.Direct(3u, "peer")
    private val channel = ChatScope.Channel(42uL)

    private fun store() = ChatHistoryStore(
        read = { disk[it].orEmpty() },
        write = { key, threads -> disk.getOrPut(key) { mutableMapOf() }.putAll(threads) },
        executor = Executor { it.run() },
    )

    private fun line(scope: ChatScope, text: String, outgoing: Boolean = false) =
        ChatLine(1uL, account.server, outgoing, scope, "Peer", text)

    @Test
    fun editsMergeWithinAccountAndReloadWithoutCrossingAccountBoundaries() {
        val store = store()
        val directKey = direct.draftKey()
        val channelKey = channel.draftKey()
        store.editDraft(account, directKey, "private draft", "Earlier name")
        store.receive(account, listOf(line(direct, "hello")), null, emptyMap(), receivedAtMillis = 12)
        store.editDraft(account, channelKey, " room draft ", "Room")
        val secondServer = ChatHistoryAccount("other", account.identity)
        val secondIdentity = ChatHistoryAccount(account.server, "other")
        store.editDraft(secondServer, directKey, "another server", null)
        store.editDraft(secondIdentity, directKey, "another identity", null)

        val restored = store()
        listOf(account, secondServer, secondIdentity).forEach(restored::open)
        assertEquals(store.threads(account), restored.threads(account))
        val directThread = restored.threads(account).getValue(directKey)
        assertEquals("Peer", directThread.name)
        assertEquals("private draft", directThread.draft)
        assertEquals(1, directThread.unread)
        assertEquals(12L, directThread.messages.single().receivedAtMillis)
        assertEquals(" room draft ", restored.threads(account).getValue(channelKey).draft)
        assertEquals("another server", restored.threads(secondServer).getValue(directKey).draft)
        assertEquals("another identity", restored.threads(secondIdentity).getValue(directKey).draft)
    }

    @Test
    fun readingAConversationPreservesOtherThreadsAndNewDrafts() {
        val store = store()
        val directKey = direct.draftKey()
        val channelKey = channel.draftKey()
        store.editDraft(account, directKey, "first draft", "Peer")
        store.receive(account, listOf(line(direct, "first draft", outgoing = true)), null, emptyMap())
        assertEquals("first draft", store.threads(account).getValue(directKey).draft)
        store.editDraft(account, directKey, "replacement", "Peer")
        store.receive(account, listOf(line(direct, "first draft", outgoing = true),
            line(direct, "incoming"), line(channel, "channel")), channelKey, mapOf(channelKey to "Room"))
        val threads = store.threads(account)
        assertEquals(1, threads.getValue(directKey).unread)
        assertEquals(0, threads.getValue(channelKey).unread)
        assertNotEquals(threads.getValue(directKey).messages[0].id, threads.getValue(directKey).messages[1].id)

        store.markRead(account, directKey)
        assertEquals(0, store.threads(account).getValue(directKey).unread)
        assertEquals("replacement", store.threads(account).getValue(directKey).draft)
        assertEquals(threads[channelKey], store.threads(account)[channelKey])
    }

    @Test
    fun onlyAConfirmedMatchingDraftVersionClearsTheCapturedAccountAndThread() {
        val store = store()
        val key = direct.draftKey()
        val otherAccount = account.copy(identity = "other")
        store.editDraft(account, key, "same text", null)
        store.editDraft(account, channel.draftKey(), "same text", null)
        store.editDraft(otherAccount, key, "same text", null)
        val firstSend = store.draftForSend(account, key, "same text")
        assertNotNull(firstSend)
        store.finishDraftSend(firstSend, succeeded = false)
        assertEquals("same text", store.threads(account).getValue(key).draft)

        // A second tab for this account shares the same store and can retype the draft.
        store.editDraft(account.copy(), key, "", null)
        store.editDraft(account.copy(), key, "same text", null)
        store.finishDraftSend(firstSend, succeeded = true)
        assertEquals("same text", store.threads(account).getValue(key).draft)

        val secondSend = store.draftForSend(account, key, "same text")
        assertNotNull(secondSend)
        store.finishDraftSend(secondSend, succeeded = true)
        assertEquals("", store.threads(account).getValue(key).draft)
        assertEquals("same text", store.threads(account).getValue(channel.draftKey()).draft)
        assertEquals("same text", store.threads(otherAccount).getValue(key).draft)
    }

    @Test
    fun oldMessagesAreCappedAndUnreadTracksTheWholeBatch() {
        val store = store()
        val lines = List(501) { line(channel, it.toString()) }
        store.receive(account, lines, null, emptyMap())
        val thread = store.threads(account).getValue(channel.draftKey())
        assertEquals(500, thread.messages.size)
        assertEquals("1", thread.messages.first().text)
        assertEquals(501, thread.unread)
    }

    @Test
    fun malformedHistoryStaysOnDisk() {
        disk[account.storageKey] = mutableMapOf(direct.draftKey() to "invalid")
        val store = store()
        store.editDraft(account, direct.draftKey(), "pending", "Peer")
        assertEquals("invalid", disk[account.storageKey]?.get(direct.draftKey()))
        assertTrue(store.threads(account).containsKey(direct.draftKey()))
        store.editDraft(account, channel.draftKey(), "still writable", "Room")
        val restored = store()
        restored.open(account)
        assertEquals("still writable", restored.threads(account).getValue(channel.draftKey()).draft)
    }

    @Test
    fun backgroundWriterCoalescesEditsAndPersistsEachChangedThreadInOrder() {
        val jobs = mutableListOf<Runnable>()
        val directKey = direct.draftKey()
        val channelKey = channel.draftKey()
        val writtenKeys = mutableListOf<Set<String>>()
        lateinit var history: ChatHistoryStore
        history = ChatHistoryStore(
            read = { disk[it].orEmpty() },
            write = { key, threads ->
                writtenKeys.add(threads.keys)
                if (writtenKeys.size == 1) {
                    history.editDraft(account, directKey, "changed during write", null)
                }
                disk.getOrPut(key) { mutableMapOf() }.putAll(threads)
            },
            executor = Executor { jobs.add(it) },
        )
        history.editDraft(account, directKey, "first", null)
        history.editDraft(account, directKey, "second", null)
        history.editDraft(account, channelKey, "channel", null)
        assertEquals("second", history.threads(account).getValue(directKey).draft)
        assertTrue(writtenKeys.isEmpty())
        jobs.single().run()
        assertEquals(listOf(setOf(directKey, channelKey), setOf(directKey)), writtenKeys)
        val restored = store()
        restored.open(account)
        assertEquals("changed during write", restored.threads(account).getValue(directKey).draft)
        assertEquals("channel", restored.threads(account).getValue(channelKey).draft)
    }
}
