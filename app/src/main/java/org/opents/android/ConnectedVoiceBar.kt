package org.opents.android

import kotlin.math.roundToInt
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import uniffi.opents_core.Snapshot

@Composable
private fun LocalAudioButtons(model: ConnectionModel) {
    val mute = model.muteIntent
    var explainPause by remember(model, mute) { mutableStateOf(false) }
    val state = mute.blockedNotice?.let { stringResource(it) }
    val label = when {
        mute.pausedByPlayback -> R.string.voice_explain_pause
        mute.microphone && mute.output -> R.string.voice_unmute_keep_output
        mute.microphone -> R.string.local_unmute_microphone
        else -> R.string.local_mute_microphone
    }
    val tint = when {
        mute.microphone -> MaterialTheme.colorScheme.error
        mute.pausedByPlayback -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.60f)
        else -> LocalContentColor.current
    }
    IconButton(
        modifier = Modifier.semantics { if (state != null) stateDescription = state },
        onClick = {
            if (mute.pausedByPlayback) explainPause = true
            else model.setMicrophoneMuted(!mute.microphone)
        },
    ) {
        Icon(painterResource(mute.microphoneIcon), stringResource(label), tint = tint)
    }
    if (explainPause) {
        AlertDialog(
            onDismissRequest = { explainPause = false },
            title = { Text(stringResource(R.string.voice_output_paused)) },
            text = { Text(stringResource(R.string.voice_playback_pause_help)) },
            confirmButton = {
                TextButton(onClick = {
                    explainPause = false
                    model.setMicrophoneMuted(true)
                }) { Text(stringResource(R.string.voice_mute_mic_action)) }
            },
            dismissButton = {
                TextButton(onClick = { explainPause = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    IconButton(onClick = model::toggleOutput) {
        val icon = if (model.outputMuted) R.drawable.ic_voice_output_off else R.drawable.ic_voice_output
        val label = if (model.outputMuted) R.string.local_unmute_output else R.string.local_mute_output
        Icon(painterResource(icon), stringResource(label))
    }
}

@Composable
internal fun ConnectedVoiceBar(
    model: ConnectionModel,
    snapshot: Snapshot,
    shown: Boolean,
    locateRoom: () -> Unit,
    requestTalkPower: () -> Unit,
    showThreshold: () -> Unit,
    showRecordings: () -> Unit,
    showDiagnostics: () -> Unit,
) {
    val room = snapshot.rooms.firstOrNull { it.id == snapshot.currentRoom }
    val unavailable = when {
        snapshot.reconnecting -> R.string.reconnecting
        room == null -> R.string.voice_no_room
        !room.audioSupported -> R.string.unsupported_codec
        model.muteIntent.blocksSending -> model.muteIntent.blockedNotice
        model.manuallyAway -> R.string.talk_away
        !model.playbackEnabled -> R.string.voice_output_unavailable
        model.calibrating -> R.string.voice_calibrating
        !room.mayTransmit() -> R.string.tree_talk_power_required
        else -> null
    }
    var showAudioSettings by androidx.compose.runtime.saveable.rememberSaveable(model) { mutableStateOf(false) }
    if (showAudioSettings) MicrophoneTestScreen(model) { showAudioSettings = false }
    var showAudioMenu by remember { mutableStateOf(false) }

    DisposableEffect(model, shown) {
        model.setVoiceControlsVisible(shown)
        onDispose { model.setVoiceControlsVisible(false) }
    }

    DisposableEffect(model, snapshot.currentRoom, snapshot.audioGeneration, unavailable) {
        onDispose { model.voiceControlsDismissed() }
    }

    if (!shown) return

    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        // A long press near the gesture handle can invoke the system assistant even with a hidden navigation bar.
        val gestureSpace = WindowInsets.safeGestures.only(WindowInsetsSides.Bottom)
        Column(Modifier.fillMaxWidth().windowInsetsPadding(gestureSpace).padding(horizontal = 8.dp, vertical = 4.dp)) {
            val toolbar: @Composable (Boolean) -> Unit = { showRoomName ->
                CurrentRoomControl(
                    room?.name, showRoomName, model.manuallyAway || snapshot.confirmedTalkAway, locateRoom,
                )
                LocalAudioButtons(model)
                Box {
                    IconButton(onClick = { showAudioMenu = true }) {
                        Icon(
                            painterResource(if (model.recordingVoice) R.drawable.ic_voice_record else R.drawable.ic_voice_settings),
                            stringResource(if (model.recordingVoice) R.string.voice_controls_recording else R.string.voice_controls),
                            tint = if (model.recordingVoice) MaterialTheme.colorScheme.error else LocalContentColor.current,
                        )
                    }
                    DropdownMenu(expanded = showAudioMenu, onDismissRequest = { showAudioMenu = false }) {
                        for (mode in TransmissionMode.entries) {
                            val icon = when (mode) {
                                TransmissionMode.PUSH_TO_TALK -> R.drawable.ic_menu_press_key
                                TransmissionMode.VOICE_ACTIVATION -> R.drawable.ic_tree_wave
                                TransmissionMode.CONTINUOUS -> R.drawable.ic_tree_mic
                            }
                            val isSelected = model.transmissionMode == mode
                            DropdownMenuItem(
                                text = { Text(stringResource(mode.label)) },
                                leadingIcon = { Icon(painterResource(icon), contentDescription = null) },
                                trailingIcon = { RadioButton(selected = isSelected, onClick = null,
                                    modifier = Modifier.clearAndSetSemantics { }) },
                                modifier = Modifier.semantics {
                                    role = Role.RadioButton
                                    selected = isSelected
                                },
                                enabled = !snapshot.reconnecting && !model.calibrating,
                                onClick = { showAudioMenu = false; model.changeTransmissionMode(mode) },
                            )
                        }
                        if (model.transmissionMode == TransmissionMode.VOICE_ACTIVATION) {
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.activation_threshold, model.voiceThreshold.roundToInt())) },
                                leadingIcon = { Icon(painterResource(R.drawable.ic_menu_threshold), contentDescription = null) },
                                onClick = { showAudioMenu = false; showThreshold() },
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(stringResource(if (model.speakerRequested) R.string.system_audio_route else R.string.speaker_audio_route)) },
                            leadingIcon = {
                                val icon = if (model.speakerRequested) R.drawable.ic_voice_output_off else R.drawable.ic_voice_output
                                Icon(painterResource(icon), contentDescription = null)
                            },
                            enabled = !snapshot.reconnecting,
                            onClick = { showAudioMenu = false; model.toggleSpeakerRoute() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.audio_settings)) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_voice_settings), contentDescription = null) },
                            onClick = { showAudioMenu = false; showAudioSettings = true },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.voice_recordings)) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_voice_record), contentDescription = null) },
                            onClick = { showAudioMenu = false; showRecordings() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.voice_diagnostics)) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_menu_diagnostics), contentDescription = null) },
                            onClick = { showAudioMenu = false; showDiagnostics() },
                        )
                    }
                }
            }
            val actions: @Composable RowScope.() -> Unit = {
                val action = Modifier.weight(1f).heightIn(min = 48.dp)
                if (unavailable == R.string.tree_talk_power_required) {
                    val pending = snapshot.selfMember()?.talkPowerRequest != null
                    FilledTonalButton(
                        modifier = action, enabled = !model.talkGroups.held,
                        onClick = { if (pending) model.requestTalkPower(null) else requestTalkPower() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(if (pending) R.string.tree_talk_requested else R.string.request_talk_power),
                                textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
                            if (pending) Text(stringResource(R.string.cancel_talk_power_request),
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                } else if (model.transmissionMode == TransmissionMode.PUSH_TO_TALK) {
                    PushToTalk(model, unavailable, action)
                } else if (model.transmissionMode == TransmissionMode.VOICE_ACTIVATION) {
                    VoiceActivationStatus(model, unavailable, action)
                } else {
                    ContinuousTransmission(model, unavailable, action)
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stack = maxWidth < 320.dp || LocalDensity.current.fontScale >= 1.3f
                val showRoomName = maxWidth >= 460.dp
                if (stack) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically) { toolbar(showRoomName) }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = actions)
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        toolbar(showRoomName)
                        Spacer(Modifier.width(8.dp))
                        actions()
                    }
                }
            }
        }
    }
}

@Composable
private fun CurrentRoomControl(name: String?, showName: Boolean, away: Boolean, onClick: () -> Unit) {
    val description = if (name == null) stringResource(R.string.tree_locate)
    else stringResource(R.string.tree_locate_named, name)
    val icon = if (away) R.drawable.ic_tree_away else R.drawable.ic_voice_current_room
    val awayStatus = stringResource(R.string.tree_away)
    val status = Modifier.semantics {
        contentDescription = description
        if (away) stateDescription = awayStatus
    }
    if (!showName || name.isNullOrBlank()) {
        IconButton(onClick = onClick, enabled = name != null, modifier = status) {
            Icon(painterResource(icon), contentDescription = null)
        }
    } else {
        TextButton(
            onClick = onClick,
            modifier = Modifier.widthIn(max = 168.dp).heightIn(min = 48.dp).then(status),
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            Icon(painterResource(icon), contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(name, Modifier.clearAndSetSemantics { }, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun VoiceActivationStatus(model: ConnectionModel, unavailable: Int?, modifier: Modifier) {
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    var requested by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var granted by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    androidx.lifecycle.compose.LifecycleResumeEffect(context) {
        granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        onPauseOrDispose { }
    }
    LaunchedEffect(unavailable, granted) {
        if (unavailable == null && !granted && !requested) {
            requested = true
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    if (unavailable == null && !granted) {
        TextButton(modifier = modifier, onClick = {
            if (activity != null && requested && !activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", context.packageName, null)))
            } else permission.launch(Manifest.permission.RECORD_AUDIO)
        }) { VoiceBarLabel(stringResource(R.string.voice_allow_microphone)) }
    } else if (unavailable == null && model.captureFailed && !model.talkGroups.held) {
        TextButton(modifier = modifier, onClick = model::retryVoiceActivation) {
            VoiceBarLabel(stringResource(R.string.voice_retry_capture))
        }
    } else {
        val label = when {
            unavailable != null -> unavailable
            model.locallySpeaking -> R.string.talking
            model.sharingMicrophone -> R.string.voice_activation
            else -> R.string.voice_input_idle
        }
        val status = stringResource(label)
        Box(modifier.semantics { contentDescription = status }, contentAlignment = Alignment.Center) {
            VoiceBarLabel(
                stringResource(if (unavailable == null) label else R.string.voice_activation),
                unavailable, status, hideTextFromSemantics = true,
            )
        }
    }
}

@Composable
private fun ContinuousTransmission(model: ConnectionModel, unavailable: Int?, modifier: Modifier) {
    val context = LocalContext.current
    val active = model.sharingMicrophone
    val available by rememberUpdatedState(unavailable == null && !model.talkGroups.held)
    val requestPermission = rememberSpeechPermissionRequest()
    val action = stringResource(if (active) R.string.voice_stop_talk else R.string.voice_start_continuous)
    val reason = if (active) null else unavailable
    val status = reason?.let { stringResource(it) }
    Button(
        modifier = modifier.semantics {
            contentDescription = action
            if (status != null) stateDescription = status
        },
        enabled = available || active,
        colors = if (active) {
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
        } else ButtonDefaults.buttonColors(),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        onClick = {
            when {
                active -> model.endTalk()
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ->
                    model.beginTalk()
                else -> requestPermission()
            }
        },
    ) {
        VoiceBarLabel(action, reason, status, hideTextFromSemantics = true)
    }
}

@Composable
private fun PushToTalk(model: ConnectionModel, unavailable: Int?, modifier: Modifier) {
    val context = LocalContext.current
    val requestPermission = rememberSpeechPermissionRequest()
    val active = model.sharingMicrophone
    val allowed by rememberUpdatedState(unavailable == null && !model.talkGroups.held)
    val hasPermission = { context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val colors = MaterialTheme.colorScheme
    val speaking = active && model.locallySpeaking
    val label = when {
        unavailable != null -> unavailable
        speaking -> R.string.talking
        active -> R.string.voice_ready_to_talk
        else -> R.string.hold_to_talk
    }
    val controlName = stringResource(R.string.voice_talk_control)
    val status = stringResource(label)
    val startAction = stringResource(R.string.voice_start_talk)
    val stopAction = stringResource(R.string.voice_stop_talk)
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = when {
            !allowed -> colors.surfaceContainerHighest
            speaking -> colors.errorContainer
            active -> colors.secondaryContainer
            else -> colors.primary
        },
        contentColor = when {
            !allowed -> colors.onSurfaceVariant
            speaking -> colors.onErrorContainer
            active -> colors.onSecondaryContainer
            else -> colors.onPrimary
        },
        modifier = modifier.pointerInput(model) {
            detectTapGestures(onPress = {
                if (!allowed) return@detectTapGestures
                if (!hasPermission()) {
                    if (allowed) requestPermission()
                } else {
                    if (!model.beginTalk()) return@detectTapGestures
                    try {
                        tryAwaitRelease()
                    } finally {
                        model.endTalk()
                    }
                }
            })
        }.semantics(mergeDescendants = true) {
            role = Role.Button
            contentDescription = controlName
            stateDescription = status
            if (!allowed && !active) disabled()
            else onClick(label = if (active) stopAction else startAction) {
                when {
                    active -> { model.endTalk(); true }
                    hasPermission() -> model.beginTalk()
                    else -> { requestPermission(); true }
                }
            }
        },
    ) {
        Box(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            VoiceBarLabel(
                if (unavailable == null) status else stringResource(R.string.hold_to_talk),
                unavailable, status, hideTextFromSemantics = true,
            )
        }
    }
}

@Composable
private fun VoiceBarLabel(
    fallback: String,
    reason: Int? = null,
    fullReason: String? = null,
    hideTextFromSemantics: Boolean = false,
) {
    val style = MaterialTheme.typography.labelLarge
    val labelModifier = if (hideTextFromSemantics) Modifier.clearAndSetSemantics {} else Modifier
    BoxWithConstraints(contentAlignment = Alignment.Center) {
        val label = if (reason != null && fullReason != null) {
            val compact = when (reason) {
                R.string.voice_output_paused -> stringResource(R.string.voice_output_muted_short)
                R.string.voice_both_muted -> stringResource(R.string.voice_both_muted_short)
                R.string.voice_output_unavailable -> stringResource(R.string.voice_output_unavailable_short)
                R.string.tree_talk_power_required -> stringResource(R.string.voice_talk_power_short)
                R.string.voice_calibrating -> stringResource(R.string.voice_calibrating_short)
                else -> fullReason
            }
            val measurer = rememberTextMeasurer()
            val width = Constraints(maxWidth = constraints.maxWidth)
            fun fits(text: String) = !measurer.measure(
                text, style = style, softWrap = false, maxLines = 1, constraints = width,
            ).didOverflowWidth
            when {
                fits(fullReason) -> fullReason
                compact != fullReason && fits(compact) -> compact
                reason == R.string.voice_output_paused || reason == R.string.voice_both_muted ||
                    reason == R.string.talk_microphone_muted -> compact
                else -> fallback
            }
        } else fallback
        Text(label, labelModifier, style = style, textAlign = TextAlign.Center,
            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}
