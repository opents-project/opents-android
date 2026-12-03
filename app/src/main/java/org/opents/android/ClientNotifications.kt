package org.opents.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import org.json.JSONObject
import java.util.UUID

enum class NotificationKind(val channel: String, val title: Int) {
    CHAT("messages", R.string.chat_notifications),
    POKE("pokes", R.string.poke_notifications),
    TALK_GROUP("whispers", R.string.talk_group_notifications),
}

internal data class NotificationEvent(
    val kind: NotificationKind,
    val connection: String,
    val server: String,
    val heading: String,
    val message: String,
    val chatKey: String? = null,
    val chatMessageId: String? = null,
)

class ClientNotifications(private val app: Context) {
    private val preferences = app.getSharedPreferences("notifications", Context.MODE_PRIVATE)
    private val manager = app.getSystemService(NotificationManager::class.java)

    private val receipts = app.getSharedPreferences("notification_events", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = preferences.getBoolean("enabled", false)
        set(value) { preferences.edit().putBoolean("enabled", value).apply() }

    fun enabled(kind: NotificationKind) = preferences.getBoolean(kind.channel, true)

    fun setEnabled(kind: NotificationKind, enabled: Boolean) {
        preferences.edit().putBoolean(kind.channel, enabled).apply()
    }

    internal var notificationPermissionRequested: Boolean
        get() = preferences.getBoolean("permission_requested", false)
        set(value) { preferences.edit().putBoolean("permission_requested", value).apply() }

    fun systemAllowsNotifications() = manager.areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 ||
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    internal fun post(event: NotificationEvent) {
        val kind = event.kind
        if (!enabled || !enabled(kind) || !systemAllowsNotifications()) return
        manager.createNotificationChannel(
            NotificationChannel(kind.channel, app.getString(kind.title), NotificationManager.IMPORTANCE_DEFAULT),
        )
        if (manager.getNotificationChannel(kind.channel)?.importance == NotificationManager.IMPORTANCE_NONE) return
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val existing = receipts.all.mapNotNull { (key, value) ->
            val timestamp = (value as? String)?.receipt()?.optLong("timestamp") ?: 0
            key to timestamp
        }.sortedByDescending { it.second }
        val removed = existing.filterIndexed { index, entry ->
            index >= MAX_RECEIPTS - 1 || entry.second < now - RECEIPT_LIFETIME
        }
        val edit = receipts.edit()
        removed.forEach { (key, _) ->
            edit.remove(key)
            manager.cancel(key, EVENT_NOTIFICATION_ID)
        }
        val entry = JSONObject()
            .put("timestamp", now).put("kind", kind.name).put("connection", event.connection)
            .put("server", event.server).put("heading", event.heading).put("message", event.message)
            .put("chatKey", event.chatKey).put("chatMessageId", event.chatMessageId)
        edit.putString(id, entry.toString()).apply()
        val launch = Intent(app, MainActivity::class.java)
            .setAction(EVENT_ACTION)
            .setData(Uri.Builder().scheme("opents-notification").authority("event").appendPath(id).build())
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val target = PendingIntent.getActivity(app, 0, launch, PendingIntent.FLAG_IMMUTABLE)
        val item = NotificationCompat.Builder(app, kind.channel)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(event.server.ifBlank { "OpenTS" })
            .setContentText(event.heading)
            .setContentIntent(target)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setTimeoutAfter(RECEIPT_LIFETIME)
            .build()
        try {
            manager.notify(id, EVENT_NOTIFICATION_ID, item)
        } catch (_: SecurityException) {
            // System notification permission may change after the initial check.
            receipts.edit().remove(id).apply()
        }
    }

    internal fun receive(intent: Intent): NotificationEvent? {
        val id = intent.data?.takeIf { it.scheme == "opents-notification" && it.host == "event" }
            ?.pathSegments?.singleOrNull()?.takeIf { it.length == 36 } ?: return null
        val entry = receipts.getString(id, null)?.receipt() ?: return null
        receipts.edit().remove(id).apply()
        if (entry.optLong("timestamp") < System.currentTimeMillis() - RECEIPT_LIFETIME) return null
        return runCatching {
            val kind = entry.getString("kind")
            val notificationKind = if (kind == "WHISPER") NotificationKind.TALK_GROUP else NotificationKind.valueOf(kind)
            NotificationEvent(notificationKind, entry.getString("connection"),
                entry.getString("server"), entry.getString("heading"), entry.getString("message"),
                entry.optString("chatKey").takeIf { !entry.isNull("chatKey") },
                entry.optString("chatMessageId").takeIf { !entry.isNull("chatMessageId") })
        }.getOrNull()
    }

    private fun String.receipt() = runCatching { JSONObject(this) }.getOrNull()

    companion object {
        internal const val EVENT_ACTION = "org.opents.android.OPEN_NOTIFICATION"
        private const val EVENT_NOTIFICATION_ID = 100
        private const val MAX_RECEIPTS = 24
        private const val RECEIPT_LIFETIME = 24 * 60 * 60 * 1000L
    }

}

@Composable
internal fun NotificationSettings() {
    val context = LocalContext.current
    val app = context.applicationContext as OpenTsApplication
    val callChipEnabled by app.showVoiceCallChip.collectAsState()
    val notifications = remember(app) { ClientNotifications(app) }
    var allowed by remember { mutableStateOf(notifications.enabled) }
    val kinds = remember {
        mutableStateMapOf(*NotificationKind.entries.map { it to notifications.enabled(it) }.toTypedArray())
    }
    var systemAllowed by remember { mutableStateOf(notifications.systemAllowsNotifications()) }
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    DisposableEffect(lifecycle, notifications) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) systemAllowed = notifications.systemAllowsNotifications()
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        systemAllowed = notifications.systemAllowsNotifications()
    }
    Text(stringResource(R.string.voice_session_notification_about))
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(callChipEnabled, role = Role.Switch, onValueChange = app::setShowVoiceCallChip),
        verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = callChipEnabled, onCheckedChange = null)
        Text(stringResource(R.string.show_voice_call_chip), Modifier.padding(start = 12.dp))
    }
    if (!systemAllowed) Text(stringResource(R.string.notifications_blocked_by_system))
    TextButton(onClick = {
        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName))
    }) { Text(stringResource(R.string.open_system_notification_settings)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = allowed, onCheckedChange = { enable ->
            notifications.enabled = enable
            allowed = enable
            if (enable && Build.VERSION.SDK_INT >= 33 && !notifications.notificationPermissionRequested &&
                app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifications.notificationPermissionRequested = true
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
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
