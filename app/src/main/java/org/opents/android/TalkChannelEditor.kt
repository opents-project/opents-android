package org.opents.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TalkChannelEditor(
    group: TalkGroup,
    available: List<TalkTarget>,
    identityNames: Map<ChatHistoryAccount, String>,
    close: () -> Unit,
    save: (TalkGroup) -> Unit,
    delete: (() -> Unit)?,
) {
    var name by rememberSaveable(group.id) { mutableStateOf(group.name) }
    var targets by rememberSaveable(group.id, stateSaver = talkSelectionSaver) {
        mutableStateOf(group.targets.associateBy { it.key })
    }
    var continuous by rememberSaveable(group.id) { mutableStateOf(group.allowsContinuous) }
    var picker by rememberSaveable(group.id) { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val changed = name != group.name || targets.values.toList() != group.targets || continuous != group.allowsContinuous
    val availableByKey = available.associateBy { it.key }
    val accountLabels = talkAccountLabels(available + targets.values, identityNames)
    val closeEditor = { if (changed) discard = true else close() }
    Dialog(
        onDismissRequest = { if (picker) picker = false else closeEditor() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                    if (picker) {
                        TalkTargetPicker(available, accountLabels, identityNames, targets,
                            onBack = { picker = false },
                            apply = { selection -> targets = selection; picker = false })
                    } else {
                        TopAppBar(
                            title = {},
                            navigationIcon = { TextButton(onClick = closeEditor) { Text(stringResource(R.string.cancel)) } },
                            actions = {
                                TextButton(onClick = { save(group.copy(name = name, targets = targets.values.toList(), allowsContinuous = continuous)) },
                                    enabled = name.isNotBlank() && targets.isNotEmpty()) { Text(stringResource(R.string.save)) }
                            },
                            windowInsets = WindowInsets(0, 0, 0, 0),
                        )
                        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                Text(stringResource(if (delete == null) R.string.talk_new else R.string.talk_edit_channel),
                                    style = MaterialTheme.typography.headlineSmall)
                            }
                            item {
                                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(),
                                    label = { Text(stringResource(R.string.talk_name)) }, singleLine = true)
                            }
                            item {
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .toggleable(continuous, role = Role.Switch, onValueChange = { continuous = it }),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(stringResource(R.string.talk_allow_continuous), Modifier.weight(1f))
                                    Switch(checked = continuous, onCheckedChange = null)
                                }
                            }
                            item {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(stringResource(R.string.talk_selected_targets), Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleMedium)
                                    TextButton(onClick = { picker = true }) { Text(stringResource(R.string.talk_add_targets)) }
                                }
                            }
                            if (targets.isEmpty()) item {
                                Text(stringResource(R.string.talk_no_targets), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            for ((account, section) in targets.values.groupBy { it.account }) {
                                item { TalkTargetSectionHeader(accountLabels.getValue(account)) }
                                items(section, key = { it.listKey }) { target ->
                                    val type = stringResource(target.kind.label)
                                    ListItem(
                                        headlineContent = { Text(target.name) },
                                        supportingContent = {
                                            Text(if (target.key in availableByKey) type
                                                else stringResource(R.string.talk_target_offline, type))
                                        },
                                        trailingContent = {
                                            IconButton(onClick = { targets = targets - target.key }) {
                                                Icon(painterResource(R.drawable.ic_talk_delete),
                                                    stringResource(R.string.talk_remove_target, target.name))
                                            }
                                        },
                                    )
                                }
                            }
                            if (delete != null) item {
                                TextButton(onClick = { confirmDelete = true }) {
                                    Text(stringResource(R.string.talk_delete_channel), color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false },
        title = { Text(stringResource(R.string.talk_discard_changes)) },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.talk_discard)) } },
        dismissButton = { TextButton(onClick = { discard = false }) { Text(stringResource(R.string.cancel)) } },
    )
    if (confirmDelete && delete != null) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.talk_delete_channel)) },
        text = { Text(stringResource(R.string.talk_delete_prompt, group.name)) },
        confirmButton = { TextButton(onClick = delete) { Text(stringResource(R.string.remove)) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TalkTargetPicker(
    available: List<TalkTarget>,
    accountLabels: Map<ChatHistoryAccount, String>,
    identityNames: Map<ChatHistoryAccount, String>,
    current: TalkSelection,
    onBack: () -> Unit,
    apply: (TalkSelection) -> Unit,
) {
    var selection by rememberSaveable(stateSaver = talkSelectionSaver) { mutableStateOf(current) }
    var query by rememberSaveable { mutableStateOf("") }
    val labels = TalkTargetKind.entries.associateWith { stringResource(it.label) }
    val choices = searchTalkTargets(available, query, identityNames, labels)
    TopAppBar(
        title = { Text(stringResource(R.string.talk_add_targets)) },
        navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.cancel)) } },
        actions = { TextButton(onClick = { apply(selection) }) { Text(stringResource(R.string.talk_apply_targets)) } },
        windowInsets = WindowInsets(0, 0, 0, 0),
    )
    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        label = { Text(stringResource(R.string.talk_search_targets)) }, singleLine = true)
    LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (choices.isEmpty()) item {
            Text(stringResource(if (available.isEmpty()) R.string.talk_no_servers else R.string.talk_no_matching_targets))
        }
        for ((account, targets) in choices.groupBy { it.account }) {
            item { TalkTargetSectionHeader(accountLabels.getValue(account)) }
            for ((kind, section) in targets.groupBy { it.kind }.toSortedMap()) {
                item {
                    Text(labels.getValue(kind), Modifier.padding(start = 12.dp, top = 8.dp),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
                }
                items(section, key = { it.listKey }) { target ->
                    val selected = target.key in selection
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(selected, role = Role.Checkbox) { checked ->
                            selection = if (checked) selection + (target.key to target) else selection - target.key
                        }.padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(selected, onCheckedChange = null)
                        Text(target.name)
                    }
                }
            }
        }
    }
}


@Composable
private fun TalkTargetSectionHeader(label: String) {
    Text(label, Modifier.padding(top = 8.dp, bottom = 2.dp), style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun talkAccountLabels(
    targets: List<TalkTarget>,
    identityNames: Map<ChatHistoryAccount, String>,
): Map<ChatHistoryAccount, String> {
    val accounts = targets.distinctBy { it.account }.groupBy { it.server }
    return accounts.values.flatMap { routes ->
        routes.mapIndexed { index, target ->
            val name = target.serverName.ifBlank { stringResource(R.string.connection_tab, index + 1) }
            val identity = identityNames[target.account]?.takeUnless { identity ->
                routes.count { identityNames[it.account] == identity } > 1
            }
            val label = when {
                target.identityUid.isBlank() -> stringResource(R.string.talk_identity_unbound, name)
                identity != null && routes.size > 1 -> "$name · $identity"
                routes.size > 1 -> stringResource(R.string.talk_identity_number, name, index + 1)
                else -> name
            }
            target.account to label
        }
    }.toMap()
}

internal fun searchTalkTargets(
    available: List<TalkTarget>,
    query: String,
    identityNames: Map<ChatHistoryAccount, String>,
    labels: Map<TalkTargetKind, String>,
): List<TalkTarget> {
    val terms = query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
    return available.filter { target ->
        val search = listOf(target.name, target.serverName, identityNames[target.account].orEmpty(), labels[target.kind].orEmpty())
        terms.all { term -> search.any { it.contains(term, ignoreCase = true) } }
    }.sortedBy { it.name.lowercase() }
}

private typealias TalkSelection = Map<Triple<ChatHistoryAccount, TalkTargetKind, String>, TalkTarget>

private val talkSelectionSaver = Saver<TalkSelection, String>(
    save = { encodeTalkGroups(listOf(TalkGroup("", "", it.values.toList()))) },
    restore = { decodeTalkGroups(it).single().targets.associateBy { target -> target.key } },
)

private val TalkTarget.listKey get() = "${account.storageKey}:${kind}:${id}"

internal val TalkTargetKind.label get() = when (this) {
    TalkTargetKind.MEMBER -> R.string.talk_target_member
    TalkTargetKind.CHANNEL -> R.string.talk_target_ts_channel
    TalkTargetKind.SERVER_GROUP -> R.string.talk_target_server_group
    TalkTargetKind.CHANNEL_GROUP -> R.string.talk_target_channel_group
}
