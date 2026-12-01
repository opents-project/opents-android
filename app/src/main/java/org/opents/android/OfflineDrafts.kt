package org.opents.android

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.util.UUID

internal data class OfflineDraft(
    val recipient: String = "",
    val name: String = "",
    val subject: String = "",
    val body: String = "",
    val revision: String = "",
    val deliveryUnconfirmed: Boolean = false,
)

internal class OfflineDrafts(
    private val all: () -> Map<String, *>,
    private val write: (String, String?) -> Unit,
) {
    var entries by mutableStateOf(list())
        private set
    private var sending by mutableStateOf(emptySet<String>())

    fun isSending(slot: String?): Boolean = slot != null && slot in sending

    fun list(): Map<String, OfflineDraft> = all().mapNotNull { (slot, value) ->
        val draft = (value as? String)?.let {
            runCatching {
                val json = JSONObject(it)
                OfflineDraft(json.getString("recipient"), json.optString("name"),
                    json.getString("subject"), json.getString("body"), json.getString("revision"),
                    json.optBoolean("deliveryUnconfirmed"))
            }.getOrNull()
        }
        draft?.let { slot to it }
    }.toMap()

    fun update(slot: String, initial: OfflineDraft, edit: (OfflineDraft) -> OfflineDraft): OfflineDraft {
        val current = list()[slot] ?: initial
        val edited = edit(current)
        if (edited == current) return current
        return edited.copy(revision = UUID.randomUUID().toString()).also { save(slot, it) }
    }

    private fun save(slot: String, draft: OfflineDraft) {
        write(slot, JSONObject().apply {
            put("recipient", draft.recipient)
            put("name", draft.name)
            put("subject", draft.subject)
            put("body", draft.body)
            put("revision", draft.revision)
            put("deliveryUnconfirmed", draft.deliveryUnconfirmed)
        }.toString())
        entries = list()
    }

    fun removeIfUnchanged(slot: String, revision: String): Boolean {
        if (revision.isEmpty() || list()[slot]?.revision != revision) return false
        write(slot, null)
        entries = list()
        return true
    }

    fun beginSend(slot: String, expectedRevision: String): OfflineDraft? {
        if (isSending(slot)) return null
        val draft = list()[slot] ?: return null
        if (draft.revision != expectedRevision || draft.recipient.isBlank() || draft.subject.isBlank() ||
            draft.body.isBlank()) return null
        sending = sending + slot
        return draft
    }

    fun finishSend(slot: String, sent: OfflineDraft, confirmed: Boolean, uncertain: Boolean): Boolean {
        try {
            if (confirmed) return removeIfUnchanged(slot, sent.revision)
            if (uncertain && list()[slot]?.revision == sent.revision) {
                save(slot, sent.copy(deliveryUnconfirmed = true))
            }
            return false
        } finally {
            sending = sending - slot
        }
    }

    companion object {
        const val NEW = "new"
        fun recipientSlot(uid: String) = "to:$uid"
        private val accounts = mutableMapOf<ChatHistoryAccount, OfflineDrafts>()

        // Account stores and their send reservations are shared on the main thread.
        fun forAccount(context: Context, account: ChatHistoryAccount): OfflineDrafts = accounts.getOrPut(account) {
            val storage = context.applicationContext.getSharedPreferences(
                "offline_drafts_${account.storageKey}", Context.MODE_PRIVATE,
            )
            OfflineDrafts({ storage.all }, { slot, value ->
                storage.edit().putString(slot, value).apply()
            })
        }
    }
}
