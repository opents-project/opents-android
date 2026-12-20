package org.opents.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import uniffi.opents_core.Room
import uniffi.opents_core.RoomMember

internal enum class ManagementOption(val label: Int) {
    MOVE(R.string.member_move_to_room),
    KICK_ROOM(R.string.member_kick_room),
    KICK_SERVER(R.string.member_kick_server),
    BAN_ONE_HOUR(R.string.member_ban_hour),
}

internal data class ManagementRequest(val target: MemberGroupTarget, val option: ManagementOption)

@Composable
internal fun MemberManagement(
    model: ConnectionModel,
    member: RoomMember,
    enabled: Boolean,
    menu: Boolean = false,
    onSelect: (ManagementRequest) -> Unit,
) {
    if (member.isSelf || member.uid.isNullOrBlank() || member.databaseId == 0uL) return
    HorizontalDivider()
    if (menu) {
        var expanded by remember(member.clientId, member.databaseId, member.uid) { mutableStateOf(false) }
        Box {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.member_manage)) },
                trailingIcon = { Icon(painterResource(R.drawable.ic_home_expand), null) },
                enabled = enabled,
                onClick = { expanded = true },
            )
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                ManagementOptions(model, member, enabled, menu = true) {
                    expanded = false
                    onSelect(it)
                }
            }
        }
    } else {
        ManagementOptions(model, member, enabled, menu = false, onSelect = onSelect)
    }
}

@Composable
private fun ManagementOptions(
    model: ConnectionModel,
    member: RoomMember,
    enabled: Boolean,
    menu: Boolean,
    onSelect: (ManagementRequest) -> Unit,
) {
    for (option in ManagementOption.entries) {
        val available = enabled && (option != ManagementOption.MOVE || (model.snapshot?.rooms?.size ?: 0) > 1)
        val select: () -> Unit = {
            model.memberGroupTarget(member, verifyLive = false)?.let { onSelect(ManagementRequest(it, option)) }
        }
        val label: @Composable () -> Unit = {
            val destructive = option != ManagementOption.MOVE
            Text(stringResource(option.label),
                color = if (destructive && available) MaterialTheme.colorScheme.error else LocalContentColor.current)
        }
        if (menu) DropdownMenuItem(text = label, enabled = available, onClick = select)
        else TextButton(enabled = available, onClick = select) { label() }
    }
}

internal data class MemberDestination(val id: ULong, val path: String)

internal fun memberDestinations(rooms: List<Room>, source: ULong): List<MemberDestination> = buildList {
    val paths = mutableMapOf<ULong, String>()
    for ((room, _) in orderedRooms(rooms)) {
        val path = paths[room.parent]?.let { "$it / ${room.name}" } ?: room.name
        paths[room.id] = path
        if (room.id != source) add(MemberDestination(room.id, path))
    }
}

@Composable
internal fun MemberManagementDialog(
    model: ConnectionModel,
    request: ManagementRequest,
    onSubmitted: () -> Unit = {},
    dismiss: () -> Unit,
) {
    val state = model.snapshot
    val target = request.target
    val member = target.memberIn(state)
    if (state == null || member == null || member.isSelf) {
        LaunchedEffect(request) { dismiss() }
        return
    }
    val moving = request.option == ManagementOption.MOVE
    val rooms = if (moving) remember(state.rooms, target.roomId) {
        memberDestinations(state.rooms, target.roomId)
    } else emptyList()
    var query by remember(request) { mutableStateOf("") }
    var selection by remember(request) { mutableStateOf<MemberDestination?>(null) }
    val destination = selection?.takeIf { it in rooms }
    val choosing = moving && destination == null
    var submitted by remember(request) { mutableStateOf(false) }
    val cancel: () -> Unit = {
        if (destination != null) selection = null else dismiss()
    }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(request.option.label)) },
        text = {
            if (choosing) {
                val matches = remember(rooms, query) {
                    val term = query.trim().searchForm()
                    if (term.isEmpty()) rooms else rooms.filter { term in it.path.searchForm() }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(stringResource(R.string.member_find_room), query) { query = it }
                    if (matches.isEmpty()) Text(stringResource(R.string.member_no_rooms))
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(matches, key = { it.id.toLong() }) { room ->
                            Text(room.path, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clickable(role = Role.Button) { selection = room }
                                .padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            } else {
                val message = when (request.option) {
                    ManagementOption.MOVE -> stringResource(R.string.member_move_confirm, member.name, destination!!.path)
                    ManagementOption.KICK_ROOM -> stringResource(R.string.member_kick_room_confirm, member.name)
                    ManagementOption.KICK_SERVER -> stringResource(R.string.member_kick_server_confirm, member.name)
                    ManagementOption.BAN_ONE_HOUR -> stringResource(R.string.member_ban_hour_confirm, member.name)
                }
                Text(message, Modifier.verticalScroll(rememberScrollState()))
            }
        },
        confirmButton = {
            if (!choosing) {
                TextButton(enabled = !submitted, onClick = {
                    if (submitted) return@TextButton
                    val action = when (request.option) {
                        ManagementOption.MOVE -> MemberAction.Move(destination!!.id)
                        ManagementOption.KICK_ROOM -> MemberAction.KickRoom
                        ManagementOption.KICK_SERVER -> MemberAction.KickServer
                        ManagementOption.BAN_ONE_HOUR -> MemberAction.BanOneHour
                    }
                    submitted = true
                    dismiss()
                    model.manageMember(target, action)
                    onSubmitted()
                }) {
                    Text(stringResource(request.option.label),
                        color = if (moving) LocalContentColor.current else MaterialTheme.colorScheme.error)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = cancel) {
                Text(stringResource(if (destination != null) R.string.connected_menu_back else R.string.cancel))
            }
        },
    )
}
