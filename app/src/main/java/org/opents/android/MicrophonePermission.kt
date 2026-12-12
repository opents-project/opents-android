package org.opents.android

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource

/** Permission completion must never start a transmission after the original gesture has ended. */
@Composable
internal fun rememberSpeechPermissionRequest(): () -> Unit {
    val activity = LocalActivity.current
    var denied by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        denied = !it
    }
    val request = { launcher.launch(Manifest.permission.RECORD_AUDIO) }
    if (denied) {
        val retry = activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) != false
        AlertDialog(
            onDismissRequest = { denied = false },
            title = { Text(stringResource(R.string.speech_permission_denied)) },
            text = { Text(stringResource(R.string.speech_permission_retry)) },
            confirmButton = {
                TextButton(onClick = {
                    denied = false
                    if (retry) request()
                    else activity?.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", activity.packageName, null)))
                }) {
                    Text(stringResource(if (retry) R.string.voice_allow_microphone else R.string.microphone_test_settings))
                }
            },
            dismissButton = { TextButton(onClick = { denied = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    return request
}
