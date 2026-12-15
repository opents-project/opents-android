package org.opents.android

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

// SoundPool's load callbacks and session/UI callers run on the main thread.
internal class RoomSounds private constructor(context: Context) {
    private val app = context.applicationContext as android.app.Application
    private val preferences = app.getSharedPreferences("channelSounds", Context.MODE_PRIVATE)
    private val storage = SoundPackStore(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val switches = SoundSwitches(preferences::getBoolean) { key, value ->
        preferences.edit { putBoolean(key, value) }
    }
    private val cueEvents = soundEvents.values.filter { it.room != null }.associateBy { it.room }
    private val lastPlayed = mutableMapOf<String, Long>()
    private val intercomListeners = mutableSetOf<(Boolean, ByteArray, Float) -> Unit>()
    private var receiveTone = byteArrayOf()
    private var bank: Samples? = null

    var packs by mutableStateOf(SoundPack.builtIns)
        private set
    var pack by mutableStateOf(SoundPack.builtIns.first())
        private set
    var volume by mutableFloatStateOf(preferences.getFloat("volume", 1f))
        private set
    var busy by mutableStateOf(true)
        private set

    init {
        preferences.edit {
            for (event in soundEvents.values) {
                // Snapshot legacy choices once so the new switches stay independent on later launches.
                if (event.inherit != null && !preferences.contains(event.preference)) {
                    putBoolean(event.preference, switches.selected(event.key))
                }
            }
        }
        val selected = preferences.getString("pack", "default")
        packs.find { it.id == selected }?.let { load(it) }
        scope.launch {
            packs = packs + withContext(Dispatchers.IO) { storage.installed() }
            if (bank == null) load(packs.find { it.id == selected } ?: packs.first())
            busy = false
        }
    }

    fun enabled(cue: RoomCue) = enabled(cueEvents.getValue(cue).key)
    fun enabled(key: String) = switches.enabled(key)
    fun selected(event: SoundEvent) = switches.selected(event.key)
    fun enabled(section: SoundSection) = switches.enabled(section)
    fun groupEnabled(key: String) = switches.groupEnabled(key)

    fun setEnabled(section: SoundSection, enabled: Boolean) {
        switches.set(section, enabled)
        val events = soundSections.getValue(section)
        if (!enabled) for (event in events) {
            bank?.cancel(event.key)
            lastPlayed.remove(event.key)
        }
        if (events.any { it.key == RECEIVE_END }) updateListeners()
    }

    fun setEnabled(cue: RoomCue, enabled: Boolean) = setEnabled(cueEvents.getValue(cue), enabled)

    fun setEnabled(event: SoundEvent, enabled: Boolean) {
        switches.set(event, enabled)
        if (!enabled) bank?.cancel(event.key)
        if (event.key == RECEIVE_END) updateListeners()
    }

    fun changeVolume(value: Float) {
        volume = value.coerceIn(0f, 1f)
        preferences.edit { putFloat("volume", volume) }
        bank?.adjustVolume()
        updateListeners()
    }

    fun addIntercomListener(listener: (Boolean, ByteArray, Float) -> Unit) {
        intercomListeners += listener
        listener(enabled(RECEIVE_END), receiveTone, volume)
    }

    fun removeIntercomListener(listener: (Boolean, ByteArray, Float) -> Unit) {
        intercomListeners -= listener
    }

    private fun updateListeners() {
        intercomListeners.forEach { it(enabled(RECEIVE_END), receiveTone, volume) }
    }

    fun play(cue: RoomCue, allowed: () -> Boolean) = playEvent(cueEvents.getValue(cue).key, allowed)

    fun playEvent(key: String, allowed: () -> Boolean = { true }) {
        if (volume == 0f || !enabled(key) || !allowed()) return
        val event = soundEvents.getValue(key)
        if (event.mergeBursts) {
            val now = SystemClock.elapsedRealtime()
            if (now - (lastPlayed[key] ?: -450L) < 450L) return
            lastPlayed[key] = now
        }
        bank?.play(event, allowed)
    }

    fun playIntercom(cue: IntercomCue) =
        playEvent(if (cue == IntercomCue.START) "intercom.start" else "intercom.end")

    fun preview(event: SoundEvent) {
        if (volume > 0f && groupEnabled(event.key)) bank?.preview(event)
    }
    fun stopPreview() = bank?.stopPreview()
    fun stopAll() = bank?.stopAll()

    private fun load(next: SoundPack) {
        bank?.release()
        pack = next
        val samples = Samples(next)
        bank = samples
        val clip = next.source(soundEvents.getValue(RECEIVE_END))
        scope.launch {
            val pcm = withContext(Dispatchers.IO) {
                runCatching { clip.open(app).use { readReceiveTone(it.readBytes()) } }.getOrDefault(byteArrayOf())
            }
            if (bank === samples) {
                receiveTone = pcm
                updateListeners()
            }
        }
    }

    fun select(next: SoundPack) {
        if (pack == next) return
        load(next)
        preferences.edit { putString("pack", next.id) }
    }

    fun install(uri: Uri) = perform(R.string.sound_import_failed) {
        val added = withContext(Dispatchers.IO) { storage.install(uri) }
        packs = packs + added
        select(added)
    }

    fun export(selected: SoundPack, uri: Uri) = perform(R.string.sound_export_failed) {
        withContext(Dispatchers.IO) { storage.export(selected, uri) }
        Toast.makeText(app, R.string.sound_export_done, Toast.LENGTH_SHORT).show()
    }

    fun remove(selected: SoundPack) = perform(R.string.sound_delete_failed) {
        val folder = requireNotNull(selected.directory)
        if (pack == selected) select(packs.first())
        check(withContext(Dispatchers.IO) { folder.deleteRecursively() })
        packs = packs - selected
    }

    private fun perform(error: Int, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                task()
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                Toast.makeText(app, error, Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }

    // Keep only the active pack in memory. Normalized clips fit SoundPool's per-sample cap.
    private inner class Samples(selected: SoundPack) {
        private val pool = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        ).build()
        private val loaded = mutableSetOf<Int>()
        private val failed = mutableSetOf<Int>()
        // A short sound can end before an older, longer one. Track live streams by sample,
        // not by the last three requests, so changing a section can stop every matching clip.
        private val streams = mutableMapOf<Int, Int>()
        private val pending = mutableMapOf<Int, () -> Boolean>()
        private var previewStream = 0
        private var previewSample = 0
        private var previewPending = 0
        private val ids: Map<String, Int>

        init {
            pool.setOnLoadCompleteListener { _, sample, status ->
                if (bank !== this) return@setOnLoadCompleteListener
                val request = pending.remove(sample)
                if (status != 0) {
                    failed.add(sample)
                    if (previewPending == sample) {
                        previewPending = 0
                        previewFailed()
                    }
                } else {
                    loaded.add(sample)
                    if (previewPending == sample) {
                        previewPending = 0
                        previewLoaded(sample)
                    } else if (request?.invoke() == true) {
                        playLive(sample)
                    }
                }
            }
            ids = soundEvents.mapValues { (_, event) ->
                when (val clip = selected.source(event)) {
                    is SoundClip.Raw -> pool.load(app, clip.resource, 1)
                    is SoundClip.Asset -> app.assets.openFd(clip.path).use { pool.load(it, 1) }
                    is SoundClip.Disk -> pool.load(clip.file.path, 1)
                }
            }
        }

        fun play(event: SoundEvent, allowed: () -> Boolean) {
            val sample = ids.getValue(event.key)
            if (sample in loaded) playLive(sample)
            // A delayed intercom sound would no longer match the live transition.
            else if (sample != 0 && sample !in failed && event.transmission == null) pending[sample] = allowed
        }

        fun cancel(key: String) {
            val sample = ids.getValue(key)
            if (sample == 0) return
            pending.remove(sample)
            streams.remove(sample)?.let(pool::stop)
            if (sample == previewPending || sample == previewSample) stopPreview()
        }

        fun preview(event: SoundEvent) {
            stopPreview()
            val sample = ids.getValue(event.key)
            when {
                sample in loaded -> previewLoaded(sample)
                sample == 0 || sample in failed -> previewFailed()
                else -> previewPending = sample
            }
        }

        private fun previewLoaded(sample: Int) {
            previewSample = sample
            previewStream = playSample(sample)
            if (previewStream == 0) previewFailed()
        }

        private fun previewFailed() {
            Toast.makeText(app, R.string.sound_preview_failed, Toast.LENGTH_SHORT).show()
        }

        fun stopPreview() {
            previewPending = 0
            previewSample = 0
            if (previewStream != 0) pool.stop(previewStream)
            previewStream = 0
        }

        fun adjustVolume() {
            streams.values.forEach { pool.setVolume(it, volume, volume) }
            if (previewStream != 0) pool.setVolume(previewStream, volume, volume)
        }

        fun stopAll() {
            pending.clear()
            stopPreview()
            streams.values.forEach(pool::stop)
            streams.clear()
        }

        fun release() {
            stopAll()
            pool.setOnLoadCompleteListener(null)
            pool.release()
        }

        private fun playLive(sample: Int) {
            streams.remove(sample)?.let(pool::stop)
            val stream = playSample(sample)
            if (stream != 0) streams[sample] = stream
        }

        private fun playSample(id: Int): Int {
            val stream = pool.play(id, volume, volume, 1, 0, 1f)
            if (BuildConfig.DEBUG) {
                val key = ids.entries.firstOrNull { it.value == id }?.key
                android.util.Log.d("OpenTSRoomSound", "$key SoundPool stream=$stream")
            }
            return stream
        }
    }

    companion object {
        private var shared: RoomSounds? = null
        fun get(context: Context): RoomSounds = shared ?: RoomSounds(context).also { shared = it }
    }
}
