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

private data class OnlineMember(val room: ULong, val client: UShort, val database: ULong, val title: String)

private fun Snapshot.onlineMembers() = rooms.flatMap { room ->
    room.memberDetails.filter { it.databaseId != 0uL }.map {
        OnlineMember(room.id, it.clientId, it.databaseId, "${it.name} · #${it.databaseId} · ${room.name}")
    }
}

@Composable
private fun PermissionSource.label() = when (this) {
    is PermissionSource.ServerGroup -> stringResource(R.string.admin_server_group) + " #$groupId"
    is PermissionSource.Client -> stringResource(R.string.admin_member) + " #$clientDbId"
    is PermissionSource.Room -> stringResource(R.string.room) + " #$roomId"
    is PermissionSource.RoomGroup -> stringResource(R.string.admin_room_group) + " #$groupId · " +
        stringResource(R.string.room) + " #$roomId"
    is PermissionSource.RoomClient -> stringResource(R.string.admin_room_member) + " #$clientDbId · " +
        stringResource(R.string.room) + " #$roomId"
}

@Composable
internal fun permissionFlags(negated: Boolean, skip: Boolean): String =
    (if (negated) " · " + stringResource(R.string.admin_negated) else "") +
        (if (skip) " · " + stringResource(R.string.admin_skip) else "")

@Composable
internal fun EffectivePermissions(target: ServerAdminTarget) {
    val task = rememberAdminTask(target)
    var members by remember { mutableStateOf(emptyList<OnlineMember>()) }
    var member by remember { mutableStateOf<OnlineMember?>(null) }
    var rows by remember { mutableStateOf(emptyList<EffectivePermission>()) }
    var search by remember { mutableStateOf("") }
    fun load(chosen: OnlineMember?) = task.run {
        rows = emptyList()
        members = request { snapshot() }.onlineMembers()
        member = chosen?.takeIf { it in members }
        if (chosen == null) return@run
        if (member == null) {
            failed("Member is no longer available")
            return@run
        }
        val result = request { memberPermissionOverview(chosen.client, chosen.database, chosen.room, it) }
        if (failed(result.error, result.denied, result.missingPermission)) return@run
        val overview = checkNotNull(result.overview)
        check(overview.clientDbId == chosen.database && overview.roomId == chosen.room)
        rows = overview.permissions
    }
    LaunchedEffect(target) { load(null) }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        AdminStatus(task) { load(member) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                AdminChoice(R.string.admin_member, members, member, !task.busy, { it.title }) { load(it) }
                AdminField(R.string.admin_search_permission, search) { search = it }
            }
            val matches = rows.filter { "${it.name.orEmpty()} #${it.id}".contains(search.trim(), true) }
            if (matches.isEmpty() && !task.busy && task.issue == null) item { Text(stringResource(R.string.admin_empty)) }
            items(matches) { permission ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${permission.name.orEmpty()} #${permission.id} · ${permission.effectiveValue ?: "—"}",
                            style = MaterialTheme.typography.titleSmall)
                        permission.assignments.forEach { rule ->
                            Text(rule.source.label() + " · ${rule.value}" + permissionFlags(rule.negated, rule.skip) +
                                if (rule.setsEffectiveValue) " · " + stringResource(R.string.admin_applied) else "")
                        }
                    }
                }
            }
        }
    }
}

internal enum class DirectScope(val label: Int) {
    MEMBER(R.string.admin_member), ROOM(R.string.room), ROOM_MEMBER(R.string.admin_room_member);

    fun subject(database: String, room: ULong?): DirectPermissionTarget? {
        val id = database.toULongOrNull()?.takeIf { it > 0uL }
        val channel = room?.takeIf { it > 0uL }
        return when (this) {
            MEMBER -> DirectPermissionTarget.Client(id ?: return null)
            ROOM -> DirectPermissionTarget.Room(channel ?: return null)
            ROOM_MEMBER -> DirectPermissionTarget.RoomClient(channel ?: return null, id ?: return null)
        }
    }
}

@Composable
internal fun DirectPermissions(target: ServerAdminTarget) {
    val task = rememberAdminTask(target)
    var members by remember { mutableStateOf(emptyList<OnlineMember>()) }
    var rooms by remember { mutableStateOf(emptyList<MemberDestination>()) }
    var scope by remember { mutableStateOf(DirectScope.MEMBER) }
    var database by remember { mutableStateOf("") }
    var room by remember { mutableStateOf<MemberDestination?>(null) }
    var editing by remember { mutableStateOf<DirectPermissionTarget?>(null) }
    fun refresh() = task.run {
        val state = request { snapshot() }
        members = state.onlineMembers()
        rooms = memberDestinations(state.rooms, 0uL)
        room = room?.takeIf { it in rooms }
    }
    LaunchedEffect(target) { refresh() }
    val subject = editing
    if (subject != null) {
        val title = listOfNotNull(stringResource(scope.label), room?.path?.takeIf { scope != DirectScope.MEMBER },
            "#$database".takeIf { scope != DirectScope.ROOM }).joinToString(" · ")
        PermissionRules(target, RuleTarget.Direct(subject), title) { editing = null; refresh() }
        return
    }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        AdminStatus(task, ::refresh)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DirectScope.entries.forEach {
                        FilterChip(scope == it, { scope = it }, label = { Text(stringResource(it.label)) })
                    }
                }
            }
            if (scope != DirectScope.MEMBER) item {
                AdminChoice(R.string.room, rooms, room, !task.busy, { "${it.path} · #${it.id}" }) { room = it }
            }
            if (scope != DirectScope.ROOM) item {
                AdminChoice(R.string.admin_member, members, members.find { it.database.toString() == database },
                    !task.busy, { it.title }) { database = it.database.toString() }
                AdminField(R.string.admin_dbid, database, !task.busy) { database = it }
            }
            item {
                val choice = scope.subject(database, room?.id)
                Button(onClick = { editing = choice }, enabled = choice != null && !task.busy) {
                    Text(stringResource(R.string.admin_permissions))
                }
            }
        }
    }
}
