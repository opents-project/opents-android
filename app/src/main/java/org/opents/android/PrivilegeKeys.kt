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
import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.ui.platform.LocalContext

internal val GroupKind.title: Int get() =
    if (this == GroupKind.SERVER) R.string.admin_server_group else R.string.admin_room_group

@Composable
internal fun GroupKindPicker(kind: GroupKind, enabled: Boolean, select: (GroupKind) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GroupKind.entries.forEach {
            FilterChip(kind == it, { if (it != kind) select(it) }, enabled = enabled,
                label = { Text(stringResource(it.title)) })
        }
    }
}

@Composable
internal fun PrivilegeKeys(target: ServerAdminTarget) {
    val task = rememberAdminTask(target)
    var keys by remember { mutableStateOf(emptyList<ServerPrivilegeKey>()) }
    var groups by remember { mutableStateOf(emptyList<ListedGroup>()) }
    var rooms by remember { mutableStateOf(emptyList<MemberDestination>()) }
    var kind by remember { mutableStateOf(GroupKind.SERVER) }
    var group by remember { mutableStateOf<ListedGroup?>(null) }
    var room by remember { mutableStateOf<MemberDestination?>(null) }
    var description by remember { mutableStateOf("") }
    var created by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<String?>(null) }

    suspend fun AdminTask.reload() {
        val response = request { listPrivilegeKeys(it) }
        keys = response.keys
        val options = GroupKind.entries.map { type -> request { listAssignableGroups(type, it) } }
        groups = options.flatMap { it.groups }
        rooms = memberDestinations(request { snapshot() }.rooms, 0uL)
        group = group?.takeIf { it in groups }
        room = room?.takeIf { it in rooms }
        failed(response.error ?: options[kind.ordinal].error)
    }
    fun refresh() = task.run { created = null; reload() }
    LaunchedEffect(target) { refresh() }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        AdminStatus(task, ::refresh)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
            item {
                GroupKindPicker(kind, !task.busy) { kind = it; group = null; refresh() }
                val choices = groups.filter { it.kind == kind }
                if (choices.isEmpty() && !task.busy) Text(stringResource(R.string.admin_key_none))
                AdminChoice(R.string.admin_group, choices, group, !task.busy,
                    { "${it.name} · #${it.id}" }) { group = it }
                if (kind == GroupKind.ROOM) AdminChoice(R.string.room, rooms, room, !task.busy,
                    { "${it.path} · #${it.id}" }) { room = it }
                AdminField(R.string.description, description, !task.busy) { description = it }
                val selected = group
                val destination = if (kind == GroupKind.SERVER) 0uL else room?.id
                Button(enabled = !task.busy && selected != null && destination != null, onClick = {
                    if (selected != null && destination != null) task.run {
                        val result = request { createPrivilegeKey(kind, selected.id, destination, description, it) }
                        if (failed(result.error)) return@run
                        created = checkNotNull(result.key)
                        description = ""
                        group = null
                        reload()
                    }
                }) { Text(stringResource(R.string.admin_create)) }
                HorizontalDivider()
            }
            created?.let { key ->
                item {
                    Text(stringResource(R.string.admin_key_created))
                    KeyActions(key, !task.busy) { pending = key }
                }
            }
            if (keys.isEmpty() && !task.busy && task.issue == null) item { Text(stringResource(R.string.admin_empty)) }
            items(keys.filterNot { it.key == created }) { entry ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        val label = groups.firstOrNull { it.kind == entry.kind && it.id == entry.groupId }?.name
                        Text(stringResource(entry.kind.title) + " · " + (label ?: "#${entry.groupId}"))
                        if (entry.kind == GroupKind.ROOM) Text(rooms.firstOrNull { it.id == entry.roomId }?.path ?: "#${entry.roomId}")
                        if (entry.description.isNotEmpty()) Text(entry.description)
                        Text(adminDate(entry.createdAt), style = MaterialTheme.typography.bodySmall)
                        KeyActions(entry.key, !task.busy) { pending = entry.key }
                    }
                }
            }
        }
    }
    pending?.let { key ->
        AdminConfirm(R.string.admin_revoke, stringResource(R.string.admin_revoke_check, key.takeLast(6)),
            dismiss = { pending = null }) {
            pending = null
            task.run {
                if (!failed(request { revokePrivilegeKey(key, it) })) {
                    if (created == key) created = null
                    keys = keys.filterNot { it.key == key }
                    reload()
                }
            }
        }
    }
}

@Composable
private fun KeyActions(key: String, enabled: Boolean, revoke: () -> Unit) {
    val context = LocalContext.current
    Text("…${key.takeLast(6)}")
    FlowRow {
        TextButton(enabled = enabled, onClick = {
            val clip = ClipData.newPlainText(context.getString(R.string.admin_keys), key)
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }) { Text(stringResource(R.string.admin_copy)) }
        TextButton(enabled = enabled, onClick = revoke) { Text(stringResource(R.string.admin_revoke)) }
    }
}
