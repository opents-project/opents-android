package org.opents.android

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant

internal enum class ClientDiagnosticEvent(val code: String, @StringRes val label: Int) {
    CONNECTING("connecting", R.string.connecting),
    IDENTITY_UNAVAILABLE("identityUnavailable", R.string.selected_identity_unavailable),
    CONNECTED("connected", R.string.cue_connected),
    RECONNECTING("reconnecting", R.string.reconnecting),
    RECONNECTED("reconnected", R.string.diagnostics_reconnected),
    CANCELLED("cancelled", R.string.diagnostics_cancelled),
    DISCONNECTED("disconnected", R.string.cue_disconnected),
    CONNECTION_FAILED("connectionFailed", R.string.diagnostics_connection_failed),
}

internal data class ClientDiagnosticEntry(
    val id: Long,
    val timeMillis: Long,
    val connection: Long,
    val event: ClientDiagnosticEvent,
)

// All connection tabs and the diagnostics screen use this store on the main thread.
internal class ClientDiagnostics(
    saved: String?,
    private val save: (String?) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    var entries by mutableStateOf(decode(saved))
        private set
    private var nextConnection = entries.maxOfOrNull(ClientDiagnosticEntry::connection) ?: 0
    private var nextId = entries.maxOfOrNull(ClientDiagnosticEntry::id) ?: 0

    fun begin(): ConnectionDiagnosticAttempt {
        val connection = ++nextConnection
        record(connection, ClientDiagnosticEvent.CONNECTING)
        return ConnectionDiagnosticAttempt { event -> record(connection, event) }
    }

    fun clear() {
        entries = emptyList()
        save(null)
    }

    fun report(appVersion: String, androidApi: Int): String = buildString {
        append("OpenTS $appVersion · Android API $androidApi")
        for (entry in entries) {
            append('\n')
            append("${Instant.ofEpochMilli(entry.timeMillis)} [${entry.connection}] ${entry.event.code}")
        }
    }

    private fun record(connection: Long, event: ClientDiagnosticEvent) {
        entries = (entries + ClientDiagnosticEntry(++nextId, now(), connection, event)).takeLast(LIMIT)
        save(JSONArray().apply {
            for (entry in entries) put(JSONObject()
                .put("id", entry.id)
                .put("time", entry.timeMillis)
                .put("connection", entry.connection)
                .put("event", entry.event.code))
        }.toString())
    }

    private companion object {
        const val LIMIT = 500

        fun decode(saved: String?): List<ClientDiagnosticEntry> {
            if (saved == null) return emptyList()
            val data = try {
                JSONArray(saved)
            } catch (_: JSONException) {
                return emptyList()
            }
            return buildList {
                for (index in (data.length() - LIMIT).coerceAtLeast(0) until data.length()) {
                    val item = data.optJSONObject(index) ?: continue
                    val id = item.optLong("id")
                    val time = item.optLong("time", -1)
                    val connection = item.optLong("connection")
                    val code = item.optString("event")
                    val event = ClientDiagnosticEvent.entries.firstOrNull { it.code == code } ?: continue
                    if (id > 0 && time >= 0 && connection > 0) add(ClientDiagnosticEntry(id, time, connection, event))
                }
            }
        }
    }
}

internal class ConnectionDiagnosticAttempt(private val record: (ClientDiagnosticEvent) -> Unit) {
    private var lastReadyGeneration: ULong? = null
    private var awaitingReconnect = false
    private var ended = false

    fun observe(reconnecting: Boolean, ready: Boolean, generation: ULong) {
        if (ended) return
        if (reconnecting) {
            if (!awaitingReconnect) record(ClientDiagnosticEvent.RECONNECTING)
            awaitingReconnect = true
        } else if (ready && (awaitingReconnect || lastReadyGeneration != generation)) {
            record(if (awaitingReconnect || lastReadyGeneration != null) {
                ClientDiagnosticEvent.RECONNECTED
            } else {
                ClientDiagnosticEvent.CONNECTED
            })
            lastReadyGeneration = generation
            awaitingReconnect = false
        }
    }

    fun identityUnavailable() = finish(ClientDiagnosticEvent.IDENTITY_UNAVAILABLE)

    fun fail() = finish(ClientDiagnosticEvent.CONNECTION_FAILED)

    fun disconnect() = finish(if (lastReadyGeneration == null) {
        ClientDiagnosticEvent.CANCELLED
    } else {
        ClientDiagnosticEvent.DISCONNECTED
    })

    private fun finish(event: ClientDiagnosticEvent) {
        if (ended) return
        ended = true
        record(event)
    }
}
