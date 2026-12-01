package org.opents.android

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal enum class ChannelCue(val clip: Int, val label: Int) {
    CONNECTED(R.raw.cue_connected, R.string.cue_connected),
    DISCONNECTED(R.raw.cue_disconnected, R.string.cue_disconnected),
    CHANNEL_CHANGED(R.raw.cue_channel_changed, R.string.cue_channel_changed),
    MEMBER_JOINED(R.raw.cue_member_joined, R.string.cue_member_joined),
    MEMBER_LEFT(R.raw.cue_member_left, R.string.cue_member_left),
}

internal data class ChannelPresence(val channel: ULong, val peers: Set<UShort>)

internal class ChannelCueTracker {
    private var previous: ChannelPresence? = null

    fun update(current: ChannelPresence?): List<ChannelCue> {
        val before = previous
        previous = current
        return when {
            before == null && current != null -> listOf(ChannelCue.CONNECTED)
            before != null && current == null -> listOf(ChannelCue.DISCONNECTED)
            before == null || current == null -> emptyList()
            before.channel != current.channel -> listOf(ChannelCue.CHANNEL_CHANGED)
            else -> buildList {
                if ((before.peers - current.peers).isNotEmpty()) add(ChannelCue.MEMBER_LEFT)
                if ((current.peers - before.peers).isNotEmpty()) add(ChannelCue.MEMBER_JOINED)
            }
        }
    }
}

internal class ChannelSounds(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("channelSounds", Context.MODE_PRIVATE)
    private val loaded = mutableSetOf<Int>()
    private val pending = mutableMapOf<Int, () -> Boolean>()
    private val pool = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
    ).build()
    private val ids: Map<ChannelCue, Int>

    init {
        pool.setOnLoadCompleteListener { _, sample, status ->
            val request = pending.remove(sample)
            if (status == 0) {
                loaded.add(sample)
                if (request?.invoke() == true) playSample(sample)
            }
        }
        ids = ChannelCue.entries.associateWith { pool.load(app, it.clip, 1) }
    }

    fun enabled(cue: ChannelCue) = preferences.getBoolean(cue.name, true)

    fun setEnabled(cue: ChannelCue, enabled: Boolean) {
        preferences.edit().putBoolean(cue.name, enabled).apply()
        if (!enabled) pending.remove(ids.getValue(cue))
    }

    fun play(cue: ChannelCue, allowed: () -> Boolean) {
        if (!enabled(cue) || !allowed()) return
        val id = ids.getValue(cue)
        if (id in loaded) playSample(id) else if (id != 0) pending[id] = allowed
    }

    private fun playSample(id: Int) {
        val stream = pool.play(id, 1f, 1f, 1, 0, 1f)
        if (BuildConfig.DEBUG) {
            val cue = ids.entries.firstOrNull { it.value == id }?.key
            android.util.Log.d("OpenTSChannelSound", "${cue?.name} SoundPool stream=$stream")
        }
    }

    companion object {
        private var shared: ChannelSounds? = null
        fun get(context: Context): ChannelSounds = shared ?: ChannelSounds(context).also { shared = it }
    }
}

@Composable
internal fun ChannelSoundSettings(close: () -> Unit) {
    val sounds = ChannelSounds.get(LocalContext.current)
    val enabled = remember {
        mutableStateMapOf(*ChannelCue.entries.map { it to sounds.enabled(it) }.toTypedArray())
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.channel_sounds)) },
        text = {
            Column {
                ChannelCue.entries.forEach { cue ->
                    val checked = enabled[cue] == true
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        value = checked, role = Role.Switch, onValueChange = {
                            sounds.setEnabled(cue, it)
                            enabled[cue] = it
                        },
                    ), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(cue.label), Modifier.weight(1f))
                        Switch(checked = checked, onCheckedChange = null)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
    )
}
