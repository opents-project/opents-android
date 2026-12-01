package org.opents.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.roundToInt

internal const val DEFAULT_THRESHOLD = -40f
internal const val MIN_THRESHOLD = -70f
internal const val MAX_THRESHOLD = -10f

internal data class CaptureProfile(val name: String, val mode: TransmissionMode, val threshold: Float)

internal fun calibratedThreshold(samples: List<Float>): Float? {
    if (samples.size < 50 || samples.any { !it.isFinite() }) return null
    val noise = samples.sorted()[(samples.size - 1) * 9 / 10]
    if (noise >= -22f) return null
    return ceil(noise + 12).coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)
}

internal fun levelDbfs(amplitude: Float): Float = 20 * log10(amplitude.coerceIn(0.00003162278f, 1f))

internal class CapturePreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("capture", Context.MODE_PRIVATE)

    fun mode(server: String): TransmissionMode = decodeMode(preferences.getString("mode:$server", null))
    fun mode(server: String, mode: TransmissionMode) {
        preferences.edit().putString("mode:$server", mode.name).apply()
    }

    var threshold: Float
        get() = preferences.getFloat("threshold", DEFAULT_THRESHOLD).validThreshold()
        set(value) { preferences.edit().putFloat("threshold", value.validThreshold()).apply() }

    fun profiles(): List<CaptureProfile> {
        val entries = runCatching { JSONArray(preferences.getString("profiles", "[]")) }.getOrElse { JSONArray() }
        return (0 until entries.length()).mapNotNull { index ->
            val entry = entries.optJSONObject(index) ?: return@mapNotNull null
            val name = entry.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            CaptureProfile(name, decodeMode(entry.optString("mode")),
                entry.optDouble("threshold", DEFAULT_THRESHOLD.toDouble()).toFloat().validThreshold())
        }
    }

    fun save(profile: CaptureProfile): List<CaptureProfile> = write(updateProfile(profiles(), profile))

    fun delete(name: String): List<CaptureProfile> = write(profiles().filterNot { it.name == name })

    private fun write(profiles: List<CaptureProfile>): List<CaptureProfile> {
        val entries = JSONArray()
        profiles.forEach {
            entries.put(JSONObject().put("name", it.name).put("mode", it.mode.name).put("threshold", it.threshold.toDouble()))
        }
        preferences.edit().putString("profiles", entries.toString()).apply()
        return profiles
    }
}

internal fun updateProfile(profiles: List<CaptureProfile>, profile: CaptureProfile): List<CaptureProfile> {
    val name = profile.name.trim()
    if (name.isEmpty()) return profiles
    val value = profile.copy(name = name, threshold = profile.threshold.validThreshold())
    val index = profiles.indexOfFirst { it.name == name }
    return if (index < 0) profiles + value else profiles.toMutableList().apply { this[index] = value }
}

internal fun Float.validThreshold() = if (isFinite()) coerceIn(MIN_THRESHOLD, MAX_THRESHOLD) else DEFAULT_THRESHOLD

private fun decodeMode(value: String?) =
    TransmissionMode.entries.firstOrNull { it.name == value } ?: TransmissionMode.PUSH_TO_TALK

@Composable
internal fun CaptureSettings(model: ConnectionModel, close: () -> Unit) {
    val context = LocalContext.current
    var profiles by remember { mutableStateOf(model.captureProfiles()) }
    var name by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) model.startCalibration()
    }
    DisposableEffect(model) { onDispose { model.cancelCalibration() } }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.capture_settings)) },
        text = {
            Column(Modifier.heightIn(max = 450.dp).verticalScroll(rememberScrollState())) {
                TransmissionMode.entries.forEach { mode ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                        selected = model.transmissionMode == mode, enabled = !model.calibrating, role = Role.RadioButton,
                        onClick = { model.changeTransmissionMode(mode) },
                    ), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = model.transmissionMode == mode, enabled = !model.calibrating, onClick = null)
                        Text(stringResource(mode.label), Modifier.padding(start = 12.dp))
                    }
                }
                if (model.transmissionMode == TransmissionMode.VOICE_ACTIVATION) {
                    Text(stringResource(R.string.activation_threshold, model.voiceThreshold.roundToInt()))
                    Slider(value = model.voiceThreshold, onValueChange = { model.changeVoiceThreshold(it.roundToInt().toFloat()) },
                        enabled = !model.calibrating, valueRange = MIN_THRESHOLD..MAX_THRESHOLD, steps = 59)
                    LinearProgressIndicator(progress = {
                        ((model.captureLevel - MIN_THRESHOLD) / -MIN_THRESHOLD).coerceIn(0f, 1f)
                    })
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
                HorizontalDivider()
                Text(stringResource(R.string.capture_profiles))
                if (profiles.isEmpty()) Text(stringResource(R.string.no_capture_profiles))
                profiles.forEach { profile ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = !model.calibrating, modifier = Modifier.weight(1f),
                            onClick = { model.applyCaptureProfile(profile) }) { Text(profile.name) }
                        TextButton(enabled = !model.calibrating, onClick = { removing = profile.name }) {
                            Text(stringResource(R.string.delete))
                        }
                    }
                }
                Field(stringResource(R.string.profile_name), name) { name = it }
                TextButton(enabled = name.isNotBlank() && !model.calibrating, onClick = {
                    profiles = model.saveCaptureProfile(name)
                    name = ""
                }) { Text(stringResource(R.string.save_capture_profile)) }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
    )
    removing?.let { profile ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.delete_capture_profile, profile)) },
            confirmButton = {
                TextButton(onClick = { profiles = model.deleteCaptureProfile(profile); removing = null }) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
