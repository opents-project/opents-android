package org.opents.android

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

internal data class TalkClip(
    val id: String, val time: Long, val name: String, val detail: List<String>,
    val outgoing: Boolean = false, val senderUid: String? = null, val notPlayed: Boolean = false,
    val waveform: List<Int> = emptyList(),
    val durationMillis: Long = 0,
    val targetNames: List<String> = emptyList(),
    val serverKeys: List<String> = emptyList(),
) {
    val targetSummary: List<String>
        get() = targetNames.ifEmpty {
            detail.map { label ->
                val old = label.split(" · ", limit = 3)
                if (old.size == 3 && old[1].length == 8 &&
                    old[1].all { it.isLetterOrDigit() || it in "+/=" }) old[2] else label
            }
        }.distinct()
}

internal fun singleConnectedTalkServer(servers: List<Pair<String, String>>): Pair<String, String>? =
    servers.distinctBy { it.first }.singleOrNull()

internal fun TalkClip.visibleSource(soleServer: Pair<String, String>?): String? {
    val source = detail.filter(String::isNotBlank).joinToString()
    if (source.isEmpty()) return null
    if (soleServer != null) {
        val known = serverKeys.singleOrNull()
        if (known == soleServer.first || known == null && source == soleServer.second) return null
    }
    return source
}

internal fun TalkClip.displayedTargets(soleServer: Pair<String, String>?): List<String> {
    if (soleServer == null || soleServer.second.isBlank() || targetNames.isNotEmpty()) return targetSummary
    if (serverKeys.isNotEmpty() && serverKeys.any { it != soleServer.first }) return targetSummary
    return targetSummary.map { it.removePrefix("${soleServer.second} · ") }.distinct()
}

internal fun TalkClip.additionalTargets(soleServer: Pair<String, String>?): List<String> {
    val summary = displayedTargets(soleServer).joinToString()
    val lines = detail.filter(String::isNotBlank)
    if (lines.isEmpty() || lines == listOf(summary)) return emptyList()
    val only = lines.singleOrNull() ?: return lines
    val sole = soleServer ?: return lines
    val recordedKey = serverKeys.singleOrNull()
    val hasCurrentPrefix = sole.second.isNotBlank() && only.startsWith("${sole.second} · ")
    if (recordedKey == sole.first && only.endsWith(" · $summary") ||
        recordedKey == null && hasCurrentPrefix && only.endsWith(" · $summary")) {
        return emptyList()
    }
    return lines
}

internal fun TalkClip.matchesSenderFilter(excluded: Set<String>, showOwn: Boolean): Boolean =
    if (outgoing) showOwn else senderUid !in excluded

internal class TalkGroupHistory(context: Context, private val scope: CoroutineScope) {
    private val folder = File(context.noBackupFilesDir, "talk_group_history")
    private val index = AtomicFile(File(folder, "index.json"))
    private val lock = Mutex()
    private var player: MediaPlayer? = null
    private var records = emptyList<TalkClip>()
    private var initialized = false
    var clips by mutableStateOf(emptyList<TalkClip>())
        private set
    var playing by mutableStateOf<String?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var revision = 0L
        private set

    init { update { it } }

    fun add(clip: TalkClip, samples: ShortArray, expectedRevision: Long = revision) {
        if (expectedRevision != revision || samples.isEmpty()) return
        update { previous ->
            val saved = clip.copy(waveform = amplitudes(samples), durationMillis = samples.size * 1000L / 16_000)
            val path = file(clip.id)
            try {
                writeAtomic(AtomicFile(path), wav(samples))
                (previous + saved).sortedByDescending { it.time }.take(100)
            } catch (failure: Exception) {
                path.delete()
                throw failure
            }
        }
    }

    fun clear() {
        revision++
        stop()
        update { emptyList() }
    }

    private fun update(edit: (List<TalkClip>) -> List<TalkClip>) {
        scope.launch {
            lock.withLock {
                try {
                    clips = withContext(Dispatchers.IO) {
                        folder.mkdirs()
                        if (!initialized) {
                            records = read()
                            initialized = true
                        }
                        val next = edit(records)
                        if (next != records) {
                            writeAtomic(index, encode(next).toByteArray())
                            records = next
                        }
                        val known = records.map { "${it.id}.wav" }.toSet()
                        folder.listFiles()?.filter { it.extension == "wav" && it.name !in known }?.forEach { it.delete() }
                        records
                    }
                    failed = false
                } catch (failure: java.io.IOException) {
                    android.util.Log.w("OpenTS.Audio", "Talk group history write failed", failure)
                    failed = true
                }
            }
        }
    }

    fun play(clip: TalkClip) {
        val wasPlaying = playing == clip.id
        stop()
        if (wasPlaying) return
        runCatching {
            val next = MediaPlayer()
            player = next
            next.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            file(clip.id).inputStream().use { next.setDataSource(it.fd) }
            next.setOnCompletionListener { if (player === it) stop() }
            next.setOnErrorListener { failedPlayer, _, _ ->
                if (player === failedPlayer) {
                    failed = true
                    stop()
                }
                true
            }
            next.setOnPreparedListener { if (player === it) it.start() }
            next.prepareAsync()
            playing = clip.id
            failed = false
        }.onFailure {
            failed = true
            stop()
        }
    }

    fun stop() {
        val current = player
        player = null
        current?.release()
        playing = null
    }

    private fun file(id: String) = File(folder, "$id.wav")

    private fun read(): List<TalkClip> = runCatching {
        val entries = JSONArray(index.readFully().toString(Charsets.UTF_8))
        (0 until entries.length()).mapNotNull {
            val item = entries.getJSONObject(it)
            val id = java.util.UUID.fromString(item.getString("id")).toString()
            if (!file(id).isFile) return@mapNotNull null
            val detail = item.getJSONArray("detail")
            val wave = item.getJSONArray("wave")
            TalkClip(id, item.getLong("time"), item.getString("name"),
                (0 until detail.length()).map(detail::getString),
                item.getBoolean("outgoing"), item.optString("sender").takeIf(String::isNotBlank),
                item.getBoolean("notPlayed"), (0 until wave.length()).map(wave::getInt),
                item.optLong("durationMillis", (file(id).length() - 44).coerceAtLeast(0) * 1000 / 32_000),
                item.optJSONArray("targetNames")?.let { names -> List(names.length(), names::getString) }.orEmpty(),
                item.optJSONArray("servers")?.let { keys -> List(keys.length(), keys::getString) }.orEmpty())
        }
    }.getOrDefault(emptyList())

    private fun encode(values: List<TalkClip>) = JSONArray(values.map {
        JSONObject().put("id", it.id).put("time", it.time).put("name", it.name)
            .put("detail", JSONArray(it.detail)).put("outgoing", it.outgoing)
            .put("sender", it.senderUid.orEmpty()).put("notPlayed", it.notPlayed)
            .put("wave", JSONArray(it.waveform)).put("durationMillis", it.durationMillis)
            .put("targetNames", JSONArray(it.targetNames)).put("servers", JSONArray(it.serverKeys))
    }).toString()

    private fun writeAtomic(file: AtomicFile, bytes: ByteArray) {
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }

    private fun amplitudes(samples: ShortArray): List<Int> {
        val stride = ((samples.size + 27) / 28).coerceAtLeast(1)
        return samples.indices.step(stride).map { start ->
            var peak = 0
            for (i in start until minOf(start + stride, samples.size)) peak = maxOf(peak, abs(samples[i].toInt()))
            peak
        }
    }

    private fun wav(samples: ShortArray): ByteArray {
        val bytes = samples.size * 2
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(bytes)
            .also { buffer -> samples.forEach { buffer.putShort(it) } }.array()
    }
}
