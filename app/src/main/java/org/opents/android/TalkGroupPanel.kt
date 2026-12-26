package org.opents.android

import android.Manifest
import android.content.pm.PackageManager
import android.view.HapticFeedbackConstants
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val HOLD_ONLY_ACTIVATION_MILLIS = 150L

internal fun talkBlockedNotice(reconnecting: Boolean, microphoneMuted: Boolean, outputMuted: Boolean): Int? = when {
    reconnecting -> R.string.reconnecting
    else -> VoiceMuteIntent(microphoneMuted, outputMuted).blockedNotice
}

private val talkEditorGroupSaver = Saver<TalkGroup?, String>(
    save = { group -> encodeTalkGroups(listOfNotNull(group)) },
    restore = { decodeTalkGroups(it).singleOrNull() },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TalkGroupPanel(
    owner: ConnectionModel, models: List<ConnectionModel>, fullScreen: Boolean, toggleFullScreen: () -> Unit,
) {
    val groups = owner.talkGroups
    val history = groups.history
    var editor by rememberSaveable(stateSaver = talkEditorGroupSaver) { mutableStateOf<TalkGroup?>(null) }
    var filter by remember { mutableStateOf(false) }
    var clear by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    val visibleClips = remember(history.clips, groups.filters, groups.showOwnHistory) {
        if (!groups.hasSenderFilters) history.clips
        else history.clips.filter { it.matchesSenderFilter(groups.filters, groups.showOwnHistory) }
    }
    LaunchedEffect(history.playing, visibleClips) {
        val playing = history.playing
        if (playing != null && visibleClips.none { it.id == playing }) history.stop()
    }
    DisposableEffect(owner) {
        onDispose {
            groups.cancel(owner)
            history.stop()
        }
    }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) {
        if (!focused) {
            groups.cancel(owner)
            history.stop()
        }
    }
    val reconnecting = owner.snapshot?.reconnecting == true
    val blockedNotice = talkBlockedNotice(reconnecting, owner.microphoneMuted, owner.outputMuted)
    val requestPermission = rememberSpeechPermissionRequest()
    if (fullScreen) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeGestures.only(WindowInsetsSides.Bottom))) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = toggleFullScreen) {
                    Icon(painterResource(R.drawable.ic_talk_fullscreen_exit), stringResource(R.string.talk_exit_fullscreen))
                }
                // Reserve the badge width even when empty so an incoming poke cannot resize
                // the pads under a held finger. Keep the exit button in its usual position.
                val hasPokes = owner.pokes.entries.isNotEmpty()
                PokeButton(owner.pokes)
                val pauseNotice = when (owner.transmissionMode) {
                    TransmissionMode.VOICE_ACTIVATION -> R.string.talk_room_paused_automatic
                    TransmissionMode.CONTINUOUS -> R.string.talk_room_paused_continuous
                    TransmissionMode.PUSH_TO_TALK -> R.string.talk_room_paused
                }
                Text(stringResource(pauseNotice), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!hasPokes) Spacer(Modifier.width(48.dp))
            }
            TalkButtons(groups.groups, owner, models, blockedNotice, requestPermission, fullScreen = true)
        }
        return
    }
    val soleServer = singleConnectedTalkServer(models.mapNotNull { model ->
        val state = model.snapshot ?: return@mapNotNull null
        state.connectedChatAccount()?.server?.let { it to state.server }
    })
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.talk_history),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (groups.groups.isNotEmpty()) {
                Box {
                    val canManage = !groups.held || groups.latchedGroupId != null
                    val openMenu = {
                        groups.cancel(owner)
                        manage = true
                    }
                    if (LocalDensity.current.fontScale > 1.2f) {
                        IconButton(onClick = openMenu, enabled = canManage) {
                            Icon(painterResource(R.drawable.ic_home_more), stringResource(R.string.talk_manage_short))
                        }
                    } else {
                        TextButton(onClick = openMenu, enabled = canManage) {
                            Text(stringResource(R.string.talk_manage_short))
                        }
                    }
                    DropdownMenu(expanded = manage, onDismissRequest = { manage = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.talk_new)) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_home_add), contentDescription = null) },
                            onClick = {
                                manage = false
                                editor = TalkGroup(UUID.randomUUID().toString(), "", emptyList())
                            },
                        )
                        HorizontalDivider()
                        for (group in groups.groups) {
                            DropdownMenuItem(text = { Text(group.name) }, onClick = {
                                manage = false
                                editor = group
                            })
                        }
                    }
                }
                IconButton(onClick = toggleFullScreen) {
                    Icon(
                        painterResource(R.drawable.ic_talk_fullscreen),
                        stringResource(R.string.talk_enter_fullscreen),
                    )
                }
            }
            val filtered = groups.hasSenderFilters
            IconButton(
                onClick = { filter = true },
                enabled = !groups.held,
                modifier = Modifier.semantics { selected = filtered },
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = if (filtered) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                    contentColor = if (filtered) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) {
                Icon(painterResource(R.drawable.ic_talk_filter),
                    stringResource(R.string.talk_filter))
            }
            if (history.clips.isNotEmpty()) {
                IconButton(onClick = { clear = true }, enabled = !groups.held) {
                    Icon(painterResource(R.drawable.ic_talk_delete), stringResource(R.string.talk_clear))
                }
            }
        }
        if (groups.mutedSenders.isNotEmpty()) {
            TextButton(onClick = { filter = true }, enabled = !groups.held, modifier = Modifier.padding(start = 8.dp)) {
                Icon(painterResource(R.drawable.ic_voice_output_off), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.talk_muted_count, groups.mutedSenders.size))
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (visibleClips.isEmpty()) item {
                val filteredOut = history.clips.isNotEmpty() && groups.hasSenderFilters
                Text(stringResource(if (filteredOut) R.string.talk_filtered_empty else R.string.talk_empty),
                    Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (filteredOut) TextButton(onClick = groups::clearSenderFilters) {
                    Text(stringResource(R.string.talk_clear_sender_filter))
                }
            }
            items(visibleClips, key = { it.id }) { clip ->
                TalkClipBubble(clip, soleServer, history.playing == clip.id) { history.play(clip) }
            }
        }
        if (history.failed) {
            Text(stringResource(R.string.talk_history_failed), Modifier.padding(horizontal = 12.dp),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            if (groups.groups.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Button(
                        onClick = { editor = TalkGroup(UUID.randomUUID().toString(), "", emptyList()) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_home_add), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.talk_new), textAlign = TextAlign.Center)
                    }
                }
            } else {
                Column {
                    if (blockedNotice != null && !reconnecting) {
                        Text(
                            stringResource(blockedNotice),
                            Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TalkButtons(groups.groups, owner, models, blockedNotice, requestPermission, fullScreen = false)
                }
            }
        }
    }
    editor?.let { group ->
        var serverGroups by remember { mutableStateOf(emptyList<TalkTarget>()) }
        val connectedSnapshots = models.map { model ->
            model.snapshot?.let { it.connectedChatAccount() to it.audioGeneration }
        }
        LaunchedEffect(models, connectedSnapshots) {
            serverGroups = coroutineScope { models.map { async { it.talkServerGroups() } }.awaitAll().flatten() }
        }
        val readyTargets = models.flatMap { it.snapshot?.talkTargets().orEmpty() }
        val connectedAccounts = readyTargets.map { it.account }.toSet()
        val targets = (serverGroups.filter { it.account in connectedAccounts } + readyTargets).distinctBy { it.key }
        val identityNames = models.mapNotNull { model ->
            val state = model.snapshot ?: return@mapNotNull null
            val account = state.connectedChatAccount() ?: return@mapNotNull null
            val member = state.rooms.asSequence().flatMap { it.memberDetails.asSequence() }.firstOrNull { it.isSelf }
            val name = model.identityAliases[account.identity]?.takeIf(String::isNotBlank)
                ?: member?.name?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            account to name
        }.toMap()
        TalkChannelEditor(group, targets, identityNames, close = { editor = null }, save = {
            groups.save(it)
            editor = null
        }, delete = if (group.name.isBlank()) null else {
            { groups.delete(group.id); editor = null }
        })
    }
    if (filter) {
        val snapshots = models.mapNotNull { it.snapshot }
        val knownSenders = remember(snapshots, history.clips) {
            buildMap<String, String> {
                for (snapshot in snapshots) {
                    for (target in snapshot.talkTargets()) {
                        if (target.kind == TalkTargetKind.MEMBER) putIfAbsent(target.id, target.name)
                    }
                }
                for (clip in history.clips) {
                    if (!clip.outgoing) clip.senderUid?.let { putIfAbsent(it, clip.name) }
                }
            }
        }
        val senders = (knownSenders.keys + groups.filters + groups.mutedSenders).map { it to knownSenders[it] }
        TalkSenderFilter(
            senders = senders,
            excluded = groups.filters,
            showOwn = groups.showOwnHistory,
            close = { filter = false },
            toggleSender = groups::toggleFilter,
            muted = groups.mutedSenders,
            toggleMute = { groups.toggleLiveMute(it, models) },
            unmuteEveryone = { groups.unmuteEveryone(models) },
            toggleOwn = groups::toggleOwnHistory,
            clear = groups::clearSenderFilters,
        )
    }
    if (clear) AlertDialog(
        onDismissRequest = { clear = false },
        title = { Text(stringResource(R.string.talk_clear)) },
        text = { Text(pluralStringResource(R.plurals.talk_clear_all_prompt, history.clips.size, history.clips.size)) },
        confirmButton = { TextButton(onClick = {
            models.forEach { it.talkAudio?.clearTalkHistory() }
            history.clear()
            clear = false
        }) { Text(stringResource(R.string.clear)) } },
        dismissButton = { TextButton(onClick = { clear = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun TalkButtons(
    channels: List<TalkGroup>, owner: ConnectionModel, models: List<ConnectionModel>, blockedNotice: Int?,
    requestPermission: () -> Unit, fullScreen: Boolean,
) {
    if (channels.isEmpty()) return

    val spacing = 8.dp
    val panel = if (fullScreen) Modifier.fillMaxSize().padding(spacing)
        else Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
    BoxWithConstraints(panel) {
        val count = channels.size
        val minimumWidth = 140.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val maxColumns = ((maxWidth + spacing) / (minimumWidth + spacing)).toInt().coerceIn(1, count)
        val columns = when {
            !fullScreen -> maxColumns
            count == 2 -> if (maxWidth > maxHeight) maxColumns else 1
            else -> sqrt(count * (maxWidth / maxHeight.coerceAtLeast(1.dp))).roundToInt()
                .coerceIn(1, maxColumns)
        }
        val rows = (count + columns - 1) / columns
        val typography = MaterialTheme.typography
        val titleStyle = if (fullScreen) typography.titleMedium else typography.labelLarge
        val titleHeight = with(LocalDensity.current) { titleStyle.lineHeight.toDp() }
        val statusHeight = with(LocalDensity.current) { typography.labelSmall.lineHeight.toDp() }
        val titleLines = if (!fullScreen && maxHeight < 250.dp) 1 else 2
        // Keep the same bounds when sending starts or the status changes.
        val minimumHeight = maxOf(60.dp, titleHeight * titleLines + statusHeight + 16.dp)
        val cellHeight = if (fullScreen) {
            ((maxHeight - spacing * (rows - 1)) / rows).coerceAtLeast(minimumHeight)
        } else minimumHeight
        val nameLines = if (fullScreen && cellHeight >= minimumHeight + titleHeight) 3 else titleLines
        val grid = if (fullScreen) Modifier.fillMaxSize()
            else Modifier.fillMaxWidth().heightIn(max = maxOf(minimumHeight, maxHeight * 0.48f))
        LazyColumn(modifier = grid, verticalArrangement = Arrangement.spacedBy(spacing)) {
            items(rows) { row ->
                val first = row * (count / rows) + minOf(row, count % rows)
                val length = count / rows + if (row < count % rows) 1 else 0
                Row(
                    Modifier.fillMaxWidth().height(cellHeight),
                    horizontalArrangement = Arrangement.spacedBy(spacing),
                ) {
                    for (channel in channels.subList(first, first + length)) key(channel.id) {
                        TalkHoldButton(
                            channel, owner, models, blockedNotice, requestPermission,
                            Modifier.weight(1f).fillMaxHeight(), fullScreen, nameLines,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TalkHoldButton(
    group: TalkGroup, owner: ConnectionModel, models: List<ConnectionModel>, blocked: Int?,
    requestPermission: () -> Unit, modifier: Modifier, fullScreen: Boolean, titleLines: Int,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val peers by rememberUpdatedState(models)
    val oldOwner by rememberUpdatedState(owner)
    val groups = owner.talkGroups
    val anotherChannelHeld = groups.heldGroupId?.let { it != group.id } == true
    val enabled = blocked == null && !anotherChannelHeld
    val sending = enabled && groups.sending == group.id
    val latched = enabled && groups.latchedGroupId == group.id
    val label = stringResource(blocked ?: when {
        anotherChannelHeld -> R.string.talk_other_channel_active
        latched && !group.allowsContinuous -> R.string.talk_timed_sending
        latched && sending -> R.string.talk_continuous_sending
        latched -> R.string.talk_continuous_waiting
        sending -> R.string.talk_sending
        group.allowsContinuous -> R.string.talk_tap_or_hold
        else -> R.string.talk_hold
    })
    val boundedAction = !latched && !group.allowsContinuous
    val actionLabel = stringResource(when {
        latched -> R.string.talk_stop_continuous
        boundedAction -> R.string.talk_timed_press
        else -> R.string.talk_start_continuous
    })
    val visibleLabel = when {
        latched -> stringResource(R.string.talk_tap_to_stop)
        else -> label
    }
    val icon = when {
        latched -> R.drawable.ic_talk_stop
        sending -> R.drawable.ic_tree_wave
        blocked == R.string.voice_output_paused -> R.drawable.ic_voice_mic_paused
        !enabled -> R.drawable.ic_tree_mic_off
        group.allowsContinuous -> R.drawable.ic_talk_continuous
        else -> R.drawable.ic_tree_mic
    }
    fun begin(waitForLongPress: Boolean): TalkPress? {
        if (oldOwner.microphoneMuted || oldOwner.outputMuted || groups.held) return null
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermission()
            return null
        }
        return groups.begin(group, oldOwner, peers, waitForLongPress) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }
    val holdGesture = if (enabled) Modifier.pointerInput(group, owner) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            if (groups.stopLatched(group, oldOwner)) {
                waitForUpOrCancellation()?.consume()
                return@awaitEachGesture
            }
            val press = begin(waitForLongPress = !group.allowsContinuous) ?: return@awaitEachGesture
            val gesture = TalkPadGesture(down.id.value, viewConfiguration.touchSlop)
            var latchedOnRelease = false
            try {
                if (group.allowsContinuous) {
                    val up = awaitTalkRelease(down, gesture)
                    if (up != null) {
                        up.consume()
                        if (gesture.tapCandidate && group.keepsSendingAfterRelease(up.uptimeMillis - down.uptimeMillis,
                                viewConfiguration.longPressTimeoutMillis)) {
                            latchedOnRelease = groups.latch(press)
                        }
                    }
                } else {
                    val endedBeforeLongPress = withTimeoutOrNull(HOLD_ONLY_ACTIVATION_MILLIS) {
                        awaitTalkRelease(down, gesture)?.consume()
                        true
                    }
                    if (endedBeforeLongPress == null) {
                        groups.routeAfterLongPress(press)
                        awaitTalkRelease(down, gesture)?.consume()
                    }
                }
            } finally {
                if (!latchedOnRelease) groups.release(press)
            }
        }
    } else Modifier
    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = when {
            !enabled -> colors.onSurface.copy(alpha = 0.12f)
            latched && !sending -> colors.secondaryContainer
            sending -> if (dark) Color(0xFF245438) else Color(0xFFBFEDC9)
            else -> colors.surfaceContainerHighest
        },
        contentColor = when {
            !enabled -> colors.onSurface.copy(alpha = 0.38f)
            latched && !sending -> colors.onSecondaryContainer
            sending -> if (dark) Color(0xFFD7F8DE) else Color(0xFF123B24)
            else -> colors.onSurface
        },
        modifier = modifier.fillMaxWidth()
            .then(holdGesture).androidTalkSemantics(group.name, enabled, label, actionLabel, boundedAction) {
                if (latched) groups.stopLatched(group, oldOwner)
                else {
                    val press = begin(waitForLongPress = false) ?: return@androidTalkSemantics false
                    val accepted = if (boundedAction) groups.limitAccessiblePress(press) else groups.latch(press)
                    if (!accepted) groups.release(press)
                    accepted
                }
            },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp))
                Text(
                    group.name,
                    Modifier.clearAndSetSemantics { },
                    style = if (fullScreen) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
                    maxLines = titleLines,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
            Text(
                visibleLabel,
                Modifier.clearAndSetSemantics { },
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                color = LocalContentColor.current.copy(alpha = if (enabled) 0.82f else 0.38f),
            )
        }
    }
}

private fun Modifier.androidTalkSemantics(
    name: String, enabled: Boolean, label: String, actionLabel: String, boundedAction: Boolean, action: () -> Boolean,
) = semantics(mergeDescendants = true) {
    role = Role.Button
    contentDescription = name
    stateDescription = label
    if (enabled) {
        if (boundedAction) customActions = listOf(CustomAccessibilityAction(actionLabel, action))
        else onClick(label = actionLabel, action = action)
    } else {
        disabled()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TalkClipBubble(clip: TalkClip, soleServer: Pair<String, String>?, playing: Boolean, play: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val today = java.time.LocalDate.now()
    val time = remember(clip.time, today) {
        val day = java.time.Instant.ofEpochMilli(clip.time).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val format = if (day == today) DateFormat.getTimeInstance(DateFormat.SHORT)
            else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        format.format(Date(clip.time))
    }
    val duration = remember(clip.durationMillis) {
        val seconds = (clip.durationMillis + 999) / 1_000
        String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }
    val label = stringResource(if (playing) R.string.talk_stop_replay else R.string.talk_replay)
    val content = colors.onSurface
    val secondary = colors.onSurfaceVariant
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (clip.outgoing) Arrangement.End else Arrangement.Start) {
        Column(Modifier.widthIn(max = 360.dp).fillMaxWidth(0.84f)) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = if (clip.outgoing) colors.surfaceContainerHigh else colors.surfaceContainerLow,
                contentColor = content,
                border = androidx.compose.foundation.BorderStroke(1.dp,
                    if (clip.outgoing) colors.primary.copy(alpha = 0.35f) else colors.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically) {
                        Text(clip.name, style = MaterialTheme.typography.titleSmall)
                        Text(time, style = MaterialTheme.typography.labelSmall, color = secondary)
                    }
                    if (clip.hasAudio) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            FilledTonalIconButton(onClick = play, modifier = Modifier.size(48.dp)) {
                                Icon(painterResource(if (playing) R.drawable.ic_talk_stop else R.drawable.ic_talk_play), label)
                            }
                            val heights = remember(clip.waveform) { talkWaveformHeights(clip.waveform) }
                            Canvas(Modifier.weight(1f).height(28.dp)) {
                                val step = size.width / heights.size.coerceAtLeast(1)
                                val stroke = minOf(3.dp.toPx(), step * 0.6f)
                                val center = size.height / 2
                                val extent = (size.height - stroke).coerceAtLeast(0f) / 2
                                heights.forEachIndexed { index, height ->
                                    val x = step * (index + 0.5f)
                                    if (height == 0f) {
                                        drawCircle(content, stroke / 2, Offset(x, center))
                                    } else {
                                        drawLine(content, Offset(x, center - height * extent),
                                            Offset(x, center + height * extent), stroke, StrokeCap.Round)
                                    }
                                }
                            }
                            if (clip.durationMillis > 0) Text(duration, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    clip.visibleSource(soleServer)?.let { source ->
                        Text(source, style = MaterialTheme.typography.bodySmall, color = secondary)
                    }
                    if (clip.notPlayed) Text(stringResource(R.string.talk_not_played),
                        style = MaterialTheme.typography.labelSmall, color = secondary)
                }
            }
            if (clip.failedTargets.isNotEmpty() || clip.microphoneFailed) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    val title = when {
                        !clip.hasAudio -> R.string.talk_send_failed
                        clip.failedTargets.isNotEmpty() -> R.string.talk_some_targets_failed
                        else -> R.string.talk_send_interrupted
                    }
                    Text(stringResource(title), color = colors.error, style = MaterialTheme.typography.labelMedium)
                    for (target in clip.failedTargets) {
                        val rendered = if (target.missingMembers.isNotEmpty()) {
                            stringResource(R.string.talk_failed_group_members, target.name, target.missingMembers.joinToString())
                        } else stringResource(R.string.talk_failed_target, target.name, stringResource(target.kind.label))
                        Text(target.server?.let { "$it · $rendered" } ?: rendered,
                            style = MaterialTheme.typography.bodySmall, color = content)
                    }
                    if (clip.microphoneFailed) Text(stringResource(R.string.voice_microphone_interrupted),
                        style = MaterialTheme.typography.bodySmall, color = content)
                }
            }
        }
    }
}
