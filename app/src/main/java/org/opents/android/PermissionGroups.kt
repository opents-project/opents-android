package org.opents.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import uniffi.opents_core.*

internal sealed class GroupEdit(val action: Int, val group: ListedGroup?) {
    class Create(val kind: GroupKind) : GroupEdit(R.string.admin_create, null)
    class Rename(val source: ListedGroup) : GroupEdit(R.string.rename, source)
    class Copy(val source: ListedGroup) : GroupEdit(R.string.admin_copy, source)
    class Delete(val source: ListedGroup) : GroupEdit(R.string.delete, source)

    suspend fun submit(session: Session, generation: ULong, name: String, defaultId: ULong?): GroupPermissionResponse {
        val trimmed = name.trim()
        require(this is Delete || trimmed.isNotEmpty())
        return when (this) {
            is Create -> session.createGroup(kind, trimmed, generation)
            is Rename -> session.renameGroup(source.kind, source.id, trimmed, generation)
            is Copy -> session.copyGroup(source.kind, source.id, trimmed, generation)
            is Delete -> {
                require(source.id != defaultId)
                session.deleteGroup(source.kind, source.id, generation)
            }
        }
    }
}

@Composable
internal fun PermissionGroups(target: ServerAdminTarget) {
    val task = rememberAdminTask(target)
    var kind by remember { mutableStateOf(GroupKind.SERVER) }
    var groups by remember { mutableStateOf(emptyList<ListedGroup>()) }
    var defaultId by remember { mutableStateOf<ULong?>(null) }
    var search by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<ListedGroup?>(null) }
    var edit by remember { mutableStateOf<GroupEdit?>(null) }

    suspend fun AdminTask.load() {
        groups = emptyList()
        defaultId = null
        val response = request { listPermissionDirectoryGroups(kind, it) }
        if (failed(response.error)) return
        groups = response.groups
        defaultId = response.defaultGroup
    }
    fun refresh() = task.run { load() }
    fun apply(change: GroupEdit, name: String = "") {
        edit = null
        task.run {
            val response = request { change.submit(this, it, name, defaultId) }
            if (failed(response.error)) return@run
            search = ""
            load()
            saved = true
        }
    }
    LaunchedEffect(target) { refresh() }
    val group = selected
    if (group != null) {
        PermissionRules(target, RuleTarget.Group(group), "${group.name} · #${group.id}") {
            selected = null
            refresh()
        }
        return
    }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        AdminStatus(task, ::refresh)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                GroupKindPicker(kind, !task.busy) { kind = it; search = ""; refresh() }
                AdminField(R.string.admin_search, search) { search = it }
                TextButton(onClick = { edit = GroupEdit.Create(kind) }, enabled = !task.busy) {
                    Text(stringResource(R.string.admin_create) + " · " + stringResource(kind.title))
                }
            }
            val matches = groups.filter { "${it.name} #${it.id}".contains(search.trim(), true) }
            if (matches.isEmpty() && !task.busy && task.issue == null) item { Text(stringResource(R.string.admin_empty)) }
            items(matches) { entry ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${entry.name} · #${entry.id}", style = MaterialTheme.typography.titleMedium)
                        if (entry.id == defaultId) Text(stringResource(R.string.admin_default_group))
                        FlowRow {
                            TextButton(enabled = !task.busy, onClick = { selected = entry }) {
                                Text(stringResource(R.string.admin_permissions))
                            }
                            TextButton(enabled = !task.busy, onClick = { edit = GroupEdit.Rename(entry) }) {
                                Text(stringResource(R.string.rename))
                            }
                            TextButton(enabled = !task.busy, onClick = { edit = GroupEdit.Copy(entry) }) {
                                Text(stringResource(R.string.admin_copy))
                            }
                            TextButton(enabled = !task.busy && entry.id != defaultId,
                                onClick = { edit = GroupEdit.Delete(entry) }) {
                                Text(stringResource(R.string.delete))
                            }
                        }
                    }
                }
            }
        }
    }
    edit?.let { change ->
        val label = change.group?.let { "${it.name} · #${it.id}" } ?: stringResource(kind.title)
        if (change is GroupEdit.Delete) {
            AdminConfirm(change.action, stringResource(R.string.admin_delete_group, label),
                dismiss = { edit = null }) { apply(change) }
        } else {
            var name by remember(change) { mutableStateOf((change as? GroupEdit.Rename)?.source?.name.orEmpty()) }
            AlertDialog(onDismissRequest = { edit = null },
                title = { Text(stringResource(change.action) + " · " + label, maxLines = 2) },
                text = { AdminField(R.string.name, name) { name = it } },
                confirmButton = {
                    TextButton(enabled = name.isNotBlank() && name.trim() != change.group?.name,
                        onClick = { apply(change, name) }) { Text(stringResource(change.action)) }
                },
                dismissButton = { TextButton(onClick = { edit = null }) { Text(stringResource(R.string.cancel)) } })
        }
    }
}
