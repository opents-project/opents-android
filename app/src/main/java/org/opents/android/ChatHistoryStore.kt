package org.opents.android

import uniffi.opents_core.Snapshot
import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import uniffi.opents_core.ChatLine
import uniffi.opents_core.ChatScope

data class ChatHistoryMessage(
    val id: String,
    val sender: String,
    val text: String,
    val outgoing: Boolean,
    val receivedAtMillis: Long,
)

data class ChatHistoryThread(
    val name: String? = null,
    val messages: List<ChatHistoryMessage> = emptyList(),
    val unread: Int = 0,
    val draft: String = "",
    internal val draftVersion: Long = 0,
)

internal fun Map<String, ChatHistoryThread>.recentConversations(
    current: String?, name: (String) -> String, matches: (String) -> Boolean,
): List<String> = keys.filter { it != current && it != "server" && matches(it) }
    .sortedWith(compareByDescending<String> { get(it)?.messages?.lastOrNull()?.receivedAtMillis }
        .thenBy { name(it).lowercase() }.thenBy { it })

internal fun readingConversation(
    focused: Boolean, atEnd: Boolean, searching: Boolean, menu: Boolean, reconnecting: Boolean, target: String?,
): Boolean = focused && atEnd && !searching && !menu && !reconnecting && target == null

internal data class ChatHistoryAccount(val server: String, val identity: String) {
    val storageKey: String by lazy(LazyThreadSafetyMode.NONE) {
        val key = "${server.length}.$server$identity"
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}

internal fun Snapshot.connectedChatAccount(): ChatHistoryAccount? {
    val server = serverKey?.takeIf { it.isNotBlank() } ?: return null
    if (reconnecting || currentRoom == null || identityUid.isBlank()) return null
    return ChatHistoryAccount(server, identityUid)
}

internal data class ChatDraftSend(val account: ChatHistoryAccount, val key: String, val version: Long)

// Connection models share this store on the main thread. Each edit starts from
// the current account state, including changes made in another connection tab.
internal class ChatHistoryStore(
    private val read: (String) -> Map<String, String>,
    private val write: (String, Map<String, String>) -> Unit,
    private val executor: Executor,
) {
    private val accounts = mutableStateMapOf<ChatHistoryAccount, Map<String, ChatHistoryThread>>()
    private val unreadableAccounts = mutableSetOf<ChatHistoryAccount>()
    private val unreadableThreads = mutableMapOf<ChatHistoryAccount, MutableSet<String>>()
    private val pending = mutableMapOf<String, MutableMap<String, ChatHistoryThread>>()
    private var writing = false

    fun open(account: ChatHistoryAccount) {
        if (accounts.containsKey(account)) return
        try {
            accounts[account] = buildMap {
                for ((key, value) in read(account.storageKey)) {
                    try {
                        put(key, decode(JSONObject(value)))
                    } catch (_: org.json.JSONException) {
                        unreadableThreads.getOrPut(account) { mutableSetOf() }.add(key)
                    }
                }
            }
        } catch (_: Exception) {
            unreadableAccounts.add(account)
            accounts[account] = emptyMap()
        }
    }

    fun threads(account: ChatHistoryAccount): Map<String, ChatHistoryThread> = accounts[account].orEmpty()

    fun receive(
        account: ChatHistoryAccount, lines: List<ChatLine>, reading: String?, names: Map<String, String>,
        receivedAtMillis: Long = System.currentTimeMillis(),
    ): List<ChatHistoryMessage> {
        val received = ArrayList<ChatHistoryMessage>(lines.size)
        update(account) { threads ->
            for (line in lines) {
                val key = line.scope.draftKey()
                val thread = threads[key] ?: ChatHistoryThread()
                val name = names[key] ?: line.sender.takeIf { line.scope is ChatScope.Direct && !line.outgoing }
                val message = ChatHistoryMessage(UUID.randomUUID().toString(), line.sender, line.text,
                    line.outgoing, receivedAtMillis)
                received += message
                threads[key] = thread.copy(
                    name = name ?: thread.name,
                    messages = (thread.messages + message).takeLast(500),
                    unread = if (!line.outgoing && reading != key && thread.unread < Int.MAX_VALUE) {
                        thread.unread + 1
                    } else thread.unread,
                )
            }
        }
        return received
    }

    fun editDraft(account: ChatHistoryAccount, key: String, draft: String, name: String?) {
        editThread(account, key) { thread ->
            val version = if (draft == thread.draft) thread.draftVersion else thread.draftVersion + 1
            thread.copy(draft = draft, name = name ?: thread.name, draftVersion = version)
        }
    }

    fun draftForSend(account: ChatHistoryAccount, key: String, text: String): ChatDraftSend? {
        val thread = threads(account)[key] ?: return null
        if (thread.draft != text) return null
        return ChatDraftSend(account, key, thread.draftVersion)
    }

    fun finishDraftSend(sent: ChatDraftSend?, succeeded: Boolean) {
        if (sent == null || !succeeded) return
        editThread(sent.account, sent.key) { thread ->
            if (thread.draftVersion == sent.version) {
                thread.copy(draft = "", draftVersion = thread.draftVersion + 1)
            } else thread
        }
    }

    fun name(account: ChatHistoryAccount, key: String, name: String) {
        editThread(account, key) { it.copy(name = name) }
    }

    fun markRead(account: ChatHistoryAccount, key: String) {
        editThread(account, key) { it.copy(unread = 0) }
    }

    private fun editThread(account: ChatHistoryAccount, key: String, edit: (ChatHistoryThread) -> ChatHistoryThread) {
        update(account) { threads ->
            val thread = threads[key] ?: ChatHistoryThread()
            val edited = edit(thread)
            if (edited != thread) threads[key] = edited
        }
    }

    private fun update(account: ChatHistoryAccount, edit: (MutableMap<String, ChatHistoryThread>) -> Unit) {
        open(account)
        val current = threads(account)
        val next = current.toMutableMap().apply(edit)
        val changed = next.filter { (key, value) -> current[key] != value }
        if (changed.isEmpty()) return
        accounts[account] = next
        if (account !in unreadableAccounts) {
            val writable = changed - unreadableThreads[account].orEmpty()
            if (writable.isNotEmpty()) save(account.storageKey, writable)
        }
    }

    // Each update publishes a new map and thread values. The writer owns its
    // detached batch and only one batch at a time can reach SharedPreferences.
    private fun save(key: String, threads: Map<String, ChatHistoryThread>) {
        synchronized(pending) {
            pending.getOrPut(key) { mutableMapOf() }.putAll(threads)
            if (writing) return
            writing = true
        }
        executor.execute(::writePending)
    }

    private fun writePending() {
        while (true) {
            val batch = synchronized(pending) {
                if (pending.isEmpty()) {
                    writing = false
                    return
                }
                pending.toMap().also { pending.clear() }
            }
            for ((key, threads) in batch) {
                try {
                    write(key, threads.mapValues { encode(it.value).toString() })
                } catch (failure: Exception) {
                    android.util.Log.e("OpenTS.ChatHistory", "Could not save chat history", failure)
                }
            }
        }
    }

    companion object {
        private var instance: ChatHistoryStore? = null

        fun shared(context: Context): ChatHistoryStore {
            val app = context.applicationContext
            fun preferences(key: String) = app.getSharedPreferences("chat_history_v1_$key", Context.MODE_PRIVATE)
            return instance ?: ChatHistoryStore(
                read = { key -> preferences(key).all.mapValues { it.value as String } },
                write = { key, threads ->
                    val edit = preferences(key).edit()
                    threads.forEach { (thread, value) -> edit.putString(thread, value) }
                    edit.apply()
                },
                executor = Executors.newSingleThreadExecutor(),
            ).also { instance = it }
        }

        private fun encode(thread: ChatHistoryThread): JSONObject = JSONObject().apply {
            put("name", thread.name)
            put("unread", thread.unread)
            put("draft", thread.draft)
            put("draftVersion", thread.draftVersion)
            put("messages", JSONArray().apply {
                for (message in thread.messages) put(JSONObject().apply {
                    put("id", message.id)
                    put("sender", message.sender)
                    put("text", message.text)
                    put("outgoing", message.outgoing)
                    put("receivedAtMillis", message.receivedAtMillis)
                })
            })
        }

        private fun decode(thread: JSONObject): ChatHistoryThread {
            val messages = thread.getJSONArray("messages")
            return ChatHistoryThread(
                name = if (thread.isNull("name")) null else thread.getString("name"),
                unread = thread.getInt("unread"),
                draft = thread.getString("draft"),
                draftVersion = thread.optLong("draftVersion"),
                messages = List(messages.length()) { index ->
                    val message = messages.getJSONObject(index)
                    ChatHistoryMessage(message.getString("id"), message.getString("sender"),
                        message.getString("text"), message.getBoolean("outgoing"),
                        message.getLong("receivedAtMillis"))
                },
            )
        }
    }
}
