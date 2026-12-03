package org.opents.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TalkSenderFilter(
    senders: List<Pair<String, String?>>,
    excluded: Set<String>,
    showOwn: Boolean,
    close: () -> Unit,
    toggleSender: (String) -> Unit,
    toggleOwn: () -> Unit,
    clear: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val unknown = stringResource(R.string.talk_unknown_sender)
    val choices = senders.map { (uid, name) -> uid to (name ?: unknown) }
        .filter { (_, name) -> name.contains(query.trim(), ignoreCase = true) }
        .sortedBy { (_, name) -> name.lowercase() }
    Dialog(onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                    TopAppBar(
                        title = {},
                        navigationIcon = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
                        actions = {
                            TextButton(onClick = clear, enabled = excluded.isNotEmpty() || !showOwn) {
                                Text(stringResource(R.string.talk_clear_sender_filter))
                            }
                        },
                        windowInsets = WindowInsets(0, 0, 0, 0),
                    )
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.talk_filter), style = MaterialTheme.typography.headlineSmall)
                        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.talk_search_senders)) }, singleLine = true)
                        TalkSenderRow(stringResource(R.string.talk_self), showOwn, toggleOwn)
                        HorizontalDivider()
                    }
                    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                        if (choices.isEmpty()) item {
                            Text(stringResource(if (senders.isEmpty()) R.string.talk_no_senders else R.string.talk_no_matching_senders))
                        }
                        items(choices, key = { it.first }) { (uid, name) ->
                            TalkSenderRow(name, uid !in excluded) { toggleSender(uid) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TalkSenderRow(label: String, checked: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(checked, role = Role.Checkbox) { toggle() }.padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null)
        Text(label)
    }
}
