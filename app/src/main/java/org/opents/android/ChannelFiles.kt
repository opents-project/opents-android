package org.opents.android

import androidx.compose.ui.res.stringResource
import android.content.ClipData
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import uniffi.opents_core.ChannelFileJob
import uniffi.opents_core.ChannelFileResult
import uniffi.opents_core.RemoteChannelFile
import uniffi.opents_core.ServerFileQuota
import uniffi.opents_core.ServerPropertiesResponse
import java.io.File
import java.util.Locale
import java.text.NumberFormat
import kotlin.coroutines.coroutineContext

private data class SavedDownload(val path: String, val version: DownloadVersion)

private val savedDownloadSaver = listSaver<SavedDownload?, String>(
    save = { item -> item?.let { listOf(it.path, it.version.size.toString(), it.version.modifiedAt.toString()) } ?: emptyList() },
    restore = { values ->
        if (values.size == 3) SavedDownload(values[0], DownloadVersion(values[1].toULong(), values[2].toLong())) else null
    },
)

@Composable
fun ChannelFiles(
    title: String,
    server: String,
    identity: String,
    channel: ULong,
    createJob: () -> ChannelFileJob?,
    isCurrent: () -> Boolean,
    readQuota: suspend () -> ServerPropertiesResponse?,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resolver = context.contentResolver
    val shareCache = remember(context.cacheDir) { ChannelFileShareCache(context.cacheDir) }
    val shareLabel = stringResource(R.string.channel_file_share)
    val unavailable = stringResource(R.string.channel_file_connection_unavailable)
    val downloads = remember(server, identity, channel) {
        ChannelDownloadStore(File(context.noBackupFilesDir, "channel-downloads-v1"), server, identity, channel)
    }
    var downloadStates by remember { mutableStateOf(emptyMap<String, DownloadState>()) }
    val changedMessage = stringResource(R.string.download_remote_changed)
    val fileSaved = stringResource(R.string.channel_file_saved)
    var directory by remember { mutableStateOf("/") }
    var entries by remember { mutableStateOf(emptyList<RemoteChannelFile>()) }
    var showQuota by remember { mutableStateOf(false) }
    var quotaRefresh by remember { mutableIntStateOf(0) }
    var quota by remember { mutableStateOf<ServerFileQuota?>(null) }
    var quotaError by remember { mutableStateOf<String?>(null) }
    val missingQuota = stringResource(R.string.channel_file_quota_missing)
    var work by remember { mutableStateOf<Job?>(null) }
    var sharing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Double?>(null) }
    var status by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<RemoteChannelFile?>(null) }
    var prompt by remember { mutableStateOf<FileOperation?>(null) }
    var fileName by remember { mutableStateOf("") }
    var remote by remember { mutableStateOf<ChannelFileJob?>(null) }
    var pendingDownload by rememberSaveable(stateSaver = savedDownloadSaver) { mutableStateOf(null) }
    val busy = work?.isCompleted == false || pendingDownload != null

    fun pathFor(name: String) = directory.trimEnd('/') + "/" + name

    suspend fun updateDownloadStates() {
        val folder = directory.trimEnd('/')
        val files = entries
        downloadStates = withContext(Dispatchers.IO) {
            files.filterNot { it.directory }.associate { entry ->
                val state = runCatching { downloads.state("$folder/${entry.name}", entry.downloadVersion()) }
                    .getOrDefault(DownloadState.NONE)
                entry.name to state
            }
        }
    }

    fun launchOperation(request: ChannelFileJob? = null, task: suspend () -> Unit) {
        status = ""
        remote = request
        work = scope.launch {
            try {
                task()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                status = OperationIssue.fromCore(failure.localizedMessage.orEmpty(), R.string.operation_failed).message(context)
            } finally {
                progress = null
                remote = null
                request?.close()
                work = null
            }
        }
    }

    fun run(task: suspend (ChannelFileJob) -> Unit) {
        if (work?.isCompleted == false) return
        val request = if (isCurrent()) createJob() else null
        if (request == null) {
            status = unavailable
            return
        }
        launchOperation(request) { task(request) }
    }

    suspend fun list(remote: ChannelFileJob, path: String) {
        val result = remote.listFiles(path).requireSuccess()
        directory = path
        entries = result.entries.sortedWith(compareByDescending<RemoteChannelFile> { it.directory }.thenBy { it.name.lowercase() })
        updateDownloadStates()
    }

    val chooseUpload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) run { remote ->
            val name = withContext(Dispatchers.IO) { resolver.filename(uri) }
            val target = pathFor(name)
            val local = File.createTempFile("upload-", ".part", context.cacheDir)
            try {
                withContext(Dispatchers.IO) {
                    val source = resolver.openInputStream(uri) ?: error("Cannot open input file.")
                    source.use { input -> local.outputStream().use(input::copyTo) }
                }
                val result = remote.upload(target, local.path)
                val quotaMessage = uploadQuotaMessage(result.error)
                if (quotaMessage != null) {
                    status = context.getString(quotaMessage)
                    return@run
                }
                result.requireSuccess()
                if (showQuota) quotaRefresh++
                list(remote, directory)
            } finally {
                local.delete()
            }
        }
    }
    val chooseDownload = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val selected = pendingDownload ?: return@rememberLauncherForActivityResult
        pendingDownload = null
        if (uri != null) launchOperation {
            withContext(Dispatchers.IO) {
                downloads.acquire(selected.path).use { lease ->
                    check(lease.state(selected.version) == DownloadState.COMPLETE) { changedMessage }
                    val target = resolver.openOutputStream(uri, "wt") ?: error("Cannot open destination.")
                    target.use { output -> lease.file.inputStream().use { it.copyTo(output) } }
                    lease.discard()
                }
            }
            status = fileSaved
            updateDownloadStates()
        }
    }

    suspend fun prepareDownload(request: ChannelFileJob, entry: RemoteChannelFile): SavedDownload {
        val selected = SavedDownload(pathFor(entry.name), entry.downloadVersion())
        validateRemoteDownload(request, selected, changedMessage)
        withContext(Dispatchers.IO) {
            downloads.acquire(selected.path).use { lease ->
                when (lease.state(selected.version)) {
                    DownloadState.CHANGED -> error(changedMessage)
                    DownloadState.COMPLETE -> Unit
                    DownloadState.NONE, DownloadState.PARTIAL -> {
                        lease.save(selected.version, complete = false)
                        // Keep the lock until native I/O stops after cancellation.
                        withContext(NonCancellable) {
                            val result = request.downloadResuming(selected.path, lease.file.path, selected.version.size)
                            if (result.error == "Remote file changed during download") lease.invalidate()
                            result.requireSuccess()
                            lease.save(selected.version, complete = true)
                        }
                    }
                }
            }
        }
        return selected
    }

    fun saveDownload(entry: RemoteChannelFile) = run { request ->
        try {
            pendingDownload = prepareDownload(request, entry)
            try {
                chooseDownload.launch(entry.name)
            } catch (failure: Exception) {
                pendingDownload = null
                throw failure
            }
        } finally {
            updateDownloadStates()
        }
    }

    fun shareDownload(entry: RemoteChannelFile) = run { request ->
        var staged: File? = null
        var handedOff = false
        sharing = true
        try {
            val selected = prepareDownload(request, entry)
            withContext(Dispatchers.IO) {
                downloads.acquire(selected.path).use { lease ->
                    check(lease.state(selected.version) == DownloadState.COMPLETE) { changedMessage }
                    staged = shareCache.stage(lease.file, entry.name)
                }
            }
            coroutineContext.ensureActive()
            check(isCurrent()) { unavailable }
            val uri = FileProvider.getUriForFile(
                context, "${context.packageName}.channel-files", checkNotNull(staged), entry.name,
            )
            val extension = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val send = Intent(Intent.ACTION_SEND)
                .setType(MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(entry.name, uri)
            context.startActivity(Intent.createChooser(send, shareLabel))
            handedOff = true
        } finally {
            sharing = false
            if (!handedOff) staged?.let(shareCache::discard)
            updateDownloadStates()
        }
    }

    LaunchedEffect(Unit) { run { list(it, "/") } }
    LaunchedEffect(showQuota, quotaRefresh) {
        quota = null
        quotaError = null
        if (showQuota) {
            val response = try {
                readQuota()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                quotaError = failure.localizedMessage ?: missingQuota
                return@LaunchedEffect
            }
            coroutineContext.ensureActive()
            if (!isCurrent()) return@LaunchedEffect
            quota = response?.properties?.fileQuota
            quotaError = when {
                response == null -> unavailable
                response.error != null -> OperationIssue.fromCore(requireNotNull(response.error), R.string.operation_failed).message(context)
                quota == null -> missingQuota
                else -> null
            }
        }
    }
    LaunchedEffect(remote) {
        val request = remote ?: return@LaunchedEffect
        while (true) {
            progress = request.transferredFraction()
            delay(150)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            remote?.cancel()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(directory)
                if (busy) {
                    val value = progress
                    if (value == null) LinearProgressIndicator()
                    else LinearProgressIndicator(progress = { value.coerceIn(0.0, 1.0).toFloat() })
                }
                if (status.isNotEmpty()) Text(status)
                Row {
                    if (directory != "/") {
                        TextButton(enabled = !busy, onClick = {
                            run { list(it, directory.substringBeforeLast('/').ifEmpty { "/" }) }
                        }) { Text(stringResource(R.string.parent)) }
                    }
                    TextButton(enabled = !busy, onClick = {
                        if (showQuota) quotaRefresh++
                        run { list(it, directory) }
                    }) { Text(stringResource(R.string.refresh)) }
                    TextButton(enabled = !busy, onClick = { chooseUpload.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.upload)) }
                }
                TextButton(enabled = !busy, onClick = {
                    fileName = ""
                    prompt = FileOperation.CREATE
                }) { Text(stringResource(R.string.new_folder)) }
                if (entries.isEmpty() && !busy && status.isEmpty()) Text(stringResource(R.string.empty_folder))
                LazyColumn(Modifier.heightIn(max = 315.dp)) {
                    item {
                        TextButton(onClick = { showQuota = !showQuota }) {
                            Text(stringResource(if (showQuota) R.string.channel_file_quota_hide else R.string.channel_file_quota_show))
                        }
                        if (showQuota) {
                            val value = quota
                            val error = quotaError
                            when {
                                error != null -> Text(error)
                                value != null -> {
                                    QuotaUsage(R.string.channel_file_quota_downloads, value.downloadedThisMonth, value.downloadLimitMib)
                                    QuotaUsage(R.string.channel_file_quota_uploads, value.uploadedThisMonth, value.uploadLimitMib)
                                }
                                else -> LinearProgressIndicator()
                            }
                        }
                    }
                    items(entries, key = { it.name }) { entry ->
                        Column {
                            TextButton(enabled = !busy, onClick = {
                                if (entry.directory) run { list(it, pathFor(entry.name)) }
                                else saveDownload(entry)
                            }) {
                                Text(if (entry.directory) "${entry.name}/" else "${entry.name} · ${entry.size} bytes")
                            }
                            val savedStatus = when (downloadStates[entry.name]) {
                                DownloadState.PARTIAL -> R.string.download_can_resume
                                DownloadState.COMPLETE -> R.string.download_ready_export
                                DownloadState.CHANGED -> R.string.download_saved_changed
                                else -> null
                            }
                            if (savedStatus != null) {
                                Text(stringResource(savedStatus))
                                TextButton(enabled = !busy, onClick = {
                                    picked = entry
                                    prompt = FileOperation.DISCARD_DOWNLOAD
                                }) { Text(stringResource(R.string.download_discard)) }
                            }
                            Row {
                                if (!entry.directory) {
                                    TextButton(enabled = !busy, onClick = { shareDownload(entry) }) { Text(shareLabel) }
                                }
                                TextButton(enabled = !busy, onClick = {
                                    picked = entry
                                    fileName = entry.name
                                    prompt = FileOperation.RENAME
                                }) { Text(stringResource(R.string.rename)) }
                                TextButton(enabled = !busy, onClick = {
                                    picked = entry
                                    prompt = FileOperation.DELETE
                                }) { Text(stringResource(R.string.delete)) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val request = remote
            if (request != null) TextButton(onClick = {
                request.cancel()
                if (sharing) work?.cancel()
            }) { Text(stringResource(R.string.cancel_transfer)) }
            else TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(R.string.close)) }
        },
    )

    prompt?.let { operation ->
        AlertDialog(
            title = { Text(if (operation == FileOperation.DISCARD_DOWNLOAD)
                stringResource(R.string.download_discard) else operation.title) },
            text = {
                if (operation == FileOperation.DISCARD_DOWNLOAD) {
                    Text(stringResource(R.string.download_discard_prompt, picked?.name.orEmpty()))
                } else if (operation == FileOperation.DELETE) Text("Delete ${picked?.name}?")
                else OutlinedTextField(value = fileName, onValueChange = { fileName = it },
                    label = { Text(stringResource(R.string.name)) }, singleLine = true)
            },
            onDismissRequest = { prompt = null },
            confirmButton = {
                TextButton(enabled = operation == FileOperation.DELETE || operation == FileOperation.DISCARD_DOWNLOAD || fileName.isNotBlank(), onClick = {
                    val original = picked?.name
                    val name = fileName.trim()
                    prompt = null
                    if (operation == FileOperation.DISCARD_DOWNLOAD) {
                        val path = pathFor(checkNotNull(original))
                        launchOperation {
                            withContext(Dispatchers.IO) { downloads.acquire(path).use { it.discard() } }
                            updateDownloadStates()
                        }
                    } else run { remote ->
                        when (operation) {
                            FileOperation.CREATE -> remote.createDirectory(directory, name)
                            FileOperation.RENAME -> remote.rename(pathFor(checkNotNull(original)), name)
                            FileOperation.DELETE -> remote.delete(pathFor(checkNotNull(original)))
                            FileOperation.DISCARD_DOWNLOAD -> error("Invalid remote file operation")
                        }.requireSuccess()
                        list(remote, directory)
                    }
                }) { Text(if (operation == FileOperation.DISCARD_DOWNLOAD)
                    stringResource(R.string.download_discard) else operation.title) }
            },
            dismissButton = { TextButton(onClick = { prompt = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun QuotaUsage(label: Int, used: ULong, limitMib: ULong?) {
    val context = LocalContext.current
    val usage = Formatter.formatFileSize(context, used.coerceAtMost(Long.MAX_VALUE.toULong()).toLong())
    val detail = if (limitMib == null) {
        stringResource(R.string.channel_file_quota_unlimited, usage)
    } else {
        val limit = NumberFormat.getIntegerInstance().format(limitMib.toString().toBigInteger())
        stringResource(R.string.channel_file_quota_limited, usage, limit)
    }
    Text(stringResource(label, detail))
}

private enum class FileOperation(val title: String) {
    CREATE("Create folder"), RENAME("Rename"), DELETE("Delete"), DISCARD_DOWNLOAD(""),
}

private fun ContentResolver.filename(uri: Uri): String =
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }?.takeIf { it.isNotBlank() } ?: error("The document has no filename.")

private fun ChannelFileResult.requireSuccess(): ChannelFileResult {
    error?.let { throw java.io.IOException(it) }
    return this
}

// Both TS3 command and transfer status failures reach Kotlin as the same error enum name.
internal fun uploadQuotaMessage(error: String?): Int? = when (error) {
    "FileTransferServerQuotaExceeded" -> R.string.channel_file_server_upload_quota
    "FileTransferClientQuotaExceeded" -> R.string.channel_file_client_upload_quota
    else -> null
}

private fun RemoteChannelFile.downloadVersion() = DownloadVersion(size, modifiedAt)

private suspend fun validateRemoteDownload(request: ChannelFileJob, saved: SavedDownload, message: String) {
    val folder = saved.path.substringBeforeLast('/').ifEmpty { "/" }
    val name = saved.path.substringAfterLast('/')
    val latest = request.listFiles(folder).requireSuccess().entries.firstOrNull { !it.directory && it.name == name }
    check(latest?.downloadVersion() == saved.version) { message }
}
