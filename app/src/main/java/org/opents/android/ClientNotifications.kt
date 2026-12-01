package org.opents.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat

enum class NotificationKind(val channel: String, val title: Int) {
    CHAT("messages", R.string.chat_notifications),
    POKE("pokes", R.string.poke_notifications),
    WHISPER("whispers", R.string.whisper_notifications),
}

class ClientNotifications(private val app: Context) {
    private val preferences = app.getSharedPreferences("notifications", Context.MODE_PRIVATE)
    private val manager = app.getSystemService(NotificationManager::class.java)

    var enabled: Boolean
        get() = preferences.getBoolean("enabled", false)
        set(value) { preferences.edit().putBoolean("enabled", value).apply() }

    fun enabled(kind: NotificationKind) = preferences.getBoolean(kind.channel, true)

    fun setEnabled(kind: NotificationKind, enabled: Boolean) {
        preferences.edit().putBoolean(kind.channel, enabled).apply()
    }

    fun post(kind: NotificationKind, server: String, message: String) {
        if (!enabled || !enabled(kind) || !manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        manager.createNotificationChannel(
            NotificationChannel(kind.channel, app.getString(kind.title), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val launch = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val target = PendingIntent.getActivity(app, 0, launch, PendingIntent.FLAG_IMMUTABLE)
        val item = NotificationCompat.Builder(app, kind.channel)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(server.ifBlank { "OpenTS" })
            .setContentText(message)
            .setContentIntent(target)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
        manager.notify(kind.ordinal, item)
    }
}

@Composable
fun NotificationSettings(close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val notifications = remember(app) { ClientNotifications(app) }
    var allowed by remember { mutableStateOf(notifications.enabled) }
    val kinds = remember {
        mutableStateMapOf(*NotificationKind.entries.map { it to notifications.enabled(it) }.toTypedArray())
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifications.enabled = it
        allowed = it
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.notifications)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = allowed, onCheckedChange = { enable ->
                        if (enable && Build.VERSION.SDK_INT >= 33 &&
                            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            notifications.enabled = enable
                            allowed = enable
                        }
                    })
                    Text(stringResource(R.string.background_notifications), Modifier.padding(start = 12.dp))
                }
                NotificationKind.entries.forEach { kind ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = kinds[kind] == true, enabled = allowed, onCheckedChange = {
                            kinds[kind] = it
                            notifications.setEnabled(kind, it)
                        })
                        Text(stringResource(kind.title), Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.close)) }
        },
    )
}
