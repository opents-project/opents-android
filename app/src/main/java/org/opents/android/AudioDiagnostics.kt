package org.opents.android

import android.content.Intent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun AudioDiagnostics(model: ConnectionModel, close: () -> Unit) {
    var diagnostics by remember { mutableStateOf(model.diagnostics()) }
    var routes by remember(model) { mutableStateOf(model.voiceRoutes()) }
    var quality by remember { mutableStateOf(model.connectionQuality()) }
    LaunchedEffect(model) {
        while (true) {
            diagnostics = model.diagnostics()
            quality = model.connectionQuality()
            routes = model.voiceRoutes()
            delay(350)
        }
    }
    val context = LocalContext.current
    val data = diagnostics
    val stats = buildList {
        add(stringResource(R.string.route_input, stringResource(routeLabel(routes.input))))
        add(stringResource(R.string.route_output, stringResource(routeLabel(routes.output))))
        if (data != null) {
            add(stringResource(R.string.audio_received, data.rxPackets.toLong()))
            add(stringResource(R.string.audio_sent, data.txSent.toLong()))
            add(stringResource(R.string.audio_capture_queue, data.txEnqueued.toLong(), data.txFull.toLong()))
            add(stringResource(R.string.audio_concealed, data.rxConcealedFrames.toLong()))
            add(stringResource(R.string.audio_recovered, data.rxRecoveredFrames.toLong()))
        }
        quality?.pingMs?.roundToInt()?.let { add(stringResource(R.string.audio_ping, it)) }
        if (model.echoCancellation != EchoCancellation.IDLE) add(stringResource(model.echoCancellation.label))
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.voice_diagnostics)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                stats.forEach { Text(it) }
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.close)) }
        },
        dismissButton = {
            TextButton(enabled = data != null, onClick = {
                val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(
                    Intent.EXTRA_TEXT, "OpenTS Android ${BuildConfig.VERSION_NAME}\n" + stats.joinToString("\n"),
                )
                context.startActivity(Intent.createChooser(share, null))
            }) { Text(stringResource(R.string.share_diagnostics)) }
        },
    )
}
