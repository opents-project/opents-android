package org.opents.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import uniffi.opents_core.ServerBan
import uniffi.opents_core.ServerComplaint
import uniffi.opents_core.Session
import java.text.DateFormat
import java.util.Date

internal class ServerAdminTarget(
    val session: Session,
    val generation: ULong,
    val server: String,
    selected: () -> Boolean,
) {
    val isCurrent: () -> Boolean = {
        selected() && session.snapshot().let {
            !it.reconnecting && it.currentRoom != null && it.audioGeneration == generation
        }
    }
}

private enum class ServerAdminPage(val title: Int, val icon: Int) {
    PROPERTIES(R.string.admin_properties, R.drawable.ic_menu_settings),
    KEYS(R.string.admin_keys, R.drawable.ic_menu_key),
    LOG(R.string.admin_log, R.drawable.ic_menu_diagnostics),
    MEMBERS(R.string.admin_members, R.drawable.ic_menu_contacts),
    EFFECTIVE(R.string.admin_effective, R.drawable.ic_menu_identity),
    DIRECT(R.string.admin_direct, R.drawable.ic_menu_press_key),
    GROUPS(R.string.admin_groups, R.drawable.ic_menu_contacts),
    BANS(R.string.server_bans, R.drawable.ic_tree_blocked),
    COMPLAINTS(R.string.server_complaints, R.drawable.ic_menu_envelope),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ServerManagement(target: ServerAdminTarget, close: () -> Unit) {
    var page by rememberSaveable { mutableStateOf<ServerAdminPage?>(null) }
    val back: () -> Unit = { if (page == null) close() else page = null }
    FullScreenDialog(onDismissRequest = back) {
        Scaffold(topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(page?.title ?: R.string.server_management))
                        Text(target.server, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_mail_back), stringResource(R.string.connected_menu_back))
                    }
                },
            )
        }) { insets ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)) {
                val wide = maxWidth >= 840.dp
                Row(Modifier.fillMaxSize()) {
                    if (wide || page == null) {
                        val width = if (wide) Modifier.width(292.dp) else Modifier.fillMaxWidth()
                        Column(width.verticalScroll(rememberScrollState()).padding(12.dp)) {
                            ServerAdminPage.entries.forEach { item ->
                                NavigationDrawerItem(
                                    label = { Text(stringResource(item.title)) },
                                    icon = { Icon(painterResource(item.icon), null) },
                                    selected = page == item,
                                    onClick = { page = item },
                                    badge = { if (!wide) Icon(painterResource(R.drawable.ic_menu_chevron), null) },
                                )
                            }
                        }
                        if (wide) VerticalDivider()
                    }
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                            when (page) {
                                null -> if (wide) Text(stringResource(R.string.admin_choose),
                                    Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                ServerAdminPage.PROPERTIES -> ServerPropertyEditor(target)
                                ServerAdminPage.MEMBERS -> ServerMembers(target)
                                ServerAdminPage.LOG -> ServerLog(target)
                                ServerAdminPage.KEYS -> PrivilegeKeys(target)
                                ServerAdminPage.EFFECTIVE -> EffectivePermissions(target)
                                ServerAdminPage.DIRECT -> DirectPermissions(target)
                                ServerAdminPage.GROUPS -> PermissionGroups(target)
                                ServerAdminPage.BANS -> BanList(target)
                                ServerAdminPage.COMPLAINTS -> ComplaintList(target)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BanList(target: ServerAdminTarget) {
    ModerationList<ServerBan>(
        target, R.string.no_bans, R.string.unban,
        load = { target.session.listServerBans(target.generation).let { it.bans to it.error } },
        remove = { target.session.removeServerBan(it.id, target.generation) },
        confirmation = { stringResource(R.string.remove_ban_confirm, it.id.toString(), it.nickname.ifBlank { it.name }.ifBlank { it.ip }.ifBlank { it.uid }.ifBlank { "—" }) },
    ) { ban ->
        Text(stringResource(R.string.ban_id, ban.id.toString()), style = MaterialTheme.typography.labelMedium)
        if (ban.nickname.isNotBlank()) Text(ban.nickname, style = MaterialTheme.typography.titleMedium)
        if (ban.ip.isNotEmpty()) Text(stringResource(R.string.ban_ip, ban.ip))
        if (ban.name.isNotEmpty()) Text(stringResource(R.string.ban_name, ban.name))
        if (ban.uid.isNotEmpty()) Text("UID · ${ban.uid}")
        if (ban.reason.isNotBlank()) Text(ban.reason)
    }
}

@Composable
private fun ComplaintList(target: ServerAdminTarget) {
    ModerationList<ServerComplaint>(
        target, R.string.no_complaints, R.string.remove_complaint,
        load = { target.session.listServerComplaints(target.generation).let { it.complaints to it.error } },
        remove = { target.session.removeServerComplaint(it.targetDatabaseId, it.reporterDatabaseId, target.generation) },
        confirmation = { stringResource(R.string.remove_complaint_confirm, it.reporterName, it.targetName) },
    ) { entry ->
        Text(stringResource(R.string.complaint_about, entry.targetName), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.complaint_by, entry.reporterName,
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(entry.submittedAt * 1000))),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (entry.reason.isNotBlank()) Text(entry.reason)
    }
}

@Composable
private fun <T : Any> ModerationList(
    target: ServerAdminTarget,
    empty: Int,
    action: Int,
    load: suspend () -> Pair<List<T>, String?>,
    remove: suspend (T) -> String?,
    confirmation: @Composable (T) -> String,
    details: @Composable (T) -> Unit,
) {
    var records by remember { mutableStateOf<List<T>>(emptyList()) }
    var pending by remember { mutableStateOf<T?>(null) }
    var issue by remember { mutableStateOf<OperationIssue?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun update(removing: T? = null) {
        if (busy || !target.isCurrent()) return
        busy = true
        issue = null
        scope.launch {
            try {
                if (removing != null) {
                    val failure = remove(removing)
                    if (!target.isCurrent()) return@launch
                    if (failure != null) {
                        issue = OperationIssue.fromCore(failure, R.string.operation_failed)
                        return@launch
                    }
                    records = records - removing
                }
                val (rows, failure) = load()
                if (!target.isCurrent()) return@launch
                records = if (failure == null) rows else emptyList()
                issue = failure?.let { OperationIssue.fromCore(it, R.string.operation_failed) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                issue = OperationIssue(R.string.operation_failed, details = e.localizedMessage)
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(target) { update() }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            issue?.let { Text(it.message(), Modifier.weight(1f), color = MaterialTheme.colorScheme.error) }
                ?: Spacer(Modifier.weight(1f))
            IconButton(onClick = { update() }, enabled = !busy) {
                Icon(painterResource(R.drawable.ic_mail_refresh), stringResource(R.string.refresh))
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (records.isEmpty() && issue == null && !busy) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(records) { entry ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        details(entry)
                        TextButton(
                            modifier = Modifier.align(Alignment.End),
                            onClick = { pending = entry }, enabled = !busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) { Text(stringResource(action)) }
                    }
                }
            }
        }
    }
    pending?.let { entry ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(action)) },
            text = { Text(confirmation(entry), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = { pending = null; update(entry) }) {
                    Text(stringResource(action), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
