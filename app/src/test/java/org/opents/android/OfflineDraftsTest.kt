package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineDraftsTest {
    private val accounts = mutableMapOf<String, MutableMap<String, String>>()

    private fun open(server: String, identity: String): OfflineDrafts {
        val disk = accounts.getOrPut(ChatHistoryAccount(server, identity).storageKey) { mutableMapOf() }
        return OfflineDrafts({ disk.toMap() }, { key, value ->
            if (value == null) disk.remove(key) else disk[key] = value
        })
    }

    @Test fun reopeningRestoresRecipientAndTextOnlyWithinSameAccount() {
        val slot = OfflineDrafts.recipientSlot("uid")
        val draft = open("one", "self").save(slot, OfflineDraft("uid", "Peer", "title", "text"))
        val generic = open("one", "self").save(OfflineDrafts.NEW, OfflineDraft(subject = "other"))
        assertEquals(draft, open("one", "self").list()[slot])
        assertEquals(generic, open("one", "self").list()[OfflineDrafts.NEW])
        assertNull(open("two", "self").list()[slot])
        assertNull(open("one", "other").list()[slot])
    }

    @Test fun lateConfirmationCannotDeleteIdenticalTextWrittenAgainInAnotherTab() {
        val slot = OfflineDrafts.recipientSlot("uid")
        val first = open("one", "self")
        val second = open("one", "self")
        val sent = first.save(slot, OfflineDraft("uid", "Peer", "title", "text"))
        second.save(slot, sent.copy(body = "different"))
        val replacement = second.save(slot, sent)
        assertNotEquals(sent.revision, replacement.revision)
        first.removeIfUnchanged(slot, sent.revision)
        assertEquals(replacement, first.list()[slot])
        second.removeIfUnchanged(slot, replacement.revision)
        assertNull(first.list()[slot])
    }
}
