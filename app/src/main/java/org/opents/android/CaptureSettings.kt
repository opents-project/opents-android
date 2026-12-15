package org.opents.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.roundToInt

internal const val DEFAULT_THRESHOLD = -40f
internal const val MIN_THRESHOLD = -70f
internal const val MAX_THRESHOLD = -10f

internal fun calibratedThreshold(samples: List<Float>): Float? {
    if (samples.size < 50 || samples.any { !it.isFinite() }) return null
    val noise = samples.sorted()[(samples.size - 1) * 9 / 10]
    if (noise >= -22f) return null
    return ceil(noise + 12).coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)
}

internal fun levelDbfs(amplitude: Float): Float = 20 * log10(amplitude.coerceIn(0.00003162278f, 1f))

internal class CapturePreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("capture", Context.MODE_PRIVATE)

    init {
        if (preferences.contains("threshold") || preferences.contains("profiles")) {
            val edit = preferences.edit()
            migrateCaptureThresholds(preferences.all).forEach { (key, value) -> edit.putFloat(key, value) }
            edit.remove("threshold").remove("profiles").apply()
        }
    }

    fun mode(server: String): TransmissionMode = decodeMode(preferences.getString("mode:$server", null))
    fun mode(server: String, mode: TransmissionMode) {
        preferences.edit().putString("mode:$server", mode.name).apply()
    }

    fun threshold(server: String): Float =
        preferences.getFloat("threshold:$server", DEFAULT_THRESHOLD).validThreshold()

    fun threshold(server: String, value: Float) {
        preferences.edit().putFloat("threshold:$server", value.validThreshold()).apply()
    }
}

// Only servers configured before the upgrade inherit the former global threshold.
internal fun migrateCaptureThresholds(stored: Map<String, *>): Map<String, Float> {
    val legacy = (stored["threshold"] as? Float)?.validThreshold() ?: return emptyMap()
    return stored.keys.filter { it.startsWith("mode:") }
        .map { "threshold:" + it.removePrefix("mode:") }
        .filterNot(stored::containsKey)
        .associateWith { legacy }
}

internal fun Float.validThreshold() = if (isFinite()) coerceIn(MIN_THRESHOLD, MAX_THRESHOLD) else DEFAULT_THRESHOLD

private fun decodeMode(value: String?) =
    TransmissionMode.entries.firstOrNull { it.name == value } ?: TransmissionMode.PUSH_TO_TALK

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActivationThresholdSheet(model: ConnectionModel, close: () -> Unit) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) model.startCalibration()
    }
    DisposableEffect(model) { onDispose { model.cancelCalibration() } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var level by remember(model) { mutableFloatStateOf(model.captureLevel) }
    LaunchedEffect(model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                level = model.captureLevel
                delay(80)
            }
        }
    }
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.activation_threshold, model.voiceThreshold.roundToInt()),
                style = MaterialTheme.typography.titleLarge)
            Slider(value = model.voiceThreshold, onValueChange = { model.changeVoiceThreshold(it.roundToInt().toFloat()) },
                enabled = !model.calibrating, valueRange = MIN_THRESHOLD..MAX_THRESHOLD, steps = 59)
            Text(stringResource(R.string.current_input_level))
            val marker = MaterialTheme.colorScheme.onSurface
            LinearProgressIndicator(
                progress = { ((level - MIN_THRESHOLD) / -MIN_THRESHOLD).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().drawWithContent {
                    drawContent()
                    val fraction = (model.voiceThreshold - MIN_THRESHOLD) / -MIN_THRESHOLD
                    val x = size.width * if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) 1f - fraction else fraction
                    drawLine(marker, Offset(x, -2.dp.toPx()), Offset(x, size.height + 2.dp.toPx()), 2.dp.toPx())
                },
            )
            TextButton(enabled = model.canCalibrate, onClick = {
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    model.startCalibration()
                } else permission.launch(Manifest.permission.RECORD_AUDIO)
            }) { Text(stringResource(R.string.calibrate_capture)) }
            if (model.calibrating) {
                Text(stringResource(R.string.calibration_running))
                TextButton(onClick = model::cancelCalibration) { Text(stringResource(R.string.cancel)) }
            } else if (model.calibrationFailed) Text(stringResource(R.string.calibration_failed))
        }
    }
}
