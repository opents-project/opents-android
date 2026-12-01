package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.opents_core.OfflineMessageResponse

class OfflineDraftsTest {
    private val accounts = mutableMapOf<String, MutableMap<String, String>>()

    private fun open(server: String, identity: String): OfflineDrafts {
        val disk = accounts.getOrPut(ChatHistoryAccount(server, identity).storageKey) { mutableMapOf() }
        return OfflineDrafts({ disk.toMap() }, { key, value ->
            if (value == null) disk.remove(key) else disk[key] = value
        })
    }

    private val slot = OfflineDrafts.recipientSlot("uid")
    private val initial = OfflineDraft("uid", "Peer")

    private fun saveMessage(drafts: OfflineDrafts) =
        drafts.update(slot, initial) { it.copy(subject = "title", body = "text") }

    @Test fun reopeningRestoresRecipientAndTextOnlyWithinSameAccount() {
        val draft = saveMessage(open("one", "self"))
        val generic = open("one", "self").update(OfflineDrafts.NEW, OfflineDraft()) { it.copy(subject = "other") }
        assertEquals(draft, open("one", "self").entries[slot])
        assertEquals(generic, open("one", "self").entries[OfflineDrafts.NEW])
        assertNull(open("two", "self").entries[slot])
        assertNull(open("one", "other").entries[slot])
    }

    @Test fun fieldEditsMergeAgainstLatestAcrossTabs() {
        val first = open("one", "self")
        val second = open("one", "self")
        first.update(slot, initial) { it.copy(subject = "shared title") }
        second.update(slot, initial) { it.copy(body = "other tab text") }
        assertEquals("shared title", second.entries.getValue(slot).subject)
        first.update(slot, initial) { it.copy(subject = "new title") }
        assertEquals("other tab text", first.entries.getValue(slot).body)
    }

    @Test fun lateConfirmationCannotDeleteIdenticalTextWrittenAgainInAnotherTab() {
        val shared = open("one", "self")
        val sent = saveMessage(shared)
        checkNotNull(shared.beginSend(slot, sent.revision))
        assertTrue(shared.isSending(slot))
        assertNull(shared.beginSend(slot, sent.revision))
        shared.update(slot, initial) { it.copy(body = "different") }
        val replacement = shared.update(slot, initial) { it.copy(body = "text") }
        assertNotEquals(sent.revision, replacement.revision)
        assertNull(shared.beginSend(slot, replacement.revision))
        assertFalse(shared.finishSend(slot, sent, confirmed = true, uncertain = false))
        assertEquals(replacement, shared.entries[slot])
        val next = checkNotNull(shared.beginSend(slot, replacement.revision))
        assertTrue(shared.finishSend(slot, next, confirmed = true, uncertain = false))
        assertFalse(shared.isSending(slot))
        assertNull(shared.entries[slot])
    }

    @Test fun failureKeepsDraftAndUnknownDeliverySurvivesReopen() {
        val shared = open("one", "self")
        val other = open("one", "other")
        val draft = saveMessage(shared)
        val otherDraft = saveMessage(other)
        val sent = checkNotNull(shared.beginSend(slot, draft.revision))
        assertEquals(otherDraft, other.beginSend(slot, otherDraft.revision))
        assertFalse(shared.finishSend(slot, sent, confirmed = false, uncertain = false))
        assertEquals(draft, shared.entries[slot])
        val retry = checkNotNull(shared.beginSend(slot, draft.revision))
        assertFalse(shared.finishSend(slot, retry, confirmed = false, uncertain = true))
        assertEquals(draft.copy(deliveryUnconfirmed = true), open("one", "self").entries[slot])
        assertFalse(shared.isSending(slot))
        assertTrue(other.isSending(slot))
    }

    @Test fun classifiesTransportInterruptionWithoutTreatingRejectionAsUnknown() {
        assertTrue(offlineDeliveryUnconfirmed(null))
        assertTrue(offlineDeliveryUnconfirmed(OfflineMessageResponse.Failed("Connection closed")))
        assertTrue(offlineDeliveryUnconfirmed(OfflineMessageResponse.Failed("Connection interrupted")))
        assertTrue(offlineDeliveryUnconfirmed(OfflineMessageResponse.Failed("Offline message request timed out.")))
        assertFalse(offlineDeliveryUnconfirmed(OfflineMessageResponse.Failed("The subject or message is too long.")))
        assertFalse(offlineDeliveryUnconfirmed(OfflineMessageResponse.PermissionDenied(null)))
    }
}
