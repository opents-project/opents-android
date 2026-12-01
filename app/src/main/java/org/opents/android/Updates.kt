package org.opents.android

import androidx.compose.ui.res.stringResource
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

enum class UpdateChannel(val key: String, val label: Int) {
    STABLE("stable", R.string.stable),
    PRERELEASE("prerelease", R.string.prerelease),
    SNAPSHOT("snapshot", R.string.snapshot),
}

data class UpdateArtifact(val code: Long, val version: String, val url: String, val sha256: String)

internal fun selectUpdate(json: String, channel: UpdateChannel, installed: Long): UpdateArtifact? {
    val feed = JSONObject(json)
    if (!feed.has(channel.key)) return null
    val release = feed.getJSONObject(channel.key)
    val code = when (val value = release.get("versionCode")) {
        is Int -> value.toLong()
        is Long -> value
        else -> throw IllegalArgumentException("Invalid update version code.")
    }
    require(code in 1..2_100_000_000L) { "Invalid update version code." }
    if (code <= installed) return null
    val url = release.getString("apk")
    requireUpdateHttps(URI(url))
    val checksum = release.getString("sha256")
    require(checksum.matches(Regex("[0-9a-fA-F]{64}")))
    return UpdateArtifact(code, release.getString("versionName"), url, checksum.lowercase())
}

internal fun requireUpdateHttps(uri: URI): URI {
    require(uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.userInfo == null && uri.fragment == null) {
        "The update URL must use HTTPS with a host and no credentials or fragment."
    }
    return uri
}

class UpdateModel(private val app: Application) : AndroidViewModel(app) {
    private val preferences = app.getSharedPreferences("updates", Application.MODE_PRIVATE)
    var channel by mutableStateOf(UpdateChannel.entries.firstOrNull {
        it.key == preferences.getString("channel", BuildConfig.UPDATE_CHANNEL)
    } ?: UpdateChannel.STABLE)
        private set
    var candidate by mutableStateOf<UpdateArtifact?>(null)
        private set
    var pendingInstall by mutableStateOf<Uri?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    val configured = BuildConfig.UPDATE_FEED.isNotEmpty()

    init {
        if (configured && System.currentTimeMillis() - preferences.getLong("checked", 0) >= 86_400_000L) {
            check()
        }
    }

    fun choose(selection: UpdateChannel) {
        if (busy || selection == channel) return
        channel = selection
        preferences.edit().putString("channel", selection.key).remove("checked").apply()
        candidate = null
        pendingInstall = null
        status = ""
        if (configured) check()
    }

    fun check() = runUpdate {
        val feed = BuildConfig.UPDATE_FEED
        val selected = channel
        candidate = null
        pendingInstall = null
        candidate = withContext(Dispatchers.IO) {
            val body = fetch(feed) { input ->
                val contents = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(contents.size() + count <= 256 * 1024) { "Update feed is too large." }
                    contents.write(buffer, 0, count)
                }
                contents.toByteArray().decodeToString()
            }
            selectUpdate(body, selected, BuildConfig.VERSION_CODE.toLong())
        }
        if (candidate == null) {
            preferences.edit().putLong("checked", System.currentTimeMillis()).apply()
        }
        status = if (candidate == null) "No newer build in this channel." else "Update available"
    }

    fun download() {
        val artifact = candidate ?: return
        runUpdate {
            pendingInstall = withContext(Dispatchers.IO) {
                val directory = File(app.cacheDir, "updates").apply { mkdirs() }
                val apk = File.createTempFile("OpenTS-", ".apk", directory)
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    fetch(artifact.url) { input ->
                        apk.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= 256L * 1024 * 1024) { "Update is too large." }
                                digest.update(buffer, 0, count)
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    val checksum = digest.digest().joinToString("") { "%02x".format(it) }
                    require(checksum == artifact.sha256) { "APK checksum does not match." }
                    verifyPackage(apk, artifact.code)
                    directory.listFiles()?.filter { it != apk }?.forEach { it.delete() }
                    FileProvider.getUriForFile(app, "${app.packageName}.updates", apk)
                } catch (failure: Exception) {
                    apk.delete()
                    throw failure
                }
            }
            status = "Ready to install"
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyPackage(apk: File, code: Long) {
        val packageManager = app.packageManager
        val flags = if (android.os.Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = packageManager.getPackageArchiveInfo(apk.path, flags)
            ?: error("The downloaded file is not an APK.")
        val installed = packageManager.getPackageInfo(app.packageName, flags)
        val archiveCode = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(archive)
        require(archive.packageName == app.packageName && archiveCode == code) { "APK package or version does not match." }
        val incoming = if (android.os.Build.VERSION.SDK_INT >= 28) archive.signingInfo?.apkContentsSigners else archive.signatures
        val existing = if (android.os.Build.VERSION.SDK_INT >= 28) installed.signingInfo?.apkContentsSigners else installed.signatures
        require(!existing.isNullOrEmpty() && incoming?.toSet() == existing.toSet()) { "APK signer does not match." }
    }

    private fun runUpdate(block: suspend () -> Unit) {
        if (!configured || busy) return
        busy = true
        status = "Working…"
        viewModelScope.launch {
            try {
                block()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                status = failure.localizedMessage ?: "Update failed."
            } finally {
                busy = false
            }
        }
    }

    private fun <T> fetch(address: String, read: (java.io.InputStream) -> T): T {
        var uri = requireUpdateHttps(URI(address))
        repeat(5) {
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 20_000
                val response = connection.responseCode
                if (response in listOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location") ?: error("Update redirect has no location.")
                    uri = requireUpdateHttps(uri.resolve(location))
                } else {
                    check(response in 200..299) { "Update server returned HTTP $response." }
                    return connection.inputStream.use(read)
                }
            } finally {
                connection.disconnect()
            }
        }
        error("Too many update redirects.")
    }
}

@Composable
fun UpdatesDialog(model: UpdateModel, close: () -> Unit) {
    val context = LocalContext.current
    val apk = model.pendingInstall
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.app_updates)) },
        text = {
            Column {
                UpdateChannel.entries.forEach { channel ->
                    androidx.compose.foundation.layout.Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = channel == model.channel, enabled = !model.busy,
                            onClick = { model.choose(channel) })
                        Text(stringResource(channel.label))
                    }
                }
                if (!model.configured) Text(stringResource(R.string.no_update_feed))
                model.candidate?.let { Text("OpenTS ${it.version}") }
                if (model.status.isNotEmpty()) Text(model.status)
            }
        },
        confirmButton = {
            if (apk != null) {
                TextButton(onClick = {
                    if (context.packageManager.canRequestPackageInstalls()) {
                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(
                            apk, "application/vnd.android.package-archive",
                        ).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    } else {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}")))
                    }
                }) { Text(stringResource(R.string.install)) }
            } else if (model.candidate != null) {
                TextButton(enabled = !model.busy, onClick = model::download) { Text(stringResource(R.string.download)) }
            } else {
                TextButton(enabled = model.configured && !model.busy, onClick = model::check) { Text(stringResource(R.string.check_now)) }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
    )
}
