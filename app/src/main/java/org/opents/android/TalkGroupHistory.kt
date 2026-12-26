package org.opents.android

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import kotlin.math.sqrt

internal data class TalkClip(
    val id: String, val time: Long, val name: String, val detail: List<String>,
    val outgoing: Boolean = false, val senderUid: String? = null, val notPlayed: Boolean = false,
    val waveform: List<Int> = emptyList(),
    val durationMillis: Long = 0,
    val targetNames: List<String> = emptyList(),
    val serverKeys: List<String> = emptyList(),
    val hasAudio: Boolean = true,
    val failedTargets: List<TalkFailedTarget> = emptyList(),
    val microphoneFailed: Boolean = false,
    val audioBytes: Long = 0L,
    val storageBytes: Long = 0L,
)

// History is ordered newest first. Keep the newest contiguous portion that fits.
internal fun List<TalkClip>.withinStorageLimit(limit: Long): List<TalkClip> {
    if (limit == TalkGroupHistory.unlimited) return this
    var remaining = limit - 1 // The index adds two brackets and one comma between entries.
    return takeWhile { clip ->
        remaining -= clip.storageBytes + 1
        remaining >= 0
    }
}

internal data class TalkFailedTarget(
    val name: String, val kind: TalkTargetKind, val server: String?, val missingMembers: List<String> = emptyList(),
)

internal class TalkSendHistory(private val group: TalkGroup, private val started: Long = System.currentTimeMillis()) {
    data class Entry(val clip: TalkClip, val samples: ShortArray)

    private val multiServer = group.targets.map { it.server }.distinct().size > 1
    private val unavailable = linkedMapOf<Triple<ChatHistoryAccount, TalkTargetKind, String>, TalkFailedTarget>()
    private var pending: Entry? = null
    var microphoneFailed = false

    private fun failure(target: TalkTarget, missingMembers: List<String> = emptyList()) = TalkFailedTarget(
        target.name, target.kind, target.serverName.ifBlank { target.server }.takeIf { multiServer }, missingMembers,
    )

    fun markUnavailable(targets: List<TalkTarget>) {
        for (target in targets) unavailable[target.key] = failure(target)
    }

    fun segment(
        timestamp: Long,
        destinations: List<TalkTarget>,
        samples: ShortArray,
        reportedMissing: Map<TalkTarget, List<String>> = emptyMap(),
    ): Entry? {
        val previous = pending
        val accounts = destinations.groupBy { it.account }.values
        val qualified = accounts.map { targets ->
            val first = targets.first()
            val label = first.serverName.ifBlank { first.server }
            val routeLabel = if (accounts.count { it.first().server == first.server } > 1) first.routeName else label
            "$routeLabel · ${targets.joinToString { it.name }}"
        }
        val clip = TalkClip(java.util.UUID.randomUUID().toString(), timestamp, group.name, qualified,
            outgoing = true, targetNames = destinations.map { it.name }, serverKeys = accounts.map { it.first().server },
            hasAudio = destinations.isNotEmpty(), failedTargets = group.targets.filter { it !in destinations || it in reportedMissing }
                .map { failure(it, reportedMissing[it].orEmpty()) })
        unavailable.clear()
        pending = Entry(clip, if (clip.hasAudio) samples else ShortArray(0))
        return previous
    }

    fun finish(attempted: Boolean = false): Entry? {
        val last = pending
        pending = null
        val failures = unavailable.values.toList()
        unavailable.clear()
        if (last != null) return last.copy(clip = last.clip.copy(
            failedTargets = (last.clip.failedTargets + failures).distinctBy { Triple(it.name, it.kind, it.server) },
            microphoneFailed = microphoneFailed,
        ))
        if (!attempted && failures.isEmpty() && !microphoneFailed) return null
        val missing = if (attempted) group.targets.map { failure(it) } else failures
        return Entry(TalkClip(java.util.UUID.randomUUID().toString(), started, group.name, emptyList(),
            outgoing = true, hasAudio = false, failedTargets = missing, microphoneFailed = microphoneFailed), ShortArray(0))
    }
}

internal fun singleConnectedTalkServer(servers: List<Pair<String, String>>): Pair<String, String>? =
    servers.distinctBy { it.first }.singleOrNull()

internal fun TalkClip.visibleSource(soleServer: Pair<String, String>?): String? {
    if (outgoing) return null
    val source = detail.filter(String::isNotBlank).joinToString()
    if (source.isEmpty()) return null
    if (soleServer != null) {
        val known = serverKeys.singleOrNull()
        if (known == soleServer.first || known == null && source == soleServer.second) return null
    }
    return source
}

internal fun TalkClip.matchesSenderFilter(excluded: Set<String>, showOwn: Boolean): Boolean =
    if (outgoing) showOwn else senderUid !in excluded

// Stored values are absolute 16-bit PCM peaks. Scale at display time so old clips benefit too.
internal fun talkWaveformHeights(peaks: List<Int>): List<Float> {
    if (peaks.isEmpty()) return emptyList()
    // An isolated transient should not flatten the rest of the clip. Limit gain on near-silence.
    val reference = peaks.sorted()[((peaks.size - 1) * 9) / 10].coerceIn(4096, 32768)
    val noiseFloor = 32
    return peaks.map { peak ->
        val signal = peak.coerceIn(noiseFloor, reference) - noiseFloor
        sqrt(signal.toFloat() / (reference - noiseFloor))
    }
}

internal class TalkGroupHistory(
    context: Context,
    private val scope: CoroutineScope,
    private val device: AndroidAudioDevice,
) {
    companion object {
        const val defaultLimit = 1_000_000_000L
        const val unlimited = -1L
        val limits = listOf(250_000_000L, 500_000_000L, defaultLimit, 2_000_000_000L, 5_000_000_000L, unlimited)
    }
    private val preferences = context.getSharedPreferences("talk_group_history", Context.MODE_PRIVATE)
    var storageLimit by mutableStateOf(preferences.getLong("limitBytes", defaultLimit).takeIf { it in limits } ?: defaultLimit)
        private set
    var usedBytes by mutableStateOf(0L)
        private set
    private val folder = File(context.noBackupFilesDir, "talk_group_history")
    private val index = AtomicFile(File(folder, "index.json"))
    private val lock = Mutex()
    private var player: MediaPlayer? = null
    private var playbackVolumeJob: Job? = null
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
        if (expectedRevision != revision || samples.isEmpty() && clip.hasAudio) return
        update { previous ->
            val path = file(clip.id)
            if (previous.any { it.id == clip.id }) return@update previous
            try {
                if (clip.hasAudio) writeAtomic(AtomicFile(path), wav(samples))
                val saved = clip.copy(waveform = amplitudes(samples), durationMillis = samples.size * 1000L / 16_000)
                    .withStorageBytes(if (clip.hasAudio) path.length() else 0L)
                (previous + saved).sortedByDescending { it.time }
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

    fun setStorageLimit(limit: Long, confirmRemoval: ((Long) -> Unit)? = null) {
        if (limit !in limits) return
        update(limit, confirmRemoval) { it }
    }

    private fun update(newLimit: Long? = null, confirmRemoval: ((Long) -> Unit)? = null,
                       edit: (List<TalkClip>) -> List<TalkClip>) {
        scope.launch {
            lock.withLock {
                try {
                    val updated = withContext(Dispatchers.IO) {
                        folder.mkdirs()
                        val firstLoad = !initialized
                        if (firstLoad) {
                            records = read()
                            initialized = true
                        }
                        val edited = edit(records)
                        val next = edited.withinStorageLimit(newLimit ?: storageLimit)
                        if (confirmRemoval != null && next.size < edited.size) return@withContext null
                        val previous = records
                        if (next != previous) {
                            try {
                                writeAtomic(index, encode(next).toByteArray())
                            } catch (failure: java.io.IOException) {
                                val savedIds = previous.mapTo(hashSetOf()) { it.id }
                                edited.filter { it.hasAudio && it.id !in savedIds }.forEach { file(it.id).delete() }
                                throw failure
                            }
                            records = next
                        }
                        if (firstLoad) {
                            val known = records.mapTo(hashSetOf()) { "${it.id}.wav" }
                            folder.listFiles()?.filter { it.extension == "wav" && it.name !in known }?.forEach { it.delete() }
                        } else if (next.size < edited.size || edited.size < previous.size) {
                            val kept = next.mapTo(hashSetOf()) { it.id }
                            (previous.asSequence() + edited.asSequence()).distinctBy { it.id }
                                .filter { it.hasAudio && it.id !in kept }.forEach { file(it.id).delete() }
                        }
                        val used = if (records.isEmpty()) 0L else records.sumOf { it.audioBytes } + index.baseFile.length()
                        records to used
                    }
                    if (updated == null) {
                        newLimit?.let { confirmRemoval?.invoke(it) }
                        return@withLock
                    }
                    clips = updated.first
                    usedBytes = updated.second
                    if (playing != null && clips.none { it.id == playing }) stop()
                    if (newLimit != null) {
                        storageLimit = newLimit
                        preferences.edit().putLong("limitBytes", newLimit).apply()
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
        if (!clip.hasAudio) return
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
            next.setOnPreparedListener {
                if (player === it) {
                    val volume = device.playbackVolume
                    it.setVolume(volume, volume)
                    it.start()
                    playbackVolumeJob = scope.launch {
                        snapshotFlow { device.playbackVolume }.collect { current ->
                            if (player === next) next.setVolume(current, current)
                        }
                    }
                }
            }
            next.prepareAsync()
            playing = clip.id
            failed = false
        }.onFailure {
            failed = true
            stop()
        }
    }

    fun stop() {
        playbackVolumeJob?.cancel()
        playbackVolumeJob = null
        val current = player
        player = null
        current?.release()
        playing = null
    }

    private fun file(id: String) = File(folder, "$id.wav")

    private fun read(): List<TalkClip> {
        val bytes = try { index.readFully() } catch (_: java.io.FileNotFoundException) { return emptyList() }
        return try {
            decode(bytes)
        } catch (failure: org.json.JSONException) {
            throw java.io.IOException("Invalid talk history index", failure)
        } catch (failure: IllegalArgumentException) {
            throw java.io.IOException("Invalid talk history record", failure)
        }
    }

    private fun decode(bytes: ByteArray): List<TalkClip> {
        val entries = JSONArray(bytes.toString(Charsets.UTF_8))
        return (0 until entries.length()).mapNotNull {
            val item = entries.getJSONObject(it)
            val id = java.util.UUID.fromString(item.getString("id")).toString()
            val hasAudio = item.optBoolean("hasAudio", true)
            val audioBytes = if (hasAudio) {
                val recording = file(id)
                if (!recording.isFile) return@mapNotNull null
                recording.length()
            } else 0L
            val detail = item.getJSONArray("detail")
            val wave = item.getJSONArray("wave")
            TalkClip(id, item.getLong("time"), item.getString("name"),
                (0 until detail.length()).map(detail::getString),
                item.getBoolean("outgoing"), item.optString("sender").takeIf(String::isNotBlank),
                item.getBoolean("notPlayed"), (0 until wave.length()).map(wave::getInt),
                item.optLong("durationMillis", (audioBytes - 44).coerceAtLeast(0) * 1000 / 32_000),
                item.optJSONArray("targetNames")?.let { names -> List(names.length(), names::getString) }.orEmpty(),
                item.optJSONArray("servers")?.let { keys -> List(keys.length(), keys::getString) }.orEmpty(),
                hasAudio, decodeTalkFailedTargets(item.optJSONArray("failedTargets")), item.optBoolean("microphoneFailed"))
                .withStorageBytes(audioBytes)
        }
    }

    private fun TalkClip.withStorageBytes(audioBytes: Long): TalkClip {
        return copy(audioBytes = audioBytes, storageBytes = audioBytes + encodeClip(this).toString().toByteArray().size)
    }

    private fun encode(values: List<TalkClip>) = JSONArray(values.map(::encodeClip)).toString()

    private fun encodeClip(it: TalkClip) = JSONObject().put("id", it.id).put("time", it.time).put("name", it.name)
            .put("detail", JSONArray(it.detail)).put("outgoing", it.outgoing)
            .put("sender", it.senderUid.orEmpty()).put("notPlayed", it.notPlayed)
            .put("wave", JSONArray(it.waveform)).put("durationMillis", it.durationMillis)
            .put("targetNames", JSONArray(it.targetNames)).put("servers", JSONArray(it.serverKeys))
            .put("hasAudio", it.hasAudio).put("failedTargets", encodeTalkFailedTargets(it.failedTargets))
            .put("microphoneFailed", it.microphoneFailed)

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

internal fun encodeTalkFailedTargets(targets: List<TalkFailedTarget>): JSONArray = JSONArray(targets.map {
    JSONObject().put("name", it.name).put("kind", it.kind.storageKey).put("server", it.server.orEmpty())
        .put("members", JSONArray(it.missingMembers))
})

internal fun decodeTalkFailedTargets(entries: JSONArray?): List<TalkFailedTarget> =
    if (entries == null) emptyList() else (0 until entries.length()).mapNotNull {
        val target = entries.optJSONObject(it) ?: return@mapNotNull null
        val kind = TalkTargetKind.entries.firstOrNull { kind -> kind.storageKey == target.optString("kind") } ?: return@mapNotNull null
        val members = target.optJSONArray("members")?.let { names -> List(names.length(), names::getString) }.orEmpty()
        TalkFailedTarget(target.optString("name"), kind, target.optString("server").takeIf(String::isNotBlank), members)
    }
