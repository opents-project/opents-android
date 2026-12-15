package org.opents.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
private fun SoundPack.title(packs: List<SoundPack>): String {
    if (label != 0) return stringResource(label)
    val context = LocalContext.current
    val duplicate = packs.any {
        it.id != id && (if (it.label == 0) it.name else context.getString(it.label)) == name
    }
    return if (duplicate) "$name · ${id.take(6)}" else name
}

@Composable
internal fun SoundSettingsLink(open: () -> Unit) {
    val sounds = RoomSounds.get(LocalContext.current)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = open),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HomeIcon(R.drawable.ic_voice_output)
        Text(stringResource(R.string.sound_settings), style = MaterialTheme.typography.titleMedium)
        Text(sounds.pack.title(sounds.packs), Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End,
            maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HomeIcon(R.drawable.ic_menu_chevron)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SoundSettingsScreen(close: () -> Unit) {
    val sounds = RoomSounds.get(LocalContext.current)
    var choosing by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) sounds.install(uri)
    }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val pack = sounds.packs.find { it.id == exporting }
        exporting = null
        if (uri != null && pack != null) sounds.export(pack, uri)
    }
    DisposableEffect(sounds) { onDispose { sounds.stopPreview() } }

    FullScreenDialog(onDismissRequest = close) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sound_settings)) },
                navigationIcon = { IconButton(onClick = close) {
                    HomeIcon(R.drawable.ic_mail_back, stringResource(R.string.close))
                } },
            )
        }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
                contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    SettingsSection(R.string.sound_pack) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(enabled = !sounds.busy, role = Role.Button) { choosing = true },
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(sounds.pack.title(sounds.packs), Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            HomeIcon(R.drawable.ic_home_expand)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(enabled = !sounds.busy, onClick = { chooseFile.launch(arrayOf("*/*")) }) {
                                Text(stringResource(R.string.sound_import))
                            }
                            TextButton(enabled = !sounds.busy, onClick = {
                                exporting = sounds.pack.id
                                saveFile.launch("OpenTS-${sounds.pack.id.take(8)}.otspack")
                            }) { Text(stringResource(R.string.sound_export)) }
                            if (sounds.pack.directory != null) {
                                Spacer(Modifier.weight(1f))
                                IconButton(enabled = !sounds.busy, onClick = { deleting = sounds.pack.id }) {
                                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.error) {
                                        HomeIcon(R.drawable.ic_mail_delete, stringResource(R.string.sound_delete))
                                    }
                                }
                            }
                        }
                        if (sounds.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.sound_formats), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SoundVolume(sounds)
                    soundSections.forEach { (section, events) ->
                        HorizontalDivider()
                        val enabled = sounds.enabled(section)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val title = stringResource(section.title)
                            val masterLabel = stringResource(R.string.sound_group_switch, title)
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .toggleable(enabled, role = Role.Switch) { sounds.setEnabled(section, it) }
                                    .semantics { heading() },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(title, Modifier.weight(1f).clearAndSetSemantics { contentDescription = masterLabel },
                                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                Switch(checked = enabled, onCheckedChange = null)
                            }
                            events.forEach { event ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    val preview = stringResource(R.string.sound_preview, stringResource(event.label))
                                    IconButton(enabled = enabled && sounds.volume > 0f, onClick = { sounds.preview(event) }) {
                                        HomeIcon(R.drawable.ic_talk_play, preview)
                                    }
                                    SettingsToggleRow(event.label, sounds.selected(event), enabled = enabled) {
                                        sounds.setEnabled(event, it)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (choosing) {
        AlertDialog(onDismissRequest = { choosing = false }, title = { Text(stringResource(R.string.sound_pack)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    sounds.packs.forEach { pack ->
                        val selected = pack == sounds.pack
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected, role = Role.RadioButton) {
                                sounds.select(pack)
                                choosing = false
                            }, verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(selected, onClick = null)
                            Column {
                                Text(pack.title(sounds.packs), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (pack.directory != null) {
                                    Text(stringResource(R.string.sound_imported, pack.keys.size, soundEvents.size),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.cancel)) } })
    }

    sounds.packs.find { it.id == deleting }?.let { pack ->
        AlertDialog(onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.sound_delete)) },
            text = { Text(stringResource(R.string.sound_delete_prompt, pack.title(sounds.packs))) },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = { TextButton(onClick = {
                sounds.remove(pack)
                deleting = null
            }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) } },
        )
    }
}

@Composable
private fun SoundVolume(sounds: RoomSounds) {
    val label = stringResource(R.string.sound_volume)
    // Only send the potentially large receive clip to native sessions when the adjustment ends.
    var value by remember(sounds.volume) { mutableFloatStateOf(sounds.volume) }
    val percent = stringResource(R.string.audio_volume_percent, (value * 100).roundToInt())
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label)
            Text(percent)
        }
        val mark = MaterialTheme.colorScheme.onSurfaceVariant
        Slider(value = value, valueRange = 0f..MAX_SOUND_VOLUME, steps = 0,
            onValueChange = { value = (it * 100).roundToInt() / 100f },
            onValueChangeFinished = { sounds.changeVolume(value) },
            modifier = Modifier.semantics {
                contentDescription = label
                stateDescription = percent
            }.drawBehind {
                drawLine(mark, Offset(center.x, center.y + 13.dp.toPx()),
                    Offset(center.x, center.y + 20.dp.toPx()), 2.dp.toPx())
            })
    }
}
