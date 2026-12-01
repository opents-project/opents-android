package org.opents.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import uniffi.opents_core.generateIdentity
import uniffi.opents_core.storedIdentityUid
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Login(
    val address: String = "",
    val nickname: String = "",
    val password: String = "",
    val channel: String = "",
    val channelPassword: String = "",
)

data class Bookmark(val name: String, val login: Login, val folder: String = "")

class ConnectionStore private constructor(context: Context) {
    companion object {
        private var instance: ConnectionStore? = null

        @Synchronized
        fun shared(context: Context): ConnectionStore =
            instance ?: ConnectionStore(context.applicationContext).also { instance = it }
    }

    private val preferences = context.getSharedPreferences("connections", Context.MODE_PRIVATE)
    private val keyAlias = "OpenTS connection credentials"
    private val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    private fun defaultIdentity(): String {
        preferences.getString("identity", null)?.let { return decrypt(it) }
        val identity = generateIdentity()
        check(preferences.edit().putString("identity", encrypt(identity)).commit())
        return identity
    }

    @Synchronized
    fun identity(): String {
        val selected = preferences.getString("activeIdentity", null) ?: return defaultIdentity()
        return decrypt(checkNotNull(preferences.getString("identity:$selected", null)))
    }

    @Synchronized
    fun identityUids(): List<String> {
        val defaultUid = checkNotNull(storedIdentityUid(defaultIdentity()))
        return listOf(defaultUid) + preferences.getStringSet("identities", emptySet()).orEmpty().sorted()
    }

    @Synchronized
    fun selectIdentity(uid: String) {
        val entries = identityUids()
        require(uid in entries) { "Identity is unavailable." }
        check(preferences.edit().putString("activeIdentity", uid.takeUnless { it == entries.first() }).commit())
    }

    @Synchronized
    fun importIdentity(uid: String, credential: String) {
        val entries = identityUids()
        if (uid !in entries) {
            val imported = preferences.getStringSet("identities", emptySet()).orEmpty() + uid
            check(preferences.edit().putStringSet("identities", imported)
                .putString("identity:$uid", encrypt(credential)).commit())
        }
        selectIdentity(uid)
    }

    fun whisperHistory(account: String): List<uniffi.opents_core.WhisperActivity> {
        val records = JSONArray(preferences.getString("whispers:$account", "[]"))
        return List(records.length()) { index ->
            val record = records.getJSONObject(index)
            fun names(key: String): List<String> = record.getJSONArray(key).let { values ->
                List(values.length()) { values.getString(it) }
            }
            uniffi.opents_core.WhisperActivity(record.getString("time").toULong(),
                record.getBoolean("outgoing"), names("members"), names("channels"))
        }
    }

    fun appendWhisperHistory(
        account: String, events: List<uniffi.opents_core.WhisperActivity>,
    ): List<uniffi.opents_core.WhisperActivity> {
        val history = (runCatching { whisperHistory(account) }.getOrDefault(emptyList()) + events).takeLast(100)
        saveWhisperHistory(account, history)
        return history
    }

    fun saveWhisperHistory(account: String, history: List<uniffi.opents_core.WhisperActivity>) {
        val records = JSONArray()
        history.takeLast(100).forEach { event ->
            records.put(JSONObject().apply {
                put("time", event.timestampMs.toString())
                put("outgoing", event.outgoing)
                put("members", JSONArray(event.members))
                put("channels", JSONArray(event.channels))
            })
        }
        preferences.edit().putString("whispers:$account", records.toString()).apply()
    }

    fun lastLogin(): Login = Login(
        address = preferences.getString("lastAddress", "").orEmpty(),
        nickname = preferences.getString("lastNickname", "").orEmpty(),
    )

    fun rememberLogin(login: Login) {
        preferences.edit().putString("lastAddress", login.address.trim())
            .putString("lastNickname", login.nickname.trim()).apply()
    }

    fun blockedUids(): Set<String> = preferences.getStringSet("blockedUsers", emptySet()).orEmpty().toSet()

    fun saveBlockedUids(uids: Set<String>) {
        preferences.edit().putStringSet("blockedUsers", uids).apply()
    }

    fun friends(): Map<String, String> {
        val entries = JSONObject(preferences.getString("friends", null) ?: "{}")
        return entries.keys().asSequence().associateWith { entries.getString(it) }
    }

    fun saveFriends(friends: Map<String, String>) {
        preferences.edit().putString("friends", JSONObject(friends).toString()).apply()
    }

    fun whispersBlocked(): Boolean = preferences.getBoolean("blockWhispers", false)

    fun saveWhispersBlocked(blocked: Boolean) {
        preferences.edit().putBoolean("blockWhispers", blocked).apply()
    }

    fun bookmarks(): List<Bookmark> {
        val entries = JSONArray(preferences.getString("bookmarks", "[]"))
        return List(entries.length()) { index ->
            val entry = entries.getJSONObject(index)
            Bookmark(
                entry.getString("name"),
                Login(
                    address = entry.getString("address"),
                    nickname = entry.getString("nickname"),
                    password = entry.optString("password").takeIf(String::isNotEmpty)?.let(::decrypt).orEmpty(),
                    channel = entry.optString("channel"),
                    channelPassword = entry.optString("channelPassword").takeIf(String::isNotEmpty)?.let(::decrypt).orEmpty(),
                ),
                folder = entry.optString("folder"),
            )
        }
    }

    @Synchronized
    fun saveBookmarks(bookmarks: List<Bookmark>) {
        val entries = JSONArray()
        bookmarks.forEach { (name, login, folder) ->
            entries.put(JSONObject().apply {
                put("name", name)
                if (folder.isNotBlank()) put("folder", folder)
                put("address", login.address)
                put("nickname", login.nickname)
                put("channel", login.channel)
                if (login.password.isNotEmpty()) put("password", encrypt(login.password))
                if (login.channelPassword.isNotEmpty()) put("channelPassword", encrypt(login.channelPassword))
            })
        }
        check(preferences.edit().putString("bookmarks", entries.toString()).commit())
    }

    private fun key(): SecretKey {
        (keystore.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        check(!preferences.contains("identity")) { "The stored identity key is unavailable." }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(
                keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(value: String): String {
        val data = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        return cipher.doFinal(data, 12, data.size - 12).decodeToString()
    }
}
