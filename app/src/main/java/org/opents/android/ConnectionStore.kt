package org.opents.android

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import uniffi.opents_core.generateIdentity
import uniffi.opents_core.storedIdentityUid
import java.security.KeyStore
import java.util.UUID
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
    val identityUid: String? = null,
)

data class Bookmark(
    val name: String,
    val login: Login,
    val folder: String = "",
    val id: String = UUID.randomUUID().toString(),
)

internal class UnavailableIdentityException : IllegalStateException()

internal fun connectionCredential(
    selectedUid: String?, defaultCredential: () -> String,
    savedCredential: (String) -> String?, credentialUid: (String) -> String?,
): String {
    if (selectedUid == null) return defaultCredential()
    return savedCredential(selectedUid)?.takeIf { credentialUid(it) == selectedUid }
        ?: throw UnavailableIdentityException()
}

internal fun JSONObject.bookmarkIdentityUid(): String? =
    if (isNull("identityUid")) null else getString("identityUid").takeUnless(String::isEmpty)

internal fun migrateBookmarkIdentityBindings(entries: JSONArray, legacyUid: String?) {
    for (index in 0 until entries.length()) {
        val bookmark = entries.getJSONObject(index)
        if (!bookmark.has("identityUid")) {
            bookmark.put("identityUid", legacyUid?.takeIf(String::isNotBlank) ?: JSONObject.NULL)
        }
    }
}

internal fun deviceNickname(deviceName: String?, model: String?): String =
    deviceName?.trim()?.takeIf(String::isNotEmpty)
        ?: model?.trim()?.takeUnless { it.isEmpty() || it.equals("unknown", ignoreCase = true) }
        ?: "OpenTS"

class ConnectionStore private constructor(private val context: Context) {
    companion object {
        private var instance: ConnectionStore? = null

        @Synchronized
        fun shared(context: Context): ConnectionStore =
            instance ?: ConnectionStore(context.applicationContext).also { instance = it }
    }

    private val preferences = context.getSharedPreferences("connections", Context.MODE_PRIVATE)
    private val keyAlias = "OpenTS connection credentials"
    private val keystore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    @Synchronized
    private fun defaultIdentity(): String {
        preferences.getString("identity", null)?.let { return decrypt(it) }
        val identity = generateIdentity()
        check(preferences.edit().putString("identity", encrypt(identity)).commit())
        return identity
    }

    @Synchronized
    fun identity(selectedUid: String?): String = connectionCredential(
        selectedUid,
        defaultCredential = ::defaultIdentity,
        savedCredential = { uid ->
            runCatching {
                val stored = preferences.getString("identity:$uid", null)
                    ?: preferences.getString("identity", null)
                stored?.let(::decrypt)
            }.getOrNull()
        },
        credentialUid = ::storedIdentityUid,
    )

    @Synchronized
    fun identityUids(): List<String> = preferences.getStringSet("identities", emptySet()).orEmpty().sorted()

    @Synchronized
    fun defaultIdentityUid(): String? = runCatching { storedIdentityUid(defaultIdentity()) }.getOrNull()

    @Synchronized
    fun identityAliases(defaultUid: String?): Map<String, String> = (identityUids() + listOfNotNull(defaultUid)).mapNotNull { uid ->
        preferences.getString("identityAlias:$uid", null)?.let { uid to it }
    }.toMap()

    @Synchronized
    fun setIdentityAlias(uid: String, alias: String) {
        if (uid !in identityUids() && uid != defaultIdentityUid()) throw UnavailableIdentityException()
        val name = alias.trim().takeIf(String::isNotEmpty)
        check(preferences.edit().putString("identityAlias:$uid", name).commit())
    }

    @Synchronized
    fun importIdentity(uid: String, credential: String) {
        if (storedIdentityUid(credential) != uid) throw UnavailableIdentityException()
        val default = preferences.getString("identity", null)
        if (default != null && storedIdentityUid(decrypt(default)) == uid) return
        val imported = identityUids().toSet() + uid
        val editor = preferences.edit().putStringSet("identities", imported)
        if (!preferences.contains("identity:$uid")) editor.putString("identity:$uid", encrypt(credential))
        check(editor.commit())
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

    fun preferredNickname(): String {
        preferences.getString("lastNickname", null)?.takeIf(String::isNotBlank)?.let { return it }
        val name = try {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        } catch (_: SecurityException) {
            null
        }
        return deviceNickname(name, Build.MODEL)
    }

    fun lastLogin(): Login = Login(
        address = preferences.getString("lastAddress", "").orEmpty(),
        nickname = preferredNickname(),
        // Only the restored tab inherits the prior Android selector on upgrade.
        identityUid = (preferences.getString("lastIdentityUid", null)
            ?: preferences.getString("activeIdentity", null))?.takeUnless(String::isEmpty),
    )

    fun rememberLogin(login: Login) {
        preferences.edit().putString("lastAddress", login.address.trim())
            .putString("lastNickname", login.nickname.trim())
            .putString("lastIdentityUid", login.identityUid.orEmpty()).apply()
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

    @Synchronized
    internal fun bookmarkLibrary(): BookmarkLibrary {
        val entries = JSONArray(preferences.getString("bookmarks", "[]"))
        if (!preferences.getBoolean("bookmarkIdentityBindingsMigrated", false)) {
            migrateBookmarkIdentityBindings(entries, preferences.getString("activeIdentity", null))
            check(preferences.edit().putString("bookmarks", entries.toString())
                .putBoolean("bookmarkIdentityBindingsMigrated", true).commit())
        }
        val bookmarks = List(entries.length()) { index ->
            val entry = entries.getJSONObject(index)
            Bookmark(
                entry.getString("name"),
                Login(
                    address = entry.getString("address"),
                    nickname = entry.getString("nickname"),
                    password = entry.optString("password").takeIf(String::isNotEmpty)?.let(::decrypt).orEmpty(),
                    channel = entry.optString("channel"),
                    channelPassword = entry.optString("channelPassword").takeIf(String::isNotEmpty)?.let(::decrypt).orEmpty(),
                    identityUid = entry.bookmarkIdentityUid(),
                ),
                folder = entry.optString("folder"),
                id = entry.optString("id").ifBlank { "legacy:$index" },
            )
        }
        fun strings(key: String): List<String> {
            val array = JSONArray(preferences.getString(key, "[]"))
            return List(array.length()) { array.getString(it) }
        }
        val folders = (strings("bookmarkFolders") + bookmarks.map { it.folder }.filter(String::isNotBlank)).distinct()
        val storedOrder = preferences.contains("bookmarkRootOrder")
        return BookmarkLibrary(
            bookmarks, if (storedOrder) folders else folders.sorted(),
            strings("bookmarkRootOrder").takeIf { storedOrder } ?: (
                bookmarks.filter { it.folder.isBlank() }.map { BookmarkRow.Server(it).key } +
                    folders.sorted().map { BookmarkRow.Folder(it).key }
            ),
            collapsedFolders = strings("bookmarkCollapsedFolders").toSet().intersect(folders.toSet()),
        )
    }

    @Synchronized
    internal fun updateBookmarks(edit: (BookmarkLibrary) -> BookmarkLibrary): BookmarkLibrary {
        val previous = bookmarkLibrary()
        val updated = edit(previous)
        if (previous == updated) return previous
        val entries = JSONArray()
        updated.bookmarks.forEach { (name, login, folder, id) ->
            entries.put(JSONObject().apply {
                put("name", name)
                put("id", id)
                if (folder.isNotBlank()) put("folder", folder)
                put("address", login.address)
                put("nickname", login.nickname)
                put("channel", login.channel)
                put("identityUid", login.identityUid ?: JSONObject.NULL)
                if (login.password.isNotEmpty()) put("password", encrypt(login.password))
                if (login.channelPassword.isNotEmpty()) put("channelPassword", encrypt(login.channelPassword))
            })
        }
        check(preferences.edit()
            .putString("bookmarks", entries.toString())
            .putString("bookmarkFolders", JSONArray(updated.folders).toString())
            .putString("bookmarkRootOrder", JSONArray(updated.root.map { it.key }).toString())
            .putString("bookmarkCollapsedFolders", JSONArray(updated.collapsedFolders.sorted()).toString())
            .commit())
        return updated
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
