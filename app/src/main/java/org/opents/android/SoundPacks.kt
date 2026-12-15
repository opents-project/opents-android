package org.opents.android

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.mutableStateMapOf
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject
import uniffi.opents_core.soundPackExport
import uniffi.opents_core.soundPackImport

internal const val RECEIVE_END = "intercom.receiveEnd"

internal data class SoundEvent(
    val key: String,
    @StringRes val label: Int,
    val room: RoomCue? = null,
    val transmission: IntercomCue? = null,
    val inherit: RoomCue? = null,
) {
    val preference = room?.let { it.preferenceKey ?: it.name } ?: key
    val defaultClip = room?.clip ?: transmission?.clip
    val mergeBursts = key == "room.joined" || key == "room.left" ||
        key.startsWith("message.") || key == "permission.denied"

    fun initialValue(get: (String, Boolean) -> Boolean): Boolean {
        val fallback = when {
            room != null -> true
            inherit != null -> get(inherit.preferenceKey ?: inherit.name, true)
            transmission != null || key == RECEIVE_END -> get("intercom", true)
            else -> false
        }
        return get(preference, fallback)
    }
}

internal data class SoundSection(val preference: String, @StringRes val title: Int)

internal val soundSections = linkedMapOf(
    SoundSection("section.connections", R.string.sounds_connections) to listOf(
        SoundEvent("server.connected", R.string.cue_connected, RoomCue.CONNECTED),
        SoundEvent("server.disconnected", R.string.cue_disconnected, RoomCue.DISCONNECTED),
        SoundEvent("server.lost", R.string.sound_lost, inherit = RoomCue.DISCONNECTED),
        SoundEvent("server.reconnected", R.string.sound_reconnected, inherit = RoomCue.CONNECTED),
        SoundEvent("room.changed", R.string.cue_room_changed, RoomCue.ROOM_CHANGED),
        SoundEvent("room.joined", R.string.cue_member_joined, RoomCue.MEMBER_JOINED),
        SoundEvent("room.left", R.string.cue_member_left, RoomCue.MEMBER_LEFT),
    ),
    SoundSection("section.voice", R.string.sounds_voice) to listOf(
        SoundEvent("mic.muted", R.string.sound_mic_muted),
        SoundEvent("mic.unmuted", R.string.sound_mic_unmuted),
        SoundEvent("speaker.muted", R.string.sound_speaker_muted),
        SoundEvent("speaker.unmuted", R.string.sound_speaker_unmuted),
    ),
    SoundSection("section.messages", R.string.sounds_messages) to listOf(
        SoundEvent("message.private", R.string.sound_private),
        SoundEvent("message.room", R.string.sound_room_message),
        SoundEvent("message.server", R.string.sound_server_message),
        SoundEvent("poke", R.string.poke_notifications, RoomCue.POKE),
    ),
    SoundSection("section.intercom", R.string.sounds_intercom) to listOf(
        SoundEvent("intercom.start", R.string.sound_start, transmission = IntercomCue.START),
        SoundEvent("intercom.end", R.string.sound_end, transmission = IntercomCue.END),
        SoundEvent(RECEIVE_END, R.string.sound_receive_end),
        SoundEvent("intercom.failed", R.string.sound_failed),
    ),
    SoundSection("section.other", R.string.sounds_other) to listOf(
        SoundEvent("self.moved", R.string.sound_moved, inherit = RoomCue.ROOM_CHANGED),
        SoundEvent("self.kicked", R.string.sound_kicked, inherit = RoomCue.DISCONNECTED),
        SoundEvent("permission.denied", R.string.sound_denied),
    ),
)
internal val soundEvents = soundSections.values.flatten().associateBy { it.key }

private val sectionByEvent = buildMap {
    soundSections.forEach { (section, events) -> events.forEach { put(it.key, section) } }
}

// Section switches gate playback without rewriting the user's individual choices.
internal class SoundSwitches(
    read: (String, Boolean) -> Boolean,
    private val write: (String, Boolean) -> Unit,
) {
    private val flags = mutableStateMapOf<String, Boolean>()

    init {
        for (section in soundSections.keys) flags[section.preference] = read(section.preference, true)
        for (event in soundEvents.values) flags[event.key] = event.initialValue(read)
    }

    fun selected(key: String) = flags[key] == true
    fun enabled(section: SoundSection) = selected(section.preference)
    fun groupEnabled(key: String) = sectionByEvent[key]?.let(::enabled) == true
    fun enabled(key: String) = selected(key) && groupEnabled(key)

    fun set(section: SoundSection, value: Boolean) {
        flags[section.preference] = value
        write(section.preference, value)
    }

    fun set(event: SoundEvent, value: Boolean) {
        if (!groupEnabled(event.key)) return
        flags[event.key] = value
        write(event.preference, value)
    }
}

internal data class SoundPack(
    val id: String,
    @StringRes val label: Int = 0,
    val name: String = "",
    val directory: File? = null,
    val keys: Set<String> = emptySet(),
) {
    // The codec normalizes every imported filename. Never use the original manifest path.
    fun source(event: SoundEvent): SoundClip {
        if (directory != null && event.key in keys) return SoundClip.Disk(File(directory, "${event.key}.wav"))
        val factory = if (directory == null) id else "default"
        if (factory == "default" && event.defaultClip != null) return SoundClip.Raw(event.defaultClip)
        val folder = if (factory == "default") "minimal" else factory
        return SoundClip.Asset("soundpacks/$folder/${event.key}.wav")
    }

    companion object {
        val builtIns = listOf(
            SoundPack("default", R.string.sound_pack_default),
            SoundPack("classic", R.string.sound_pack_classic),
            SoundPack("radio", R.string.sound_pack_radio),
            SoundPack("minimal", R.string.sound_pack_minimal),
            SoundPack("zh", R.string.sound_pack_zh),
        )
    }
}

internal sealed interface SoundClip {
    class Raw(val resource: Int) : SoundClip
    class Asset(val path: String) : SoundClip
    class Disk(val file: File) : SoundClip

    fun open(app: Context): InputStream = when (this) {
        is Raw -> app.resources.openRawResource(resource)
        is Asset -> app.assets.open(path)
        is Disk -> file.inputStream()
    }
}

internal fun InputStream.copySoundArchive(output: OutputStream, limit: Int = 32 * 1024 * 1024) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var remaining = limit
    while (true) {
        val count = read(buffer)
        if (count == -1) break
        require(count in 1..remaining)
        output.write(buffer, 0, count)
        remaining -= count
    }
}

internal fun readInstalledPack(folder: File): SoundPack {
    val manifest = JSONObject(File(folder, "manifest.json").readText())
    require(manifest.getInt("formatVersion") == 1 && manifest.getString("name").isNotBlank())
    val files = manifest.getJSONObject("sounds")
    val keys = soundEvents.keys.filterTo(mutableSetOf()) { key ->
        files.optString(key) == "$key.wav" && File(folder, "$key.wav").isFile
    }
    require(keys.isNotEmpty())
    return SoundPack(folder.name, name = manifest.getString("name"), directory = folder, keys = keys)
}

// Called on Dispatchers.IO. Keep partial imports out of the inventory, including after process death.
internal class SoundPackStore(private val app: Context) {
    private val root get() = File(app.filesDir, "soundpacks")

    fun installed(): List<SoundPack> = root.listFiles().orEmpty()
        .filter { it.isDirectory && !it.isHidden }
        .sortedBy { it.lastModified() }
        .mapNotNull { runCatching { readInstalledPack(it) }.getOrNull() }

    fun install(uri: Uri): SoundPack {
        require(uri.scheme == "content")
        val id = UUID.randomUUID().toString()
        val archive = File(app.cacheDir, "$id.zip")
        val staging = File(root, ".$id")
        try {
            requireNotNull(app.contentResolver.openInputStream(uri)).use { input ->
                archive.outputStream().use { input.copySoundArchive(it) }
            }
            check(root.isDirectory || root.mkdirs())
            val result = JSONObject(soundPackImport(archive.path, staging.path))
            require(!result.has("error"))
            val pack = readInstalledPack(staging)
            val destination = File(root, id)
            check(staging.renameTo(destination))
            return pack.copy(id = id, directory = destination)
        } finally {
            archive.delete()
            staging.deleteRecursively()
        }
    }

    fun export(pack: SoundPack, uri: Uri) {
        require(uri.scheme == "content")
        val temp = File(app.cacheDir, UUID.randomUUID().toString())
        check(temp.mkdir())
        try {
            val source = pack.directory ?: File(temp, "factory").also { folder ->
                check(folder.mkdir())
                val sounds = JSONObject()
                for (event in soundEvents.values) {
                    val filename = "${event.key}.wav"
                    pack.source(event).open(app).use { input ->
                        File(folder, filename).outputStream().use { input.copyTo(it) }
                    }
                    sounds.put(event.key, filename)
                }
                val manifest = JSONObject().put("formatVersion", 1)
                    .put("name", app.getString(pack.label)).put("sounds", sounds)
                File(folder, "manifest.json").writeText(manifest.toString())
            }
            val archive = File(temp, "sound.otspack")
            check(soundPackExport(source.path, archive.path).isEmpty())
            requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { output ->
                archive.inputStream().use { it.copyTo(output) }
            }
        } finally {
            temp.deleteRecursively()
        }
    }
}

// Original room cues use 48 kHz, imported sounds and generated packs use 24 kHz.
private fun pcmRange(wav: ByteArray, receive: Boolean): IntRange {
    val buffer = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    require(buffer.getInt(0) == 0x46464952 && buffer.getInt(8) == 0x45564157)
    var pcm = false
    var start = 12
    while (start + 8 <= wav.size) {
        val chunk = buffer.getInt(start)
        val size = buffer.getInt(start + 4)
        start += 8
        require(size in 0..wav.size - start)
        when (chunk) {
            0x20746d66 -> pcm = size >= 16 && buffer.getShort(start).toInt() == 1 &&
                buffer.getShort(start + 2).toInt() == 1 &&
                (buffer.getInt(start + 4) == 24_000 || (!receive && buffer.getInt(start + 4) == 48_000)) &&
                buffer.getShort(start + 14).toInt() == 16
            0x61746164 -> {
                require(pcm && size % 2 == 0 && size in 2..480_000)
                return start until start + size
            }
        }
        start += size + size % 2
    }
    error("Missing PCM samples")
}

internal fun readReceiveTone(wav: ByteArray) = wav.sliceArray(pcmRange(wav, receive = true))

internal const val MAX_SOUND_VOLUME = 2f
internal fun soundVolume(value: Float) =
    if (value.isFinite()) value.coerceIn(0f, MAX_SOUND_VOLUME) else 1f

// SoundPool and the native receive player both cap their own gain at unity.
// Prepare one boosted copy with a constant gain per clip. A lower requested
// level is obtained by attenuation, without changing dynamics or clipping.
internal fun playbackLevel(volume: Float, appliedGain: Float) =
    (volume / appliedGain).coerceIn(0f, 1f)

internal fun boostSound(wav: ByteArray): Float {
    val range = pcmRange(wav, receive = false)
    val pcm = java.nio.ByteBuffer.wrap(wav, range.first, range.last - range.first + 1)
        .order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    var peak = 0
    for (index in 0 until pcm.limit()) peak = maxOf(peak, abs(pcm[index].toInt()))
    if (peak == 0 || peak >= Short.MAX_VALUE) return 1f
    val gain = minOf(MAX_SOUND_VOLUME, Short.MAX_VALUE.toFloat() / peak)
    for (index in 0 until pcm.limit()) pcm.put(index, (pcm[index] * gain).roundToInt().toShort())
    return gain
}
