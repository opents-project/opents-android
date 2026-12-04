package org.opents.android

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(model: ConnectionModel, updates: UpdateModel, close: () -> Unit) {
    var audio by androidx.compose.runtime.saveable.rememberSaveable(model) { mutableStateOf(false) }
    var showUpdates by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(modifier = Modifier.fillMaxSize(), topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_settings)) },
                navigationIcon = { IconButton(onClick = close) {
                    HomeIcon(R.drawable.ic_mail_back, stringResource(R.string.close))
                } },
            )
        }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    TextButton(onClick = { audio = true }) { Text(stringResource(R.string.audio_settings)) }
                    HorizontalDivider()
                    SettingsSection(R.string.away_settings) { AwaySettings(model) }
                    HorizontalDivider()
                    SettingsSection(R.string.host_message) {
                        Text(stringResource(R.string.restore_host_message_explanation))
                        TextButton(enabled = model.hostMessagePreferences.hasIgnoredMessages,
                            onClick = model.hostMessagePreferences::clear) {
                            Text(stringResource(R.string.restore_host_message_prompts))
                        }
                    }
                    HorizontalDivider()
                    SettingsSection(R.string.notifications) { NotificationSettings() }
                    HorizontalDivider()
                    SettingsSection(R.string.room_sounds) { RoomSoundSettings() }
                    HorizontalDivider()
                    SettingsSection(R.string.talk_history) { HistoryStorageSettings(model.talkGroups.history) }
                    HorizontalDivider()
                    TextButton(onClick = { showUpdates = true }) { Text(stringResource(R.string.app_updates)) }
                }
            }
        }
    }
    if (audio) MicrophoneTestScreen(model) { audio = false }
    if (showUpdates) UpdatesDialog(updates) { showUpdates = false }
}

@Composable
private fun HistoryStorageSettings(history: TalkGroupHistory) {
    val context = LocalContext.current
    val unlimited = stringResource(R.string.talk_storage_unlimited)
    fun formatted(bytes: Long): String = if (bytes == TalkGroupHistory.unlimited) unlimited
        else android.text.format.Formatter.formatShortFileSize(context, bytes)
    var choosing by remember { mutableStateOf(false) }
    var confirm by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Long?>(null) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { choosing = true },
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.talk_storage_limit), Modifier.weight(1f))
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatted(history.storageLimit))
                HomeIcon(R.drawable.ic_home_expand)
            }
            DropdownMenu(choosing, onDismissRequest = { choosing = false }) {
                TalkGroupHistory.limits.forEach { limit ->
                    DropdownMenuItem(text = { Text(formatted(limit)) },
                        trailingIcon = { RadioButton(selected = limit == history.storageLimit, onClick = null) },
                        onClick = {
                            choosing = false
                            history.setStorageLimit(limit) { confirm = it }
                        })
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.talk_storage_used))
        Text(formatted(history.usedBytes))
    }
    if (history.storageLimit != TalkGroupHistory.unlimited) {
        Text(stringResource(R.string.talk_storage_explanation), style = MaterialTheme.typography.bodySmall)
    }
    confirm?.let { limit ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(stringResource(R.string.talk_storage_reduce)) },
            text = { Text(stringResource(R.string.talk_storage_reduce_message, formatted(limit))) },
            confirmButton = { TextButton(onClick = {
                confirm = null
                history.setStorageLimit(limit)
            }) { Text(stringResource(R.string.talk_storage_reduce_action)) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun SettingsSection(title: Int, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(title), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        content()
    }
}


@Composable
internal fun SettingsToggleRow(
    @StringRes label: Int, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
            value = checked, enabled = enabled, role = Role.Switch, onValueChange = change,
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(label), Modifier.weight(1f),
            color = if (enabled) LocalContentColor.current else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        )
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
private fun AwaySettings(model: ConnectionModel) {
    val preferences = model.awayPreferences
    SettingsToggleRow(R.string.away_prompt_on_set, preferences.promptsForReason, change = preferences::setPrompt)

    var savedReason by remember(model) { mutableStateOf(model.lastAwayReason()) }
    var reason by remember(model) { mutableStateOf(savedReason) }
    Field(stringResource(R.string.away_default_reason), reason) { reason = it }
    TextButton(
        enabled = reason != savedReason,
        onClick = { model.saveAwayDefaultReason(reason); savedReason = reason },
    ) { Text(stringResource(R.string.save)) }
}
