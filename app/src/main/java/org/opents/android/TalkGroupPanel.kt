package org.opents.android

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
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
    var serverGroups by remember { mutableStateOf(emptyList<TalkTarget>()) }
    val connectedSnapshots = models.map { model ->
        model.snapshot?.let { it.connectedChatAccount() to it.audioGeneration }
    }
    LaunchedEffect(editor != null, models, connectedSnapshots) {
        if (editor != null) {
            serverGroups = coroutineScope { models.map { async { it.talkServerGroups() } }.awaitAll().flatten() }
        }
    }
    val soleServer = singleConnectedTalkServer(models.mapNotNull { model ->
        val state = model.snapshot ?: return@mapNotNull null
        state.connectedChatAccount()?.server?.let { it to state.server }
    })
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
    val received = history.clips.filterNot { it.outgoing }
    val visibleClips = history.clips.filter { it.matchesSenderFilter(groups.filters, groups.showOwnHistory) }
    LaunchedEffect(history.playing, visibleClips) {
        val playing = history.playing
        if (playing != null && visibleClips.none { it.id == playing }) history.stop()
    }
    val knownSenders = (targets.filter { it.kind == TalkTargetKind.MEMBER }.map { it.id to it.name } +
        received.mapNotNull { clip -> clip.senderUid?.let { it to clip.name } }).distinctBy { it.first }.toMap()
    val senders = (knownSenders.keys + groups.filters).map { it to knownSenders[it] }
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
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.talk_history), style = MaterialTheme.typography.titleMedium)
                if (fullScreen) owner.snapshot?.server?.takeIf(String::isNotBlank)?.let { server ->
                    Text(server, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (groups.groups.isNotEmpty()) {
                Box {
                    TextButton(onClick = {
                        groups.cancel(owner)
                        manage = true
                    }, enabled = !groups.held || groups.latchedGroupId != null) {
                        Text(stringResource(R.string.talk_manage_short))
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
            }
            FilledTonalIconButton(onClick = { filter = true }, enabled = !groups.held) {
                Icon(painterResource(R.drawable.ic_talk_filter),
                    stringResource(R.string.talk_filter),
                    tint = if (!groups.hasSenderFilters) LocalContentColor.current else MaterialTheme.colorScheme.primary)
            }
            if (history.clips.isNotEmpty()) {
                IconButton(onClick = { clear = true }, enabled = !groups.held) {
                    Icon(painterResource(R.drawable.ic_talk_delete), stringResource(R.string.talk_clear))
                }
            }
            IconButton(onClick = toggleFullScreen) {
                Icon(
                    painterResource(if (fullScreen) R.drawable.ic_talk_fullscreen_exit else R.drawable.ic_talk_fullscreen),
                    stringResource(if (fullScreen) R.string.talk_exit_fullscreen else R.string.talk_enter_fullscreen),
                )
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (visibleClips.isEmpty()) item {
                Text(stringResource(R.string.talk_empty), Modifier.padding(horizontal = 4.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    TextButton(onClick = { editor = TalkGroup(UUID.randomUUID().toString(), "", emptyList()) }) {
                        Text(stringResource(R.string.talk_new))
                    }
                }
            } else {
                val microphoneMuted = owner.microphoneMuted
                val outputMuted = owner.outputMuted
                val blockedNotice = when {
                    microphoneMuted -> R.string.talk_microphone_muted
                    outputMuted -> R.string.voice_output_paused
                    else -> null
                }
                Column {
                    if (blockedNotice != null) {
                        Text(
                            stringResource(blockedNotice),
                            Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 104.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(max = if (fullScreen) 304.dp else 204.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(groups.groups, key = { it.id }) { group ->
                            TalkHoldButton(group, owner, models, blockedNotice)
                        }
                    }
                }
            }
        }
    }
    editor?.let { group ->
        TalkChannelEditor(group, targets, identityNames, close = { editor = null }, save = {
            groups.save(it)
            editor = null
        }, delete = if (group.name.isBlank()) null else {
            { groups.delete(group.id); editor = null }
        })
    }
    if (filter) TalkSenderFilter(
        senders = senders,
        excluded = groups.filters,
        showOwn = groups.showOwnHistory,
        close = { filter = false },
        toggleSender = { groups.toggleFilter(it, models) },
        toggleOwn = groups::toggleOwnHistory,
        clear = { groups.clearSenderFilters(models) },
    )
    if (clear) AlertDialog(
        onDismissRequest = { clear = false },
        title = { Text(stringResource(R.string.talk_clear)) },
        confirmButton = { TextButton(onClick = {
            models.forEach { it.talkAudio?.clearTalkHistory() }
            history.clear()
            clear = false
        }) { Text(stringResource(R.string.clear)) } },
        dismissButton = { TextButton(onClick = { clear = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun TalkHoldButton(
    group: TalkGroup, owner: ConnectionModel, models: List<ConnectionModel>, blocked: Int?,
) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val peers by rememberUpdatedState(models)
    val oldOwner by rememberUpdatedState(owner)
    val groups = owner.talkGroups
    val enabled = blocked == null
    val sending = enabled && groups.sending == group.id
    val latched = enabled && groups.latchedGroupId == group.id
    val label = stringResource(blocked ?: when {
        latched && sending -> R.string.talk_continuous_sending
        latched -> R.string.talk_continuous_waiting
        sending -> R.string.talk_sending
        group.allowsContinuous -> R.string.talk_tap_or_hold
        else -> R.string.talk_hold
    })
    val actionLabel = stringResource(if (latched) R.string.talk_stop_continuous else R.string.talk_start_continuous)
    fun begin(): TalkPress? {
        if (oldOwner.microphoneMuted || oldOwner.outputMuted || groups.held) return null
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return null
        }
        return groups.begin(group, oldOwner, peers)
    }
    val holdGesture = if (enabled) Modifier.pointerInput(group, owner) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            if (groups.stopLatched(group, oldOwner)) {
                waitForUpOrCancellation()?.consume()
                return@awaitEachGesture
            }
            val press = begin() ?: return@awaitEachGesture
            var latchedOnRelease = false
            try {
                val up = waitForUpOrCancellation()
                if (up != null) {
                    up.consume()
                    if (group.keepsSendingAfterRelease(up.uptimeMillis - down.uptimeMillis,
                            viewConfiguration.longPressTimeoutMillis)) {
                        latchedOnRelease = groups.latch(press)
                    }
                }
            } finally {
                if (!latchedOnRelease) groups.release(press)
            }
        }
    } else Modifier
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = when {
            !enabled -> colors.onSurface.copy(alpha = 0.12f)
            sending || latched -> colors.errorContainer
            else -> colors.secondaryContainer
        },
        contentColor = when {
            !enabled -> colors.onSurface.copy(alpha = 0.38f)
            sending || latched -> colors.onErrorContainer
            else -> colors.onSecondaryContainer
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp)
            .then(holdGesture).androidTalkSemantics(enabled, label, actionLabel) {
                if (groups.stopLatched(group, oldOwner)) true
                else {
                    val press = begin()
                    if (press == null) false
                    else if (groups.latch(press)) true
                    else {
                        groups.release(press)
                        false
                    }
                }
            },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                group.name, style = MaterialTheme.typography.labelLarge,
                minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            )
            Text(
                if (sending || latched) label else "", Modifier.clearAndSetSemantics { },
                style = MaterialTheme.typography.labelSmall, minLines = 2, maxLines = 2,
                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            )
        }
    }
}

private fun Modifier.androidTalkSemantics(enabled: Boolean, label: String, actionLabel: String, action: () -> Boolean) =
    this.then(Modifier.semantics(mergeDescendants = true) {
        role = Role.Button
        stateDescription = label
        if (enabled) {
            onClick(label = actionLabel, action = action)
        } else {
            disabled()
        }
    })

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
