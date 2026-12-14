package org.opents.android

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal enum class RoomCue(val clip: Int, val label: Int, val preferenceKey: String? = null) {
    CONNECTED(R.raw.cue_connected, R.string.cue_connected),
    DISCONNECTED(R.raw.cue_disconnected, R.string.cue_disconnected),
    ROOM_CHANGED(R.raw.cue_room_changed, R.string.cue_room_changed, "CHANNEL_CHANGED"),
    MEMBER_JOINED(R.raw.cue_member_joined, R.string.cue_member_joined),
    MEMBER_LEFT(R.raw.cue_member_left, R.string.cue_member_left),
    POKE(R.raw.cue_poke, R.string.poke_notifications),
}

internal enum class IntercomCue(val clip: Int) {
    START(R.raw.intercom_start),
    END(R.raw.intercom_end),
}

internal data class RoomPresence(val room: ULong, val peers: Set<UShort>)

internal class RoomCueTracker {
    private var previous: RoomPresence? = null
    private var nextPokeAt = 0L

    fun allowPoke(nowMillis: Long): Boolean {
        if (nowMillis < nextPokeAt) return false
        nextPokeAt = nowMillis + 2_000
        return true
    }

    fun update(current: RoomPresence?): List<RoomCue> {
        val before = previous
        previous = current
        return when {
            before == null && current != null -> listOf(RoomCue.CONNECTED)
            before != null && current == null -> listOf(RoomCue.DISCONNECTED)
            before == null || current == null -> emptyList()
            before.room != current.room -> listOf(RoomCue.ROOM_CHANGED)
            else -> buildList {
                if ((before.peers - current.peers).isNotEmpty()) add(RoomCue.MEMBER_LEFT)
                if ((current.peers - before.peers).isNotEmpty()) add(RoomCue.MEMBER_JOINED)
            }
        }
    }
}

internal class RoomSounds(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("channelSounds", Context.MODE_PRIVATE)
    private val loaded = mutableSetOf<Int>()
    private val recentStreams = ArrayDeque<Int>()
    private val pending = mutableMapOf<Int, () -> Boolean>()
    private val pool = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
    ).build()
    private val ids: Map<RoomCue, Int>
    private val intercomIds: Map<IntercomCue, Int>

    init {
        pool.setOnLoadCompleteListener { _, sample, status ->
            val request = pending.remove(sample)
            if (status == 0) {
                loaded.add(sample)
                if (request?.invoke() == true) playSample(sample)
            }
        }
        ids = RoomCue.entries.associateWith { pool.load(app, it.clip, 1) }
        intercomIds = IntercomCue.entries.associateWith { pool.load(app, it.clip, 1) }
    }

    fun enabled(cue: RoomCue) = preferences.getBoolean(cue.preferenceKey ?: cue.name, true)

    fun setEnabled(cue: RoomCue, enabled: Boolean) {
        preferences.edit().putBoolean(cue.preferenceKey ?: cue.name, enabled).apply()
        if (!enabled) pending.remove(ids.getValue(cue))
    }

    fun play(cue: RoomCue, allowed: () -> Boolean) {
        if (!enabled(cue) || !allowed()) return
        val id = ids.getValue(cue)
        if (id in loaded) playSample(id) else if (id != 0) pending[id] = allowed
    }

    var intercomSoundsEnabled by mutableStateOf(preferences.getBoolean("intercom", true))
        private set
    private val intercomListeners = mutableSetOf<(Boolean) -> Unit>()

    fun addIntercomListener(listener: (Boolean) -> Unit) {
        intercomListeners += listener
        listener(intercomSoundsEnabled)
    }

    fun removeIntercomListener(listener: (Boolean) -> Unit) {
        intercomListeners -= listener
    }

    fun setIntercomEnabled(enabled: Boolean) {
        if (intercomSoundsEnabled == enabled) return
        intercomSoundsEnabled = enabled
        preferences.edit().putBoolean("intercom", enabled).apply()
        intercomListeners.forEach { it(enabled) }
    }

    fun playIntercom(cue: IntercomCue) {
        if (!intercomSoundsEnabled) return
        // An unloaded clip would no longer match the live transition when it becomes ready.
        val id = intercomIds.getValue(cue)
        if (id in loaded) playSample(id)
    }

    fun stopAll() {
        pending.clear()
        recentStreams.forEach(pool::stop)
        recentStreams.clear()
    }

    private fun playSample(id: Int) {
        val stream = pool.play(id, 1f, 1f, 1, 0, 1f)
        if (stream != 0) {
            if (recentStreams.size == 3) recentStreams.removeFirst()
            recentStreams.addLast(stream)
        }
        if (BuildConfig.DEBUG) {
            val cue = ids.entries.firstOrNull { it.value == id }?.key?.name
                ?: intercomIds.entries.firstOrNull { it.value == id }?.key?.let { "INTERCOM_${it.name}" }
            android.util.Log.d("OpenTSRoomSound", "$cue SoundPool stream=$stream")
        }
    }

    companion object {
        private var shared: RoomSounds? = null
        fun get(context: Context): RoomSounds = shared ?: RoomSounds(context).also { shared = it }
    }
}

@Composable
internal fun RoomSoundSettings() {
    val sounds = RoomSounds.get(LocalContext.current)
    val enabled = remember {
        mutableStateMapOf(*RoomCue.entries.map { it to sounds.enabled(it) }.toTypedArray())
    }
    RoomCue.entries.forEach { cue ->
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
