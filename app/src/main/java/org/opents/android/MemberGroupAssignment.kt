package org.opents.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.opents_core.GroupKind
import uniffi.opents_core.ListedGroup
import uniffi.opents_core.RoomMember
import uniffi.opents_core.Session
import uniffi.opents_core.Snapshot

internal data class MemberGroupTarget(
    val session: Session,
    val generation: ULong,
    val identity: String,
    val roomId: ULong,
    val clientId: UShort,
    val databaseId: ULong,
    val uid: String,
) {
    fun memberIn(snapshot: Snapshot?): RoomMember? =
        snapshot?.takeIf {
            !it.reconnecting && it.currentChannel != null && it.audioGeneration == generation && it.identityUid == identity
        }
            ?.rooms?.firstOrNull { it.id == roomId }?.memberDetails
            ?.firstOrNull { it.clientId == clientId && it.databaseId == databaseId && it.uid == uid }
}

private sealed interface MemberGroupChange {
    val group: ListedGroup
    fun applied(member: RoomMember): Boolean
    fun unchanged(member: RoomMember): Boolean
    suspend fun send(target: MemberGroupTarget): String?

    data class Server(override val group: ListedGroup, val assigned: Boolean) : MemberGroupChange {
        override fun applied(member: RoomMember) = member.serverGroups.any { it.id == group.id } != assigned
        override fun unchanged(member: RoomMember) = !applied(member)
        override suspend fun send(target: MemberGroupTarget) = target.session.setMemberServerGroup(
            group.id, target.clientId, target.databaseId, !assigned, target.generation,
        ).error
    }

    data class Channel(
        override val group: ListedGroup,
        val previous: ULong?,
        val inheritedFrom: ULong?,
    ) : MemberGroupChange {
        override fun applied(member: RoomMember) = member.channelGroup?.id == group.id
        override fun unchanged(member: RoomMember) =
            member.channelGroup?.id == previous && member.inheritedChannelGroupFrom == inheritedFrom

        override suspend fun send(target: MemberGroupTarget) = target.session.setMemberChannelGroup(
            group.id, target.clientId, target.databaseId, target.roomId, target.generation,
        ).error
    }
}

@Composable
internal fun MemberGroupAssignmentDialog(
    model: ConnectionModel,
    kind: GroupKind,
    target: MemberGroupTarget,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val member = target.memberIn(model.snapshot)
    var catalog by remember(target, kind) { mutableStateOf<List<ListedGroup>?>(null) }
    var retry by remember(target, kind) { mutableStateOf(0) }
    var error by remember(target, kind) { mutableStateOf<OperationIssue?>(null) }
    var saving by remember(target, kind) { mutableStateOf(false) }
    var confirmSelf by remember(target, kind) { mutableStateOf<MemberGroupChange?>(null) }
    var awaiting by remember(target, kind) { mutableStateOf<MemberGroupChange?>(null) }
    var timedOut by remember(target, kind) { mutableStateOf(false) }

    LaunchedEffect(member == null) { if (member == null) close() }
    LaunchedEffect(target, kind, retry) {
        catalog = null
        error = null
        if (model.liveGroupMember(target) == null) {
            close()
            return@LaunchedEffect
        }
        val response = target.session.listAssignableGroups(kind, target.generation)
        val loadError = response.error
        if (model.liveGroupMember(target) == null) {
            close()
        } else if (loadError == null) {
            catalog = response.groups
        } else {
            error = OperationIssue.fromCore(loadError, R.string.operation_failed)
        }
    }
    LaunchedEffect(awaiting) {
        if (awaiting == null) return@LaunchedEffect
        delay(3_000)
        timedOut = true
    }
    LaunchedEffect(awaiting, member) {
        val change = awaiting
        if (change != null && member != null && change.applied(member)) {
            awaiting = null
            timedOut = false
        }
    }

    fun submit(change: MemberGroupChange, confirmed: Boolean = false) {
        if (saving || awaiting != null || catalog?.any { it.id == change.group.id } != true) return
        val live = model.liveGroupMember(target)
        if (live == null) {
            close()
            return
        }
        if (!change.unchanged(live)) {
            error = OperationIssue(R.string.member_group_selection_changed)
            return
        }
        if (live.isSelf && !confirmed) {
            confirmSelf = change
            return
        }
        saving = true
        error = null
        scope.launch {
            val failure = change.send(target)
            if (model.liveGroupMember(target) == null) {
                close()
            } else if (failure != null) {
                error = OperationIssue.fromCore(failure, R.string.operation_failed)
            } else if (target.memberIn(model.snapshot)?.let(change::applied) != true) {
                timedOut = false
                awaiting = change
            }
            saving = false
        }
    }

    if (member == null) return
    val available = catalog.orEmpty()
    val assigned = if (kind == GroupKind.SERVER) member.serverGroups else listOfNotNull(member.channelGroup)
    val selectedIds = assigned.map { it.id }.toSet()
    val selectableIds = available.map { it.id }.toSet()
    val options = (available + assigned.filter { it.id !in selectableIds }).sortedBy { it.id }
    val loading = catalog == null && error == null

    AlertDialog(
        onDismissRequest = { if (!saving) close() },
        title = {
            Text(stringResource(if (kind == GroupKind.SERVER) {
                R.string.member_assign_server_groups
            } else {
                R.string.member_assign_channel_group
            }))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(member.name, style = MaterialTheme.typography.titleSmall)
                if (kind == GroupKind.CHANNEL) {
                    model.snapshot?.rooms?.firstOrNull { it.id == target.roomId }?.let {
                        Text(stringResource(R.string.member_in_channel, it.name))
                    }
                }
                if (loading || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it.message(), color = MaterialTheme.colorScheme.error) }
                if (awaiting != null) {
                    Text(stringResource(if (timedOut) R.string.member_group_pending else R.string.member_group_confirming))
                }
                if (options.isEmpty() && catalog != null) Text(stringResource(R.string.member_group_empty))
                LazyColumn(
                    modifier = Modifier.heightIn(max = 340.dp).then(
                        if (kind == GroupKind.CHANNEL) Modifier.selectableGroup() else Modifier,
                    ),
                ) {
                    items(options, key = { it.id.toString() }) { group ->
                        val chosen = group.id in selectedIds
                        val editable = group.id in selectableIds && !saving && awaiting == null &&
                            (kind == GroupKind.SERVER || !chosen)
                        val action = {
                            if (kind == GroupKind.SERVER) {
                                submit(MemberGroupChange.Server(group, chosen))
                            } else {
                                submit(MemberGroupChange.Channel(group, member.channelGroup?.id, member.inheritedChannelGroupFrom))
                            }
                        }
                        GroupAssignmentRow(group, kind, chosen, editable,
                            inherited = kind == GroupKind.CHANNEL && chosen && member.inheritedChannelGroupFrom != null,
                            onChoose = action)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = close, enabled = !saving) { Text(stringResource(R.string.close)) }
        },
        dismissButton = if (catalog == null && error != null) {
            { TextButton(onClick = { retry++ }) { Text(stringResource(R.string.connection_retry)) } }
        } else null,
    )
    confirmSelf?.let { change ->
        AlertDialog(
            onDismissRequest = { confirmSelf = null },
            title = { Text(stringResource(R.string.member_group_confirm_self_title)) },
            text = { Text(stringResource(R.string.member_group_confirm_self, change.group.name)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmSelf = null
                    submit(change, confirmed = true)
                }) { Text(stringResource(R.string.member_group_apply)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSelf = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun GroupAssignmentRow(
    group: ListedGroup,
    kind: GroupKind,
    chosen: Boolean,
    editable: Boolean,
    inherited: Boolean,
    onChoose: () -> Unit,
) {
    val modifier = if (kind == GroupKind.SERVER) {
        Modifier.toggleable(value = chosen, enabled = editable, role = Role.Checkbox) { onChoose() }
    } else {
        Modifier.selectable(selected = chosen, enabled = editable, role = Role.RadioButton, onClick = onChoose)
    }
    ListItem(
        modifier = modifier,
        headlineContent = { Text(group.name) },
        supportingContent = if (inherited) {
            { Text(stringResource(R.string.member_group_inherited)) }
        } else null,
        leadingContent = {
            if (kind == GroupKind.SERVER) {
                Checkbox(chosen, onCheckedChange = null, enabled = editable)
            } else {
                RadioButton(chosen, onClick = null, enabled = editable || chosen)
            }
        },
    )
}
