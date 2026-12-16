package org.opents.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import uniffi.opents_core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// A page owns one operation at a time. Its coroutine scope ends when the page closes.
internal class AdminTask(private val target: ServerAdminTarget, private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var issue by mutableStateOf<OperationIssue?>(null)
        private set
    var saved by mutableStateOf(false)

    fun run(block: suspend AdminTask.() -> Unit) {
        if (busy) return
        busy = true
        issue = null
        saved = false
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                issue = OperationIssue(R.string.operation_failed, details = e.localizedMessage)
            } finally {
                busy = false
            }
        }
    }

    suspend fun <T> request(call: suspend Session.(ULong) -> T): T {
        currentCoroutineContext().ensureActive()
        if (!target.isCurrent()) throw CancellationException()
        val result = target.session.call(target.generation)
        currentCoroutineContext().ensureActive()
        if (!target.isCurrent()) throw CancellationException()
        return result
    }

    fun fail(label: Int) { issue = OperationIssue(label) }

    fun failed(error: String?, denied: Boolean = false, permission: UInt? = null): Boolean {
        issue = when {
            denied -> OperationIssue(R.string.operation_permission_denied, permission)
            error != null -> OperationIssue.fromCore(error, R.string.operation_failed)
            else -> null
        }
        return issue != null
    }
}

@Composable
internal fun rememberAdminTask(target: ServerAdminTarget): AdminTask {
    val scope = rememberCoroutineScope()
    return remember(target) { AdminTask(target, scope) }
}

@Composable
internal fun AdminStatus(task: AdminTask, refresh: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).heightIn(max = 100.dp).verticalScroll(rememberScrollState())) {
            task.issue?.let { Text(it.message(), color = MaterialTheme.colorScheme.error) }
                ?: if (task.saved) Text(stringResource(R.string.admin_saved)) else Unit
        }
        TextButton(onClick = refresh, enabled = !task.busy) { Text(stringResource(R.string.refresh)) }
    }
    if (task.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
internal fun AdminField(label: Int, value: String, enabled: Boolean = true,
                        lines: Int = 1, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), enabled = enabled,
        singleLine = lines == 1, minLines = lines, maxLines = maxOf(lines, 6),
        label = { Text(stringResource(label)) })
}

@Composable
internal fun <T> AdminChoice(label: Int, items: List<T>, selected: T?, enabled: Boolean,
                            title: (T) -> String, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, enabled = enabled && items.isNotEmpty()) {
        Text(stringResource(label) + " · " + (selected?.let(title) ?: stringResource(R.string.admin_pick)))
    }
    if (open) {
        var search by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { open = false }, title = { Text(stringResource(label)) },
            text = {
                Column {
                    if (items.size > 8) AdminField(R.string.admin_search, search) { search = it }
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(items.filter { title(it).contains(search.trim(), true) }) { option ->
                            TextButton(onClick = { open = false; choose(option) }, modifier = Modifier.fillMaxWidth()) {
                                Text(title(option), Modifier.weight(1f))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } })
    }
}

@Composable
internal fun AdminConfirm(action: Int, subject: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(action)) },
        text = { Text(subject, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = confirm) { Text(stringResource(action)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } })
}
