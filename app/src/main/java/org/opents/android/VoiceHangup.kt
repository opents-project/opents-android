package org.opents.android

import android.app.PendingIntent
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class HangupPrompt(
    val request: VoiceDisconnectRequest,
    val nonce: String,
    val expiresAt: Long,
) {
    fun valid(call: VoiceConnectionStatus?, now: Long): Boolean =
        now < expiresAt && call != null && request.matches(
            call.target, call.audioGeneration, call.connected && !call.reconnecting,
        )

    fun accepts(candidate: VoiceDisconnectRequest, token: String?, call: VoiceConnectionStatus?, now: Long) =
        request == candidate && nonce == token && valid(call, now)
}

// Only the notification changes. Never suspend the session while waiting for an answer.
internal class VoiceHangup(private val service: VoiceSessionService, private val scope: CoroutineScope) {
    private var prompt: HangupPrompt? = null
    private var timeout: Job? = null

    private fun clear() {
        prompt = null
        timeout?.cancel()
        timeout = null
    }

    fun action(call: VoiceConnectionStatus, action: String = ASK, nonce: String? = null): PendingIntent {
        val intent = Intent(service, VoiceSessionService::class.java)
            .setAction(action).withVoiceDisconnectRequest(call)
        if (nonce != null) intent.data = intent.data!!.buildUpon().fragment(nonce).build()
        return PendingIntent.getService(service, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    fun handle(intent: Intent, hub: ConnectionHub?) {
        val request = intent.voiceDisconnectRequest() ?: return
        val call = hub?.voiceSessionStatus().notificationConnection() ?: return
        if (!request.matches(call.target, call.audioGeneration, call.connected && !call.reconnecting)) return
        val now = SystemClock.elapsedRealtime()
        when (intent.action) {
            ASK -> {
                if (prompt != null) return
                prompt = HangupPrompt(request, UUID.randomUUID().toString(), now + TIMEOUT)
                timeout = scope.launch {
                    delay(TIMEOUT)
                    prompt = null
                    service.refreshNotification()
                }
            }
            CANCEL, CONFIRM -> {
                if (prompt?.accepts(request, intent.data?.fragment, call, now) != true) return
                clear()
                if (intent.action == CONFIRM) hub?.disconnectFromNotification(request)
            }
            else -> return
        }
        service.refreshNotification()
    }

    fun render(builder: NotificationCompat.Builder, call: VoiceConnectionStatus?, connections: List<VoiceConnectionStatus>): Boolean {
        val current = prompt ?: return false
        if (call == null || !current.valid(call, SystemClock.elapsedRealtime())) {
            clear()
            return false
        }
        val name = call.server.ifBlank { service.getString(R.string.voice_session) }
        val duplicate = connections.any { it.target != call.target && it.server == call.server }
        val detail = if (duplicate) {
            val hub = (service.application as OpenTsApplication).notificationHub
            val index = hub?.tabs?.indexOfFirst { it.id == call.target.tabId } ?: -1
            val number = if (index >= 0) service.getString(R.string.connection_tab, index + 1) else null
            listOfNotNull(number, call.room).joinToString(" · ")
        } else call.room
        builder.setContentTitle(service.getString(R.string.confirm_voice_disconnect, name))
            .setContentText(detail)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, service.getString(R.string.cancel), action(call, CANCEL, current.nonce))
            .addAction(NotificationCompat.Action.Builder(0, service.getString(R.string.voice_confirm_hangup),
                action(call, CONFIRM, current.nonce)).setAuthenticationRequired(true).build())
        return true
    }

    private companion object {
        const val TIMEOUT = 10_000L
        const val ASK = "org.opents.android.ASK_HANGUP"
        const val CANCEL = "org.opents.android.CANCEL_HANGUP"
        const val CONFIRM = "org.opents.android.CONFIRM_HANGUP"
    }
}
