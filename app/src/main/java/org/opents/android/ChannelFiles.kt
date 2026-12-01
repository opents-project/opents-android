package org.opents.android

import androidx.compose.ui.res.stringResource
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.opents_core.ChannelFileJob
import uniffi.opents_core.ChannelFileResult
import uniffi.opents_core.RemoteChannelFile
import java.io.File

@Composable
fun ChannelFiles(title: String, createJob: () -> ChannelFileJob?, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resolver = context.contentResolver
    var directory by remember { mutableStateOf("/") }
    var entries by remember { mutableStateOf(emptyList<RemoteChannelFile>()) }
    var work by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf<Double?>(null) }
    var status by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<RemoteChannelFile?>(null) }
    var prompt by remember { mutableStateOf<FileOperation?>(null) }
    var fileName by remember { mutableStateOf("") }
    var remote by remember { mutableStateOf<ChannelFileJob?>(null) }
    var pendingDownload by remember { mutableStateOf<File?>(null) }
    val busy = work?.isCompleted == false || pendingDownload != null

    fun run(task: suspend (ChannelFileJob) -> Unit) {
        if (work?.isCompleted == false) return
        val request = createJob()
        if (request == null) {
            status = "The connection is unavailable."
            return
        }
        status = ""
        remote = request
        work = scope.launch {

            try {
                task(request)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                status = failure.localizedMessage ?: "File operation failed."
            } finally {
                progress = null
                remote = null
                request.close()
                work = null
            }
        }
    }

    suspend fun list(remote: ChannelFileJob, path: String) {
        val result = remote.listFiles(path).requireSuccess()
        directory = path
        entries = result.entries.sortedWith(compareByDescending<RemoteChannelFile> { it.directory }.thenBy { it.name.lowercase() })
    }

    fun pathFor(name: String) = directory.trimEnd('/') + "/" + name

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
                remote.upload(target, local.path).requireSuccess()
                list(remote, directory)
            } finally {
                local.delete()
            }
        }
    }
    val chooseDownload = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val local = pendingDownload ?: return@rememberLauncherForActivityResult
        pendingDownload = null
        work = scope.launch {
            try {
                if (uri != null) {
                    withContext(Dispatchers.IO) {
                        val target = resolver.openOutputStream(uri, "wt") ?: error("Cannot open destination.")
                        target.use { output -> local.inputStream().use { it.copyTo(output) } }
                    }
                    status = "File saved"
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                status = failure.localizedMessage ?: "Could not save the file."
            } finally {
                local.parentFile?.deleteRecursively()
                work = null
            }
        }
    }

    LaunchedEffect(Unit) { run { list(it, "/") } }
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
            pendingDownload?.parentFile?.deleteRecursively()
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
                    TextButton(enabled = !busy, onClick = { run { list(it, directory) } }) { Text(stringResource(R.string.refresh)) }
                    TextButton(enabled = !busy, onClick = { chooseUpload.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.upload)) }
                }
                TextButton(enabled = !busy, onClick = {
                    fileName = ""
                    prompt = FileOperation.CREATE
                }) { Text(stringResource(R.string.new_folder)) }
                if (entries.isEmpty() && !busy && status.isEmpty()) Text(stringResource(R.string.empty_folder))
                LazyColumn(Modifier.heightIn(max = 315.dp)) {
                    items(entries, key = { it.name }) { entry ->
                        Column {
                            TextButton(enabled = !busy, onClick = {
                                if (entry.directory) run { list(it, pathFor(entry.name)) }
                                else run { remote ->
                                    val temporary = kotlin.io.path.createTempDirectory(
                                        context.cacheDir.toPath(), "download-",
                                    ).toFile()
                                    val local = File(temporary, "content")
                                    try {
                                        remote.download(pathFor(entry.name), local.path).requireSuccess()
                                        pendingDownload = local
                                        chooseDownload.launch(entry.name)
                                    } catch (failure: Exception) {
                                        pendingDownload = null
                                        temporary.deleteRecursively()
                                        throw failure
                                    }
                                }
                            }) {
                                Text(if (entry.directory) "${entry.name}/" else "${entry.name} · ${entry.size} bytes")
                            }
                            Row {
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
            if (request != null) TextButton(onClick = request::cancel) { Text(stringResource(R.string.cancel_transfer)) }
            else TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(R.string.close)) }
        },
    )

    prompt?.let { operation ->
        AlertDialog(
            title = { Text(operation.title) },
            text = {
                if (operation == FileOperation.DELETE) Text("Delete ${picked?.name}?")
                else OutlinedTextField(value = fileName, onValueChange = { fileName = it },
                    label = { Text(stringResource(R.string.name)) }, singleLine = true)
            },
            onDismissRequest = { prompt = null },
            confirmButton = {
                TextButton(enabled = operation == FileOperation.DELETE || fileName.isNotBlank(), onClick = {
                    val original = picked?.name
                    val name = fileName.trim()
                    prompt = null
                    run { remote ->
                        when (operation) {
                            FileOperation.CREATE -> remote.createDirectory(directory, name)
                            FileOperation.RENAME -> remote.rename(pathFor(checkNotNull(original)), name)
                            FileOperation.DELETE -> remote.delete(pathFor(checkNotNull(original)))
                        }.requireSuccess()
                        list(remote, directory)
                    }
                }) { Text(operation.title) }
            },
            dismissButton = { TextButton(onClick = { prompt = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private enum class FileOperation(val title: String) {
    CREATE("Create folder"), RENAME("Rename"), DELETE("Delete"),
}

private fun ContentResolver.filename(uri: Uri): String =
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }?.takeIf { it.isNotBlank() } ?: error("The document has no filename.")

private fun ChannelFileResult.requireSuccess(): ChannelFileResult {
    error?.let { throw java.io.IOException(it) }
    return this
}
