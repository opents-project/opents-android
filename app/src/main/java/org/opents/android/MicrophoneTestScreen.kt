package org.opents.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import org.opents.android.MicrophoneTest.State

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MicrophoneTestScreen(model: ConnectionModel, close: () -> Unit) {
    val test = model.microphoneTest
    val context = LocalContext.current
    var permissionInFlight by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionInFlight = false
        test.permissionResult(granted)
    }
    DisposableEffect(test) {
        onDispose { test.stop() }
    }
    val dismiss = { test.stop(); close() }

    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                topBar = {
                    TopAppBar(
                        title = { Text(stringResource(R.string.microphone_test)) },
                        navigationIcon = {
                            IconButton(onClick = dismiss) {
                                Icon(painterResource(R.drawable.ic_mail_back), stringResource(R.string.close))
                            }
                        },
                    )
                },
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                    Column(
                        Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        when (test.state) {
                            State.IDLE, State.FAILED -> {
                                if (test.state == State.FAILED) {
                                    Text(stringResource(test.failure), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                        color = MaterialTheme.colorScheme.error)
                                }
                                Button(enabled = !permissionInFlight, onClick = {
                                    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                        test.start()
                                    } else if (test.requestPermission()) {
                                        permissionInFlight = true
                                        request.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                }) { Text(stringResource(R.string.microphone_test_start)) }
                                if (test.state == State.FAILED && test.failure == R.string.microphone_test_permission_denied) {
                                    TextButton(onClick = {
                                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null)))
                                    }) { Text(stringResource(R.string.microphone_test_settings)) }
                                }
                            }
                            State.REQUESTING, State.STARTING, State.WAITING_FOR_INPUT, State.STOPPING -> {
                                val label = when (test.state) {
                                    State.REQUESTING -> R.string.microphone_test_requesting
                                    State.STARTING -> R.string.microphone_test_starting
                                    State.WAITING_FOR_INPUT -> R.string.microphone_test_waiting
                                    else -> R.string.microphone_test_stopping
                                }
                                Row(verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                    Text(stringResource(label), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                                }
                                if (test.state != State.STOPPING) TextButton(onClick = test::stop) {
                                    Text(stringResource(R.string.cancel))
                                }
                            }
                            State.RUNNING -> {
                                MicrophoneMeter(test.reading, test.inputName)
                                if (test.echoCancellation != EchoCancellation.IDLE) {
                                    Text(stringResource(test.echoCancellation.label),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                Button(enabled = test.reading != null, onClick = test::playRecent) {
                                    Text(stringResource(R.string.microphone_test_play_recent))
                                }
                                TextButton(onClick = test::stop) { Text(stringResource(R.string.microphone_test_stop)) }
                            }
                            State.PLAYING -> {
                                Text(stringResource(R.string.microphone_test_playing),
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                                Button(onClick = test::stop) { Text(stringResource(R.string.microphone_test_stop_playback)) }
                            }
                        }
                        Text(stringResource(R.string.microphone_test_local_only),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun MicrophoneMeter(reading: MicrophoneReading?, inputName: String?) {
    inputName?.let { Text(stringResource(R.string.microphone_test_device, it)) }
    val label = stringResource(R.string.microphone_test_level)
    val level = reading?.let { stringResource(R.string.microphone_test_dbfs, it.dbfs.roundToInt()) }
        ?: stringResource(R.string.microphone_test_waiting)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Text(level)
    }
    LinearProgressIndicator(
        progress = { ((reading?.dbfs ?: -90f) + 90f) / 90f },
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
    )
    if (reading?.onlyZeros == true) {
        Text(stringResource(R.string.microphone_test_zeros), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
