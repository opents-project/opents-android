package org.opents.android

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.security.MessageDigest
import java.util.UUID

internal data class HostMessagePrompt(
    val server: String,
    val serverKey: String,
    val message: String,
    val generation: ULong,
    val id: UUID = UUID.randomUUID(),
) {
    val preferenceKey: String = MessageDigest.getInstance("SHA-256")
        .digest((serverKey + "\u0000" + message).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

internal class HostMessagePreferences(context: Context) {
    private val preferences = context.getSharedPreferences("host_message", Context.MODE_PRIVATE)
    private val storageKey = "ignored_messages_v1"
    private var ignored by mutableStateOf(preferences.getStringSet(storageKey, emptySet()).orEmpty().toSet())

    val hasIgnoredMessages: Boolean get() = ignored.isNotEmpty()

    operator fun contains(prompt: HostMessagePrompt): Boolean = prompt.preferenceKey in ignored

    fun ignore(prompt: HostMessagePrompt) {
        val updated = ignored + prompt.preferenceKey
        preferences.edit().putStringSet(storageKey, updated).apply()
        ignored = updated
    }

    fun clear() {
        preferences.edit().remove(storageKey).apply()
        ignored = emptySet()
    }

    companion object {
        private var instance: HostMessagePreferences? = null

        fun shared(context: Context): HostMessagePreferences =
            instance ?: HostMessagePreferences(context.applicationContext).also { instance = it }
    }
}
