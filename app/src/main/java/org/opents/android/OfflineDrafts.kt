package org.opents.android

import android.content.Context
import org.json.JSONObject
import java.util.UUID

internal data class OfflineDraft(
    val recipient: String = "",
    val name: String = "",
    val subject: String = "",
    val body: String = "",
    val revision: String = "",
)

internal class OfflineDrafts(
    private val all: () -> Map<String, *>,
    private val write: (String, String?) -> Unit,
) {
    fun list(): Map<String, OfflineDraft> = all().mapNotNull { (slot, value) ->
        val draft = (value as? String)?.let {
            runCatching {
                val json = JSONObject(it)
                OfflineDraft(json.getString("recipient"), json.optString("name"),
                    json.getString("subject"), json.getString("body"), json.getString("revision"))
            }.getOrNull()
        }
        draft?.let { slot to it }
    }.toMap()

    fun save(slot: String, draft: OfflineDraft): OfflineDraft {
        val updated = draft.copy(revision = UUID.randomUUID().toString())
        write(slot, JSONObject().apply {
            put("recipient", updated.recipient)
            put("name", updated.name)
            put("subject", updated.subject)
            put("body", updated.body)
            put("revision", updated.revision)
        }.toString())
        return updated
    }

    fun removeIfUnchanged(slot: String, revision: String) {
        if (revision.isNotEmpty() && list()[slot]?.revision == revision) write(slot, null)
    }

    companion object {
        const val NEW = "new"
        fun recipientSlot(uid: String) = "to:$uid"
        fun forAccount(context: Context, account: ChatHistoryAccount): OfflineDrafts {
            val storage = context.getSharedPreferences("offline_drafts_${account.storageKey}", Context.MODE_PRIVATE)
            return OfflineDrafts({ storage.all }, { slot, value ->
                storage.edit().putString(slot, value).apply()
            })
        }
    }
}
