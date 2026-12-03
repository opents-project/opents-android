package org.opents.android

import kotlin.math.roundToInt
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import uniffi.opents_core.Snapshot

@Composable
internal fun ConnectionAudioButtons(model: ConnectionModel, enabled: Boolean, server: String? = null) {
    val description: @Composable (Int) -> String = { action ->
        if (server == null) stringResource(action)
        else stringResource(R.string.connection_audio_action, server, stringResource(action))
    }
    IconButton(onClick = model::toggleMicrophoneMute, enabled = enabled) {
        val label = if (model.microphoneMuted) R.string.tree_enable_mic else R.string.mute_microphone
        Icon(painterResource(if (model.microphoneMuted) R.drawable.ic_tree_mic_off else R.drawable.ic_tree_mic),
            description(label), tint = if (model.microphoneMuted) MaterialTheme.colorScheme.error else LocalContentColor.current)
    }
    IconButton(onClick = model::toggleOutput, enabled = enabled) {
        val icon = if (model.outputMuted) R.drawable.ic_voice_output_off else R.drawable.ic_voice_output
        val label = if (model.outputMuted) R.string.unmute_output else R.string.mute_output
        Icon(painterResource(icon), description(label))
    }
}

@Composable
internal fun ConnectedVoiceBar(
    model: ConnectionModel,
    snapshot: Snapshot,
    locateChannel: () -> Unit,
    showThreshold: () -> Unit,
    showRecordings: () -> Unit,
    showDiagnostics: () -> Unit,
) {
    val room = snapshot.rooms.firstOrNull { it.id == snapshot.currentChannel }
    val unavailable = when {
        snapshot.reconnecting -> R.string.reconnecting
        room == null -> R.string.voice_no_channel
        !room.audioSupported -> R.string.unsupported_codec
        model.microphoneMuted -> R.string.tree_mic_muted
        model.outputMuted -> R.string.voice_output_paused
        !model.playbackEnabled -> R.string.voice_output_unavailable
        model.calibrating -> R.string.voice_calibrating
        !room.mayTransmit() -> R.string.tree_talk_power_required
        else -> null
    }
    val targets = model.whisperChannels.values + model.whisperMembers.values
    val whisper = targets.isNotEmpty()
    val activeTargets = remember(snapshot, model.whisperChannels, model.whisperMembers) { model.activeWhisperTargets(snapshot) }
    var showAudioMenu by remember { mutableStateOf(false) }
    var showWhisperTargets by remember(model, snapshot.serverKey, snapshot.identityUid, snapshot.audioGeneration, whisper) {
        mutableStateOf(false)
    }
    if (showWhisperTargets && whisper) {
        val availableChannels = activeTargets?.channels.orEmpty().toSet()
        val availableMembers = activeTargets?.clientUids.orEmpty().toSet()
        val enabled = !snapshot.reconnecting
        AlertDialog(
            onDismissRequest = { showWhisperTargets = false },
            title = { Text(stringResource(R.string.saved_whisper_targets)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    for ((id, name) in model.whisperChannels) item(key = "channel:$id") {
                        SavedWhisperTarget(name, R.string.channel, id in availableChannels, enabled) {
                            model.removeWhisperTarget(snapshot, id, null)
                        }
                    }
                    for ((uid, name) in model.whisperMembers) item(key = "member:$uid") {
                        SavedWhisperTarget(name, R.string.whisper_target_member, uid in availableMembers, enabled) {
                            model.removeWhisperTarget(snapshot, null, uid)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showWhisperTargets = false }) { Text(stringResource(R.string.close)) }
            },
            dismissButton = {
                TextButton(enabled = enabled, onClick = {
                    model.clearWhisperTargets(snapshot)
                    showWhisperTargets = false
                }) { Text(stringResource(R.string.clear)) }
            },
        )
    }

    DisposableEffect(model) {
        model.setVoiceControlsVisible(true)
        onDispose { model.setVoiceControlsVisible(false) }
    }

    DisposableEffect(model, snapshot.currentChannel, snapshot.audioGeneration, unavailable) {
        onDispose { model.endTalk() }
    }

    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        // A long press near the gesture handle can invoke the system assistant even with a hidden navigation bar.
        val gestureSpace = WindowInsets.safeGestures.only(WindowInsetsSides.Bottom)
        Column(Modifier.fillMaxWidth().windowInsetsPadding(gestureSpace).padding(horizontal = 8.dp, vertical = 4.dp)) {
            if (whisper) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.whisper_targets, targets.joinToString()),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = { showWhisperTargets = true }) {
                        Text(stringResource(R.string.manage_whisper_targets),
                            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            val toolbar: @Composable (Boolean) -> Unit = { showChannelName ->
                CurrentChannelControl(room?.name, showChannelName, locateChannel)
                ConnectionAudioButtons(model, enabled = !snapshot.reconnecting)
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
                            DropdownMenuItem(
                                text = { Text(stringResource(mode.label)) },
                                trailingIcon = { RadioButton(selected = model.transmissionMode == mode, onClick = null) },
                                enabled = !snapshot.reconnecting && !model.calibrating,
                                onClick = { showAudioMenu = false; model.changeTransmissionMode(mode) },
                            )
                        }
                        if (model.transmissionMode == TransmissionMode.VOICE_ACTIVATION) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.activation_threshold, model.voiceThreshold.roundToInt())) },
                                onClick = { showAudioMenu = false; showThreshold() },
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(stringResource(if (model.speakerRequested) R.string.system_audio_route else R.string.speaker_audio_route)) },
                            enabled = !snapshot.reconnecting,
                            onClick = { showAudioMenu = false; model.toggleSpeakerRoute() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.block_whispers)) },
                            trailingIcon = { Checkbox(checked = model.whispersBlocked, onCheckedChange = null) },
                            onClick = { showAudioMenu = false; model.toggleWhispersBlocked() },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.voice_recordings)) },
                            onClick = { showAudioMenu = false; showRecordings() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.voice_diagnostics)) },
                            onClick = { showAudioMenu = false; showDiagnostics() },
                        )
                    }
                }
            }
            val actions: @Composable RowScope.() -> Unit = {
                val action = Modifier.weight(1f).heightIn(min = 48.dp)
                if (whisper) {
                    PushToTalk(model, true, unavailable ?: R.string.tree_targets_unavailable.takeIf { activeTargets == null }, Modifier.size(48.dp))
                    Spacer(Modifier.width(4.dp))
                }
                if (model.transmissionMode == TransmissionMode.PUSH_TO_TALK) {
                    PushToTalk(model, false, unavailable, action)
                } else if (model.transmissionMode == TransmissionMode.VOICE_ACTIVATION) {
                    VoiceActivationStatus(model, unavailable, action)
                } else {
                    ContinuousTransmission(model, unavailable, action)
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stack = maxWidth < (if (whisper) 360.dp else 320.dp) || LocalDensity.current.fontScale >= 1.3f
                val showChannelName = maxWidth >= (if (whisper) 520.dp else 460.dp)
                if (stack) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically) { toolbar(showChannelName) }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = actions)
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        toolbar(showChannelName)
                        Spacer(Modifier.width(8.dp))
                        actions()
                    }
                }
            }
        }
    }
}

@Composable
private fun CurrentChannelControl(name: String?, showName: Boolean, onClick: () -> Unit) {
    val description = if (name == null) stringResource(R.string.tree_locate)
    else stringResource(R.string.tree_locate_named, name)
    if (!showName || name.isNullOrBlank()) {
        IconButton(onClick = onClick, enabled = name != null) {
            Icon(painterResource(R.drawable.ic_voice_current_channel), description)
        }
    } else {
        TextButton(
            onClick = onClick,
            modifier = Modifier.widthIn(max = 168.dp).heightIn(min = 48.dp)
                .semantics { contentDescription = description },
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            Icon(painterResource(R.drawable.ic_voice_current_channel), contentDescription = null)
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
    } else if (unavailable == null && model.captureFailed && !model.whisperHeld) {
        TextButton(modifier = modifier, onClick = model::retryVoiceActivation) {
            VoiceBarLabel(stringResource(R.string.voice_retry_capture))
        }
    } else {
        val label = when {
            unavailable != null -> unavailable
            model.transmittingWhisper -> R.string.voice_whispering
            model.whisperHeld -> R.string.voice_whisper_paused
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
    val active = model.sharingMicrophone && !model.transmittingWhisper
    val available by rememberUpdatedState(unavailable == null && !(model.sharingMicrophone && model.transmittingWhisper))
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it && available) model.beginTalk()
    }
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
                else -> permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
    ) {
        VoiceBarLabel(action, reason, status, hideTextFromSemantics = true)
    }
}

@Composable
private fun PushToTalk(model: ConnectionModel, whisper: Boolean, unavailable: Int?, modifier: Modifier) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val active = if (whisper) model.whisperHeld else model.sharingMicrophone && !model.transmittingWhisper
    val allowed by rememberUpdatedState(unavailable == null && (!model.sharingMicrophone || active ||
        (whisper && model.transmissionMode == TransmissionMode.VOICE_ACTIVATION)))
    val silenceChannelWhilePressed by rememberUpdatedState(whisper &&
        model.transmissionMode == TransmissionMode.VOICE_ACTIVATION && unavailable == R.string.tree_targets_unavailable)
    fun begin(accessible: Boolean = false) = if (whisper) model.beginWhisperHold(accessible) else model.beginTalk()
    fun end() = if (whisper) model.endWhisperHold() else model.endTalk()
    DisposableEffect(model, whisper) {
        onDispose { if (whisper) model.endWhisperHold() }
    }
    val hasPermission = { context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val colors = MaterialTheme.colorScheme
    val speaking = active && !whisper && model.locallySpeaking
    val label = when {
        unavailable != null -> unavailable
        active && whisper && model.transmittingWhisper -> R.string.voice_whispering
        active && whisper -> R.string.voice_whisper_paused
        whisper -> R.string.hold_to_whisper
        speaking -> R.string.talking
        active -> R.string.voice_ready_to_talk
        else -> R.string.hold_to_talk
    }
    val controlName = stringResource(if (whisper) R.string.voice_whisper_control else R.string.voice_talk_control)
    val status = stringResource(label)
    val startAction = stringResource(if (whisper) R.string.voice_start_whisper else R.string.voice_start_talk)
    val stopAction = stringResource(if (whisper) R.string.voice_stop_whisper else R.string.voice_stop_talk)
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = when {
            !allowed -> colors.surfaceContainerHighest
            speaking || (active && whisper) -> colors.errorContainer
            active -> colors.secondaryContainer
            else -> colors.primary
        },
        contentColor = when {
            !allowed -> colors.onSurfaceVariant
            speaking || (active && whisper) -> colors.onErrorContainer
            active -> colors.onSecondaryContainer
            else -> colors.onPrimary
        },
        modifier = modifier.pointerInput(model, whisper) {
            detectTapGestures(onPress = {
                if (!allowed && !silenceChannelWhilePressed) return@detectTapGestures
                if (!hasPermission()) {
                    if (allowed) permission.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                    if (!begin()) return@detectTapGestures
                    try {
                        tryAwaitRelease()
                    } finally {
                        end()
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
                    active -> { end(); true }
                    hasPermission() -> begin(accessible = true)
                    else -> { permission.launch(Manifest.permission.RECORD_AUDIO); true }
                }
            }
        },
    ) {
        Box(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            if (whisper) Icon(painterResource(R.drawable.ic_voice_ear), null)
            else VoiceBarLabel(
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
                else -> fallback
            }
        } else fallback
        Text(label, labelModifier, style = style, textAlign = TextAlign.Center,
            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SavedWhisperTarget(name: String, kind: Int, available: Boolean, enabled: Boolean, remove: () -> Unit) {
    ListItem(
        headlineContent = { Text(name) },
        supportingContent = {
            Column {
                Text(stringResource(kind))
                if (!available) Text(stringResource(R.string.whisper_target_unavailable))
            }
        },
        trailingContent = {
            val removeLabel = stringResource(R.string.whisper_remove_named_target, name)
            TextButton(enabled = enabled, onClick = remove, modifier = Modifier.semantics {
                contentDescription = removeLabel
            }) { Text(stringResource(R.string.remove), Modifier.clearAndSetSemantics {}) }
        },
    )
}
