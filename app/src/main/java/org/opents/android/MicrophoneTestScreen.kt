package org.opents.android

import android.media.AudioDeviceInfo
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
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
                        title = { Text(stringResource(R.string.audio_settings)) },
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
                        AudioSettingsControls(model)
                        HorizontalDivider()
                        AudioSectionTitle(R.string.microphone_test)
                        when (test.state) {
                            State.IDLE, State.FAILED -> {
                                if (test.state == State.FAILED) {
                                    Text(stringResource(test.failure), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                        color = MaterialTheme.colorScheme.error)
                                }
                                Button(enabled = model.canTestMicrophone && !permissionInFlight, onClick = {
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
                                if (test.playbackFailed) {
                                    Text(stringResource(R.string.microphone_test_playback_failed), color = MaterialTheme.colorScheme.error)
                                }
                                if (test.playing) {
                                    Button(onClick = test::stopPlayback) { Text(stringResource(R.string.microphone_test_stop_playback)) }
                                } else {
                                    Button(enabled = test.reading != null, onClick = test::playRecent) {
                                        Text(stringResource(R.string.microphone_test_play_recent))
                                    }
                                }
                                TextButton(onClick = test::stop) { Text(stringResource(R.string.microphone_test_stop)) }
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

@Composable
private fun AudioSectionTitle(label: Int) {
    Text(stringResource(label), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun AudioRouteOption.displayName(): String = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> stringResource(routeLabel(type))
    else -> label.ifBlank { stringResource(routeLabel(type)) }
}

@Composable
private fun AudioSettingsControls(model: ConnectionModel) {
    val audio = model.audioDevice
    val sounds = RoomSounds.get(LocalContext.current)
    val standard = audio.inputMode == AudioInputMode.STANDARD
    val gain = if (model.microphoneTest.busy) model.microphoneTest.automaticGainState else model.automaticGainState
    val default = stringResource(R.string.audio_system_default)
    AudioSectionTitle(R.string.audio_input)
    val modes = AudioInputMode.entries.map {
        it to stringResource(if (it == AudioInputMode.STANDARD) R.string.audio_mode_standard else R.string.audio_mode_call)
    }
    AudioChoice(R.string.audio_input_mode, modes.first { it.first == audio.inputMode }.second, modes, audio::setInputMode)
    if (standard) {
        val inputs = audio.routes.inputs
        val choices = listOf(null to default) + inputs.map { it.key to it.displayName() }
        AudioChoice(R.string.audio_input_device, choices.firstOrNull { it.first == audio.preferredInputKey }?.second
            ?: stringResource(R.string.audio_preferred_unavailable), choices, audio::setPreferredInput)
    } else if (gain == AutomaticGainState.ENABLED || gain == AutomaticGainState.DISABLED) {
        AudioSwitch(R.string.audio_gain, R.string.audio_gain_description, gain == AutomaticGainState.ENABLED, audio::setAutomaticGain)
    } else if (gain == AutomaticGainState.IDLE) {
        Text(stringResource(R.string.audio_check_gain), style = MaterialTheme.typography.bodySmall)
    }

    HorizontalDivider()
    AudioSectionTitle(R.string.audio_output)
    val routes = audio.routes
    val choices = listOf(null to default) + routes.communicationDevices.map { it.key to it.displayName() }
    var routeFailed by remember { mutableStateOf(false) }
    val selected = if (audio.speakerRequested) stringResource(R.string.route_speaker)
        else choices.firstOrNull { it.first == audio.communicationDeviceKey }?.second ?: stringResource(R.string.audio_preferred_unavailable)
    AudioChoice(R.string.audio_communication_device, selected, choices) { routeFailed = !audio.setCommunicationDevice(it) }
    if (routeFailed) Text(stringResource(R.string.speaker_route_failed), color = MaterialTheme.colorScheme.error)
    routes.communicationDevice?.let {
        Text(stringResource(R.string.audio_current_output, it.displayName()), style = MaterialTheme.typography.bodySmall)
    }
    val volumeLabel = stringResource(R.string.audio_playback_volume)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(volumeLabel)
        Text(stringResource(R.string.audio_volume_percent, (audio.playbackVolume * 100).roundToInt()))
    }
    Slider(value = audio.playbackVolume, onValueChange = audio::setPlaybackVolume,
        modifier = Modifier.semantics { contentDescription = volumeLabel })
    AudioSwitch(R.string.audio_duck, R.string.audio_duck_description, audio.reduceOtherApps, audio::setReduceOtherApps)
    if (audio.reduceOtherApps) {
        AudioSwitch(R.string.audio_duck_adaptive, R.string.audio_duck_adaptive_description, audio.adaptiveDucking, audio::setAdaptiveDucking)
    }
    AudioSwitch(
        R.string.audio_intercom_sounds, R.string.audio_intercom_sounds_description,
        sounds.intercomSoundsEnabled, sounds::setIntercomEnabled,
    )
}

@Composable
private fun AudioSwitch(label: Int, description: Int, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(label))
            Text(stringResource(description), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = enabled, onCheckedChange = null)
    }
}

@Composable
private fun <T> AudioChoice(label: Int, current: String, choices: List<Pair<T, String>>, change: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(onClick = { expanded = true }) { Text(current) }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                for ((value, name) in choices) {
                    DropdownMenuItem(text = { Text(name) }, onClick = { expanded = false; change(value) })
                }
            }
        }
    }
}
