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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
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
import androidx.compose.material3.ListItem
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private enum class SettingsPage(@StringRes val title: Int) {
    Index(R.string.app_settings),
    Notifications(R.string.notifications),
    Away(R.string.away_settings),
    Host(R.string.host_message),
    History(R.string.talk_history),
    About(R.string.settings_about),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(model: ConnectionModel, updates: UpdateModel, close: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.Index) }
    var showSounds by rememberSaveable { mutableStateOf(false) }
    var showUpdates by rememberSaveable { mutableStateOf(false) }
    val back: () -> Unit = { if (page == SettingsPage.Index) close() else page = SettingsPage.Index }
    val history = model.talkGroups.history
    val indexScroll = rememberScrollState()
    FullScreenDialog(onDismissRequest = back) {
        Scaffold(modifier = Modifier.fillMaxSize(), topBar = {
            TopAppBar(
                title = { Text(stringResource(page.title)) },
                navigationIcon = { IconButton(onClick = back) {
                    HomeIcon(R.drawable.ic_mail_back, stringResource(
                        if (page == SettingsPage.Index) R.string.close else R.string.connected_menu_back))
                } },
            )
        }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
                val content = Modifier.widthIn(max = 560.dp).fillMaxWidth()
                if (page == SettingsPage.Index) {
                    Column(content.verticalScroll(indexScroll)) {
                        SoundSettingsLink { showSounds = true }
                        SettingsLink(R.string.notifications, R.drawable.ic_settings_bell) { page = SettingsPage.Notifications }
                        HorizontalDivider()
                        SettingsLink(R.string.away_settings, R.drawable.ic_tree_away) { page = SettingsPage.Away }
                        SettingsLink(R.string.host_message, R.drawable.ic_home_server) { page = SettingsPage.Host }
                        SettingsLink(R.string.talk_history, R.drawable.ic_menu_clock,
                            android.text.format.Formatter.formatShortFileSize(LocalContext.current, history.usedBytes)) {
                            page = SettingsPage.History
                        }
                        HorizontalDivider()
                        SettingsLink(R.string.app_updates, R.drawable.ic_mail_refresh) { showUpdates = true }
                        SettingsLink(R.string.settings_about, R.drawable.ic_settings_info, BuildConfig.VERSION_NAME) {
                            page = SettingsPage.About
                        }
                    }
                } else {
                    Column(content.verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (page) {
                            SettingsPage.Notifications -> {
                                NotificationSettings()
                                HorizontalDivider()
                                Text(stringResource(R.string.settings_notification_sounds),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                SoundSettingsLink { showSounds = true }
                            }
                            SettingsPage.Away -> AwaySettings(model)
                            SettingsPage.Host -> {
                                Text(stringResource(R.string.restore_host_message_explanation))
                                TextButton(enabled = model.hostMessagePreferences.hasIgnoredMessages,
                                    onClick = model.hostMessagePreferences::clear) {
                                    Text(stringResource(R.string.restore_host_message_prompts))
                                }
                            }
                            SettingsPage.History -> HistoryStorageSettings(history)
                            SettingsPage.About -> {
                                Text("OpenTS", style = MaterialTheme.typography.headlineSmall)
                                Text(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
                            }
                            SettingsPage.Index -> Unit
                        }
                    }
                }
            }
        }
    }
    if (showSounds) SoundSettingsScreen { showSounds = false }
    if (showUpdates) UpdatesSheet(updates) { showUpdates = false }
}

@Composable
internal fun SettingsLink(@StringRes title: Int, icon: Int, summary: String? = null,
                          enabled: Boolean = true, open: () -> Unit) {
    ListItem(
        modifier = Modifier.alpha(if (enabled) 1f else 0.38f).clickable(enabled = enabled, role = Role.Button, onClick = open),
        headlineContent = { Text(stringResource(title)) },
        supportingContent = if (summary == null) null else { { Text(summary, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
        leadingContent = { HomeIcon(icon) },
        trailingContent = { HomeIcon(R.drawable.ic_menu_chevron) },
        colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
    )
}

@Composable
private fun HistoryStorageSettings(history: TalkGroupHistory) {
    val context = LocalContext.current
    val unlimited = stringResource(R.string.talk_storage_unlimited)
    fun formatted(bytes: Long): String = if (bytes == TalkGroupHistory.unlimited) unlimited
        else android.text.format.Formatter.formatShortFileSize(context, bytes)
    var choosing by remember { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf<Long?>(null) }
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
internal fun SettingsSection(title: Int, content: @Composable () -> Unit) {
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

    var reason by remember(model) { mutableStateOf(model.lastAwayReason()) }
    Field(stringResource(R.string.away_default_reason), reason) {
        reason = it
        model.saveAwayDefaultReason(it)
    }
}
