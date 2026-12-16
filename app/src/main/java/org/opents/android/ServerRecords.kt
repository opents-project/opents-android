package org.opents.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import uniffi.opents_core.*
import java.text.DateFormat
import java.util.Date

internal fun ServerProperties.patch(name: String, welcome: String, maximum: String): ServerPropertyPatch? {
    val limit = maximum.trim().toUShortOrNull() ?: return null
    if (name.isBlank()) return null
    return ServerPropertyPatch(
        name.trim().takeIf { name != this.name && it != this.name },
        welcome.takeUnless { it == welcomeMessage },
        limit.takeUnless { it == maxClients },
    ).takeIf { it.name != null || it.welcomeMessage != null || it.maxClients != null }
}

@Composable
internal fun ServerPropertyEditor(target: ServerAdminTarget) {
    val task = rememberAdminTask(target)
    var baseline by remember { mutableStateOf<ServerProperties?>(null) }
    var name by remember { mutableStateOf("") }
    var welcome by remember { mutableStateOf("") }
    var maximum by remember { mutableStateOf("") }
    fun load() = task.run {
        val response = request { readServerProperties(it) }
        if (failed(response.error)) return@run
        val data = checkNotNull(response.properties)
        val old = baseline
        if (old == null || name == old.name) name = data.name
        if (old == null || welcome == old.welcomeMessage) welcome = data.welcomeMessage
        if (old == null || maximum == old.maxClients.toString()) maximum = data.maxClients.toString()
        baseline = data
    }
    LaunchedEffect(target) { load() }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AdminStatus(task, ::load)
        val data = baseline ?: return@Column
        val patch = data.patch(name, welcome, maximum)
        AdminField(R.string.name, name, !task.busy) { name = it; task.saved = false }
        AdminField(R.string.admin_maximum, maximum, !task.busy) { maximum = it; task.saved = false }
        AdminField(R.string.admin_welcome, welcome, !task.busy, 4) { welcome = it; task.saved = false }
        data.fileQuota?.let {
            QuotaUsage(R.string.room_file_quota_downloads, it.downloadedThisMonth, it.downloadLimitMib)
            QuotaUsage(R.string.room_file_quota_uploads, it.uploadedThisMonth, it.uploadLimitMib)
        }
        Button(enabled = patch != null && !task.busy, onClick = {
            if (patch != null) task.run {
                if (!failed(request { editServerProperties(patch, it) })) {
                    name = patch.name ?: data.name
                    maximum = (patch.maxClients ?: data.maxClients).toString()
                    baseline = data.copy(name = name, welcomeMessage = welcome, maxClients = maximum.toUShort())
                    saved = true
                }
            }
        }) { Text(stringResource(R.string.save)) }
    }
}

internal fun adminDate(seconds: Long): String = DateFormat.getDateTimeInstance(
    DateFormat.SHORT, DateFormat.SHORT).format(Date(seconds * 1000))

@Composable
internal fun ServerMembers(target: ServerAdminTarget) {
    val task = rememberAdminTask(target)
    var members by remember { mutableStateOf(emptyList<ServerMemberRecord>()) }
    var next by remember { mutableStateOf<UInt?>(null) }
    var search by remember { mutableStateOf("") }
    fun load(offset: UInt = 0u) = task.run {
        val page = request { listServerMembers(offset, it) }
        if (failed(page.error)) return@run
        members = ((if (offset == 0u) emptyList() else members) + page.members).distinctBy { it.databaseId }
        next = page.nextOffset?.takeIf { it > offset }
    }
    LaunchedEffect(target) { load() }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        AdminStatus(task) { load() }
        AdminField(R.string.admin_search, search) { search = it }
        val rows = members.filter { it.name.contains(search.trim(), true) || it.databaseId.toString().contains(search.trim()) }
        LazyColumn {
            if (rows.isEmpty() && !task.busy && task.issue == null) item { Text(stringResource(R.string.admin_empty)) }
            items(rows) { member ->
                ListItem(headlineContent = { Text("${member.name} · #${member.databaseId}") },
                    supportingContent = {
                        if (member.lastConnected > 0) Text(stringResource(R.string.admin_last, adminDate(member.lastConnected)))
                    })
            }
            next?.let { offset -> item {
                TextButton(enabled = !task.busy, onClick = { load(offset) }) { Text(stringResource(R.string.admin_more)) }
            } }
        }
    }
}

internal data class LogLine(val text: String) {
    private val fields = text.split('|', limit = 5).takeIf { it.size == 5 }
    val level = fields?.get(1)?.trim().orEmpty()
    val category = fields?.get(2)?.trim().orEmpty()
}

internal fun mergeLogs(previous: List<LogLine>, page: List<String>): List<LogLine> {
    val overlap = (minOf(previous.size, page.size) downTo 0).first { count ->
        (0 until count).all { previous[previous.size - count + it].text == page[it] }
    }
    return previous + page.drop(overlap).map(::LogLine)
}

@Composable
internal fun ServerLog(target: ServerAdminTarget) {
    val task = rememberAdminTask(target)
    var lines by remember { mutableStateOf(emptyList<LogLine>()) }
    var next by remember { mutableStateOf<ULong?>(null) }
    var search by remember { mutableStateOf("") }
    var level by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("") }
    fun load(cursor: ULong? = null) = task.run {
        when (val page = request { readServerLog(cursor, it) }) {
            is ServerLogResponse.PermissionDenied -> failed(null, true, page.permission)
            is ServerLogResponse.Failed -> failed(page.message)
            is ServerLogResponse.Page -> {
                lines = mergeLogs(if (cursor == null) emptyList() else lines, page.lines)
                next = page.olderCursor?.takeIf { cursor == null || it < cursor }
            }
        }
    }
    LaunchedEffect(target) { load() }
    val all = stringResource(R.string.admin_all)
    val rows = lines.filter { it.text.contains(search.trim(), true) && (level.isEmpty() || level == it.level) &&
        (category.isEmpty() || category == it.category) }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        AdminStatus(task) { load() }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                AdminField(R.string.admin_search, search) { search = it }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminChoice(R.string.admin_level, (lines.map { it.level } + "").distinct().sorted(),
                        level, !task.busy, { it.ifEmpty { all } }) { level = it }
                    AdminChoice(R.string.admin_category, (lines.map { it.category } + "").distinct().sorted(),
                        category, !task.busy, { it.ifEmpty { all } }) { category = it }
                }
            }
            if (rows.isEmpty() && !task.busy && task.issue == null) item { Text(stringResource(R.string.admin_empty)) }
            items(rows) { SelectionContainer { Text(it.text, style = MaterialTheme.typography.bodySmall) } }
            next?.let { cursor -> item {
                TextButton(enabled = !task.busy, onClick = { load(cursor) }) { Text(stringResource(R.string.admin_more)) }
            } }
        }
    }
}
