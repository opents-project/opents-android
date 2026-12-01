package org.opents.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun RecordingControls(model: ConnectionModel, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var entries by remember { mutableStateOf(emptyList<File>()) }
    var export by remember { mutableStateOf<File?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
        val source = export
        if (uri != null && source != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val destination = context.contentResolver.openOutputStream(uri) ?: error("Cannot save the recording.")
                    destination.use { output -> source.inputStream().use { it.copyTo(output) } }
                }
                status = context.getString(R.string.recording_exported)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                status = failure.localizedMessage
            }
        }
    }
    LaunchedEffect(model) {
        while (true) {
            entries = withContext(Dispatchers.IO) { model.recordings() }
            delay(600)
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.voice_recordings)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (model.recordingVoice) Text(stringResource(R.string.voice_recording_active))
                if (model.outputMuted) Text(stringResource(R.string.unmute_for_recording))
                status?.let { Text(it) }
                entries.forEach { file ->
                    TextButton(onClick = { export = file; choose.launch(file.name) }) { Text(file.name) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !model.recordingPending && !model.outputMuted, onClick = {
                if (model.recordingVoice) model.stopRecording() else model.startRecording()
            }) { Text(stringResource(if (model.recordingVoice) R.string.stop_recording else R.string.start_recording)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
    )
}
