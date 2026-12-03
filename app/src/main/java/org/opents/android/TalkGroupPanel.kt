package org.opents.android

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TalkGroupPanel(owner: ConnectionModel, models: List<ConnectionModel>) {
    val groups = owner.talkGroups
    val history = groups.history
    var editor by remember { mutableStateOf<TalkGroup?>(null) }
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
    val readyTargets = models.flatMap { it.snapshot?.talkTargets().orEmpty() }
    val connectedAccounts = readyTargets.map { it.account }.toSet()
    val targets = (serverGroups.filter { it.account in connectedAccounts } + readyTargets).distinctBy { it.key }
    val received = history.clips.filterNot { it.outgoing }
    val visibleClips = history.clips.filter { it.outgoing || it.senderUid !in groups.filters }
    LaunchedEffect(history.playing, visibleClips) {
        val playing = history.playing
        if (playing != null && visibleClips.none { it.id == playing }) history.stop()
    }
    val senders = (targets.filter { it.kind == TalkTargetKind.MEMBER }.map { it.id to it.name } +
        received.mapNotNull { clip -> clip.senderUid?.let { it to clip.name } } +
        groups.filters.map { it to it }).distinctBy { it.first }.sortedBy { it.second.lowercase() }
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
            Text(stringResource(R.string.talk_history), Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium)
            FilledTonalIconButton(onClick = { filter = true }, enabled = !groups.held) {
                Icon(painterResource(R.drawable.ic_talk_filter),
                    stringResource(R.string.talk_filter),
                    tint = if (groups.filters.isEmpty()) LocalContentColor.current else MaterialTheme.colorScheme.primary)
            }
            if (history.clips.isNotEmpty()) {
                IconButton(onClick = { clear = true }, enabled = !groups.held) {
                    Icon(painterResource(R.drawable.ic_talk_delete), stringResource(R.string.talk_clear))
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (visibleClips.isEmpty()) item {
                Text(stringResource(R.string.talk_empty), Modifier.padding(horizontal = 4.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(visibleClips, key = { it.id }) { clip ->
                TalkClipBubble(clip, history.playing == clip.id) { history.play(clip) }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (groups.unavailableServers.isNotEmpty()) {
                Text(stringResource(R.string.talk_servers_unavailable, groups.unavailableServers.joinToString()),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (groups.inputFailed || history.failed) {
                Text(stringResource(if (groups.inputFailed) R.string.voice_microphone_interrupted else R.string.talk_history_failed),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().heightIn(max = 176.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    for (group in groups.groups) key(group.id) {
                        TalkHoldButton(group, owner, models)
                    }
                    OutlinedButton(
                        onClick = { editor = TalkGroup(UUID.randomUUID().toString(), "", emptyList()) },
                        enabled = !groups.held,
                    ) { Text(stringResource(R.string.talk_new)) }
                    if (groups.groups.isNotEmpty()) {
                        IconButton(onClick = { manage = true }, enabled = !groups.held) {
                            Icon(painterResource(R.drawable.ic_voice_settings), stringResource(R.string.talk_manage))
                        }
                    }
                }
            }
        }
    }
    if (manage) AlertDialog(
        onDismissRequest = { manage = false },
        title = { Text(stringResource(R.string.talk_manage)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(groups.groups, key = { it.id }) { group ->
                    TextButton(onClick = {
                        manage = false
                        editor = group
                    }) { Text(group.name) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { manage = false }) { Text(stringResource(R.string.close)) } },
    )
    editor?.let { group ->
        TalkGroupEditor(group, targets, close = { editor = null }, save = {
            groups.save(it)
            editor = null
        }, delete = if (group.name.isBlank()) null else {
            { groups.delete(group.id); editor = null }
        })
    }
    if (filter) AlertDialog(
        onDismissRequest = { filter = false },
        title = { Text(stringResource(R.string.talk_filter)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                if (senders.isEmpty()) item { Text(stringResource(R.string.talk_no_senders)) }
                items(senders, key = { it.first }) { (uid, name) ->
                    val checked = uid !in groups.filters
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(checked, role = Role.Checkbox) { groups.toggleFilter(uid, models) },
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, onCheckedChange = null)
                        Text(name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { filter = false }) { Text(stringResource(R.string.close)) } },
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
private fun TalkHoldButton(group: TalkGroup, owner: ConnectionModel, models: List<ConnectionModel>) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val peers by rememberUpdatedState(models)
    val oldOwner by rememberUpdatedState(owner)
    val groups = owner.talkGroups
    val sending = groups.sending == group.id
    val label = stringResource(if (sending) R.string.talk_sending else R.string.talk_hold)
    fun begin(): Boolean {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return false
        }
        return groups.begin(group, oldOwner, peers)
    }
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = if (sending) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.widthIn(min = 104.dp, max = 220.dp).heightIn(min = 48.dp).pointerInput(group, owner) {
            detectTapGestures(onPress = {
                if (begin()) try {
                    tryAwaitRelease()
                } finally {
                    groups.cancel(oldOwner)
                }
            })
        }.androidTalkSemantics(label) {
            if (groups.held) groups.cancel(oldOwner) else begin()
            true
        },
    ) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(if (sending) label else group.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun Modifier.androidTalkSemantics(label: String, action: () -> Boolean) =
    this.then(Modifier.semantics(mergeDescendants = true) {
        role = Role.Button
        stateDescription = label
        onClick(action = action)
    })

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TalkClipBubble(clip: TalkClip, playing: Boolean, play: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val time = remember(clip.time) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(clip.time)) }
    val duration = remember(clip.durationMillis) {
        val seconds = (clip.durationMillis + 999) / 1_000
        String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }
    var expanded by remember(clip.id) { mutableStateOf(false) }
    val label = stringResource(if (playing) R.string.talk_stop_replay else R.string.talk_replay)
    val content = if (clip.outgoing) colors.onPrimaryContainer else colors.onSurface
    val secondary = if (clip.outgoing) colors.onPrimaryContainer else colors.onSurfaceVariant
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (clip.outgoing) Arrangement.End else Arrangement.Start) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = if (clip.outgoing) colors.primaryContainer else colors.surfaceContainerHigh,
            contentColor = content,
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(0.92f),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(clip.name, style = MaterialTheme.typography.titleSmall)
                    Text(time, style = MaterialTheme.typography.labelSmall, color = secondary)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    FilledIconButton(onClick = play) {
                        Icon(painterResource(if (playing) R.drawable.ic_talk_stop else R.drawable.ic_talk_play), label)
                    }
                    Canvas(Modifier.weight(1f).height(24.dp)) {
                        val step = size.width / clip.waveform.size.coerceAtLeast(1)
                        val width = minOf(2.dp.toPx(), step / 2)
                        clip.waveform.forEachIndexed { index, peak ->
                            val amplitude = (peak / 32768f).coerceIn(0.06f, 1f) * size.height / 2
                            val x = step * (index + 0.5f)
                            drawLine(content, Offset(x, size.height / 2 - amplitude),
                                Offset(x, size.height / 2 + amplitude), width, StrokeCap.Round)
                        }
                    }
                    if (clip.durationMillis > 0) Text(duration, style = MaterialTheme.typography.labelMedium)
                }
                if (clip.outgoing && clip.targetSummary.isNotEmpty()) {
                    val detailAction = stringResource(if (expanded) R.string.talk_hide_targets else R.string.talk_show_targets)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = detailAction) {
                        expanded = !expanded
                    }, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(clip.targetSummary.joinToString(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                            color = secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(painterResource(if (expanded) R.drawable.ic_talk_collapse else R.drawable.ic_home_expand), null,
                            Modifier.size(18.dp), tint = secondary)
                    }
                    if (expanded) {
                        clip.detail.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = secondary) }
                    }
                } else if (!clip.outgoing && clip.detail.any(String::isNotBlank)) {
                    Text(clip.detail.joinToString(), style = MaterialTheme.typography.bodySmall, color = secondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (clip.notPlayed) Text(stringResource(R.string.talk_not_played),
                    style = MaterialTheme.typography.labelSmall, color = secondary)
            }
        }
    }
}

@Composable
private fun TalkGroupEditor(
    group: TalkGroup, available: List<TalkTarget>, close: () -> Unit,
    save: (TalkGroup) -> Unit, delete: (() -> Unit)?,
) {
    var name by remember(group.id) { mutableStateOf(group.name) }
    var targets by remember(group.id) { mutableStateOf(group.targets.associateBy { it.key }) }
    val choices = (available + targets.values).distinctBy { it.key }.groupBy { it.account }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(if (delete == null) R.string.talk_new else R.string.talk_edit_channel)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.talk_name)) }, singleLine = true)
                if (choices.isEmpty()) Text(stringResource(R.string.talk_no_servers))
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    for (items in choices.values) {
                        item {
                            val target = items.first()
                            val heading = if (target.identityUid.isNotBlank()) target.routeName
                                else stringResource(R.string.talk_identity_unbound, target.routeName)
                            Text(heading, style = MaterialTheme.typography.titleSmall)
                        }
                        items(items, key = { "${it.account.storageKey}:${it.kind}:${it.id}" }) { target ->
                            val selected = target.key in targets
                            val kind = when (target.kind) {
                                TalkTargetKind.MEMBER -> R.string.talk_target_member
                                TalkTargetKind.CHANNEL -> R.string.talk_target_ts_channel
                                TalkTargetKind.SERVER_GROUP -> R.string.talk_target_server_group
                                TalkTargetKind.CHANNEL_GROUP -> R.string.talk_target_channel_group
                            }
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(selected, role = Role.Checkbox) { checked ->
                                    targets = if (checked) targets + (target.key to target) else targets - target.key
                                }, horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(selected, onCheckedChange = null)
                                Column {
                                    Text(target.name)
                                    Text(stringResource(kind), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { save(group.copy(name = name, targets = targets.values.toList())) },
            enabled = name.isNotBlank() && targets.isNotEmpty()) { Text(stringResource(R.string.save)) } },
        dismissButton = {
            if (delete != null) TextButton(onClick = delete) { Text(stringResource(R.string.talk_delete_channel)) }
            TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
        },
    )
}
