package org.opents.android

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClientDiagnosticsScreen(diagnostics: ClientDiagnostics, close: () -> Unit) {
    var confirmingClear by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val entries = diagnostics.entries
    val shareLabel = stringResource(R.string.share_client_diagnostics)
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                topBar = {
                    TopAppBar(
                        title = { Text(stringResource(R.string.client_diagnostics)) },
                        navigationIcon = {
                            IconButton(onClick = close) {
                                Icon(painterResource(R.drawable.ic_mail_back), stringResource(R.string.close))
                            }
                        },
                        actions = {
                            IconButton(enabled = entries.isNotEmpty(), onClick = {
                                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(
                                    Intent.EXTRA_TEXT, diagnostics.report(BuildConfig.VERSION_NAME, Build.VERSION.SDK_INT),
                                )
                                context.startActivity(Intent.createChooser(send, shareLabel))
                            }) {
                                Icon(painterResource(R.drawable.ic_diagnostics_share), shareLabel)
                            }
                            IconButton(enabled = entries.isNotEmpty(), onClick = { confirmingClear = true }) {
                                Icon(painterResource(R.drawable.ic_mail_delete), stringResource(R.string.clear))
                            }
                        },
                    )
                },
            ) { padding ->
                if (entries.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.no_client_diagnostic_events), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                        items(entries.asReversed(), key = ClientDiagnosticEntry::id) { entry ->
                            val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                                .format(Date(entry.timeMillis))
                            ListItem(
                                headlineContent = { Text(stringResource(entry.event.label)) },
                                supportingContent = { Text(time) },
                                leadingContent = { Text("#${entry.connection}") },
                            )
                        }
                    }
                }
            }
        }
    }
    if (confirmingClear) AlertDialog(
        onDismissRequest = { confirmingClear = false },
        title = { Text(stringResource(R.string.confirm_clear_client_diagnostics)) },
        confirmButton = {
            TextButton(onClick = {
                diagnostics.clear()
                confirmingClear = false
            }) { Text(stringResource(R.string.clear), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = {
            TextButton(onClick = { confirmingClear = false }) { Text(stringResource(R.string.cancel)) }
        },
    )
}
