package org.opents.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import uniffi.opents_core.*
import androidx.activity.compose.BackHandler

internal sealed class RuleTarget {
    data class Direct(val subject: DirectPermissionTarget) : RuleTarget()
    data class Group(val group: ListedGroup) : RuleTarget()

    val allowsNegated get() = this is Group && group.kind == GroupKind.SERVER
    val allowsSkip get() = allowsNegated || this is Direct && subject is DirectPermissionTarget.Client

    fun rule(id: String, name: String?, value: String, negated: Boolean, skip: Boolean): GroupPermission? {
        val number = id.toUIntOrNull()?.takeIf { it > 0u } ?: return null
        return GroupPermission(number, name, value.toIntOrNull() ?: return null,
            allowsNegated && negated, allowsSkip && skip)
    }

    suspend fun read(session: Session, generation: ULong) = when (this) {
        is Direct -> session.listDirectPermissions(subject, generation)
        is Group -> session.listGroupPermissions(group.kind, group.id, generation)
    }

    suspend fun write(session: Session, generation: ULong, rule: GroupPermission, remove: Boolean) = when (this) {
        is Direct -> if (remove) session.removeDirectPermission(subject, rule.id, generation)
            else session.setDirectPermission(subject, rule, generation)
        is Group -> if (remove) session.removeGroupPermission(group.kind, group.id, rule.id, generation)
            else session.setGroupPermission(group.kind, group.id, rule, generation)
    }
}

private data class EditRule(val original: GroupPermission?)

@Composable
internal fun PermissionRules(target: ServerAdminTarget, subject: RuleTarget, title: String, close: () -> Unit) {
    val task = rememberAdminTask(target)
    var rules by remember { mutableStateOf(emptyList<GroupPermission>()) }
    var catalog by remember { mutableStateOf(emptyList<PermissionDefinition>()) }
    var loaded by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var edit by remember { mutableStateOf<EditRule?>(null) }
    var remove by remember { mutableStateOf<GroupPermission?>(null) }

    suspend fun AdminTask.load() {
        loaded = false
        rules = emptyList()
        val page = request { subject.read(this, it) }
        if (failed(page.error)) return
        if (catalog.isEmpty()) catalog = request { permissionCatalog(it) }.definitions
        val names = catalog.associateBy { it.id }
        rules = page.permissions.map { it.copy(name = it.name ?: names[it.id]?.name) }.sortedBy { it.id }
        loaded = true
    }
    fun save(rule: GroupPermission, deleting: Boolean) = task.run {
        val result = request { subject.write(this, it, rule, deleting) }
        if (!failed(result.error)) {
            load()
            saved = true
        }
    }
    LaunchedEffect(subject) { task.run { load() } }
    BackHandler { close() }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), maxLines = 2, style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = close) { Text(stringResource(R.string.connected_menu_back)) }
        }
        AdminStatus(task) { task.run { load() } }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                AdminField(R.string.admin_search_permission, search) { search = it }
                TextButton(enabled = loaded && !task.busy, onClick = { edit = EditRule(null) }) {
                    Text(stringResource(R.string.admin_add))
                }
            }
            val matches = rules.filter { "${it.name.orEmpty()} #${it.id}".contains(search.trim(), true) }
            if (matches.isEmpty() && loaded) item { Text(stringResource(R.string.admin_empty)) }
            items(matches) { rule ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${rule.name.orEmpty()} #${rule.id}", style = MaterialTheme.typography.titleSmall)
                        Text(rule.value.toString() + permissionFlags(rule.negated, rule.skip))
                        FlowRow {
                            TextButton(enabled = !task.busy, onClick = { edit = EditRule(rule) }) {
                                Text(stringResource(R.string.admin_edit))
                            }
                            TextButton(enabled = !task.busy, onClick = { remove = rule }) {
                                Text(stringResource(R.string.remove))
                            }
                        }
                    }
                }
            }
        }
    }
    edit?.let { draft ->
        RuleDialog(subject, title, draft.original, catalog, rules.map { it.id }.toSet(),
            dismiss = { edit = null }) { edit = null; save(it, false) }
    }
    remove?.let { rule ->
        AdminConfirm(R.string.remove, "$title\n${rule.name.orEmpty()} #${rule.id}",
            dismiss = { remove = null }) { remove = null; save(rule, true) }
    }
}

@Composable
private fun RuleDialog(subject: RuleTarget, title: String, original: GroupPermission?,
                       catalog: List<PermissionDefinition>, assigned: Set<UInt>,
                       dismiss: () -> Unit, save: (GroupPermission) -> Unit) {
    var id by remember { mutableStateOf(original?.id?.toString().orEmpty()) }
    var value by remember { mutableStateOf(original?.value?.toString() ?: "0") }
    var negated by remember { mutableStateOf(original?.negated == true) }
    var skip by remember { mutableStateOf(original?.skip == true) }
    val definition = catalog.find { it.id == id.toUIntOrNull() }
    val duplicate = original == null && id.toUIntOrNull() in assigned
    val rule = subject.rule(id, definition?.name ?: original?.name, value, negated, skip)
    AlertDialog(onDismissRequest = dismiss, title = { Text(title, maxLines = 2) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (original == null) {
                    if (catalog.isEmpty()) Text(stringResource(R.string.admin_catalog_missing))
                    else AdminChoice(R.string.admin_catalog, catalog.filterNot { it.id in assigned }, definition,
                        true, { "${it.name} #${it.id}" }) { id = it.id.toString() }
                    AdminField(R.string.admin_permission_id, id) { id = it }
                    if (duplicate) Text(stringResource(R.string.admin_duplicate), color = MaterialTheme.colorScheme.error)
                } else Text("${original.name.orEmpty()} #${original.id}")
                definition?.description?.let { Text(it) }
                AdminField(R.string.admin_value, value) { value = it }
                if (subject.allowsNegated) SettingsToggleRow(R.string.admin_negated, negated) { negated = it }
                if (subject.allowsSkip) SettingsToggleRow(R.string.admin_skip, skip) { skip = it }
            }
        },
        confirmButton = {
            TextButton(enabled = !duplicate && rule != null && rule != original, onClick = { rule?.let(save) }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } })
}
