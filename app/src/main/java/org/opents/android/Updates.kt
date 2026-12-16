package org.opents.android

import androidx.compose.ui.res.stringResource
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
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

internal fun updatePercent(bytes: Long, length: Long): Int? =
    if (length <= 0) null else (bytes * 100 / length).coerceIn(0, 100).toInt()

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
    var percent by mutableStateOf<Int?>(null)
        private set
    var status by mutableIntStateOf(0)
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
        status = 0
        if (configured) check()
    }

    fun check() = runUpdate(R.string.update_checking) {
        val feed = BuildConfig.UPDATE_FEED
        val selected = channel
        candidate = null
        pendingInstall = null
        candidate = withContext(Dispatchers.IO) {
            val body = fetch(feed) { input, _ ->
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
        status = if (candidate == null) R.string.update_latest else R.string.update_available
    }

    fun download() {
        val artifact = candidate ?: return
        runUpdate(R.string.update_downloading) {
            pendingInstall = withContext(Dispatchers.IO) {
                val directory = File(app.cacheDir, "updates").apply { mkdirs() }
                val apk = File.createTempFile("OpenTS-", ".apk", directory)
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    fetch(artifact.url) { input, length ->
                        var lastPercent: Int? = null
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
                                val progress = updatePercent(total, length)
                                if (progress != lastPercent) {
                                    lastPercent = progress
                                    withContext(Dispatchers.Main.immediate) { percent = progress }
                                }
                            }
                        }
                    }
                    withContext(Dispatchers.Main.immediate) {
                        percent = null
                        status = R.string.update_verifying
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
            status = R.string.update_ready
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

    private fun runUpdate(stage: Int, block: suspend () -> Unit) {
        if (!configured || busy) return
        busy = true
        status = stage
        percent = null
        viewModelScope.launch {
            try {
                block()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                status = when {
                    status == R.string.update_verifying -> R.string.update_invalid
                    failure is java.net.SocketTimeoutException -> R.string.update_timeout
                    stage == R.string.update_checking -> R.string.update_check_failed
                    else -> R.string.update_download_failed
                }
            } finally {
                busy = false
            }
        }
    }

    private suspend fun <T> fetch(address: String, read: suspend (java.io.InputStream, Long) -> T): T {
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
                    return connection.inputStream.use { read(it, connection.contentLengthLong) }
                }
            } finally {
                connection.disconnect()
            }
        }
        error("Too many update redirects.")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdatesSheet(model: UpdateModel, close: () -> Unit) {
    val context = LocalContext.current
    val apk = model.pendingInstall
    val candidate = model.candidate
    var expanded by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.app_updates), style = MaterialTheme.typography.titleLarge)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.update_channel), Modifier.weight(1f))
                Box {
                    TextButton(enabled = !model.busy, onClick = { expanded = true }) {
                        Text(stringResource(model.channel.label))
                        Icon(painterResource(R.drawable.ic_home_expand), null)
                    }
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                        UpdateChannel.entries.forEach { channel ->
                            DropdownMenuItem(
                                text = { Text(stringResource(channel.label)) },
                                trailingIcon = { RadioButton(channel == model.channel, onClick = null) },
                                onClick = { expanded = false; model.choose(channel) },
                            )
                        }
                    }
                }
            }
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("OpenTS ${candidate?.version ?: BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.headlineSmall)
                    if (candidate != null) Text(stringResource(R.string.update_current, BuildConfig.VERSION_NAME),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val percent = model.percent
                    if (!model.configured) Text(stringResource(R.string.no_update_feed))
                    else if (model.status != 0) {
                        val message = stringResource(model.status)
                        Text(if (model.busy && percent != null) "$message $percent%" else message,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    if (model.busy) {
                        if (percent == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            val action = when {
                apk != null -> R.string.install
                candidate != null -> R.string.download
                else -> R.string.check_now
            }
            Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = model.configured && !model.busy,
                onClick = {
                    if (apk == null) {
                        if (candidate == null) model.check() else model.download()
                    } else if (context.packageManager.canRequestPackageInstalls()) {
                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(
                            apk, "application/vnd.android.package-archive",
                        ).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    } else {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}")))
                    }
                }) { Text(stringResource(action)) }
            TextButton(onClick = close, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.close))
            }
        }
    }
}
