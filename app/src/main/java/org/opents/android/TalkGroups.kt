package org.opents.android

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import uniffi.opents_core.Snapshot
import uniffi.opents_core.WhisperTargets

internal enum class TalkTargetKind { MEMBER, CHANNEL, SERVER_GROUP, CHANNEL_GROUP }

internal data class TalkTarget(
    val server: String, val identityUid: String, val serverName: String,
    val kind: TalkTargetKind, val id: String, val name: String,
) {
    val account get() = ChatHistoryAccount(server, identityUid)
    val key get() = Triple(account, kind, id)
    val routeName get() = listOf(serverName.ifBlank { server }, identityUid.takeLast(8))
        .filter(String::isNotBlank).joinToString(" · ")
}

internal data class TalkGroup(val id: String, val name: String, val targets: List<TalkTarget>)

internal fun Snapshot.talkTargets(): List<TalkTarget> {
    val account = connectedChatAccount() ?: return emptyList()
    val members = rooms.flatMap { it.memberDetails }.filterNot { it.isSelf }
    fun target(kind: TalkTargetKind, id: Any, name: String) =
        TalkTarget(account.server, account.identity, server, kind, id.toString(), name)
    return (members.mapNotNull { member -> member.uid?.takeIf(String::isNotBlank)?.let {
        target(TalkTargetKind.MEMBER, it, member.name)
    } } + rooms.map { target(TalkTargetKind.CHANNEL, it.id, it.name) } +
        members.flatMap { it.serverGroups }.map { target(TalkTargetKind.SERVER_GROUP, it.id, it.name) } +
        channelGroups.map { target(TalkTargetKind.CHANNEL_GROUP, it.id, it.name) } +
        members.mapNotNull { it.channelGroup }.map { target(TalkTargetKind.CHANNEL_GROUP, it.id, it.name) })
        .distinctBy { it.key }
}

internal data class ResolvedTalkTargets(val wire: WhisperTargets?, val opened: List<TalkTarget>, val failed: Boolean)

internal fun Snapshot.resolveTalkTargets(targets: List<TalkTarget>): ResolvedTalkTargets {
    val account = connectedChatAccount() ?: return ResolvedTalkTargets(null, emptyList(), true)
    val people = rooms.flatMap { it.memberDetails }.filterNot { it.isSelf }
    val channels = linkedSetOf<ULong>()
    val uids = linkedSetOf<String>()
    val opened = mutableListOf<TalkTarget>()
    var failed = false
    for (target in targets) {
        if (target.account != account) {
            failed = true
            continue
        }
        val id = target.id.toULongOrNull()
        if (target.kind == TalkTargetKind.CHANNEL) {
            if (id != null && rooms.any { it.id == id }) {
                channels.add(id)
                opened += target
            } else failed = true
            continue
        }
        val matches = people.asSequence().filter {
            when (target.kind) {
                TalkTargetKind.MEMBER -> it.uid == target.id
                TalkTargetKind.SERVER_GROUP -> it.serverGroups.any { group -> group.id == id }
                TalkTargetKind.CHANNEL_GROUP -> it.channelGroup?.id == id
                TalkTargetKind.CHANNEL -> false
            }
        }.mapNotNull { it.uid?.takeIf(String::isNotBlank) }.distinct().sorted().toList()
        uids += matches
        if (matches.isEmpty()) failed = true else opened += target
    }
    if (channels.size + uids.size > 32) return ResolvedTalkTargets(null, emptyList(), true)
    val wire = if (channels.isEmpty() && uids.isEmpty()) null else WhisperTargets(channels.toList(), uids.toList())
    return ResolvedTalkTargets(wire, opened, failed)
}

internal fun decodeLegacyTalkTargets(account: ChatHistoryAccount, serverName: String, text: String): List<TalkTarget> {
    val saved = JSONObject(text)
    fun entries(field: String, kind: TalkTargetKind): List<TalkTarget> {
        val data = saved.getJSONObject(field)
        return data.keys().asSequence().filter(String::isNotBlank).map {
            TalkTarget(account.server, account.identity, serverName, kind, it, data.getString(it))
        }.toList()
    }
    return entries("channels", TalkTargetKind.CHANNEL) + entries("members", TalkTargetKind.MEMBER)
}

internal fun decodeTalkGroups(text: String): List<TalkGroup> {
    val array = JSONArray(text)
    return (0 until array.length()).map { index ->
        val group = array.getJSONObject(index)
        val targets = group.getJSONArray("targets")
        TalkGroup(group.getString("id"), group.getString("name"), (0 until targets.length()).map {
            val target = targets.getJSONObject(it)
            TalkTarget(target.getString("server"), target.optString("identityUid"), target.getString("serverName"),
                TalkTargetKind.valueOf(target.getString("kind")), target.getString("id"), target.getString("name"))
        })
    }
}

internal fun encodeTalkGroups(value: List<TalkGroup>): String = JSONArray(value.map { group ->
    JSONObject().put("id", group.id).put("name", group.name).put("targets", JSONArray(group.targets.map {
        JSONObject().put("server", it.server).put("serverName", it.serverName)
            .put("identityUid", it.identityUid)
            .put("kind", it.kind.name).put("id", it.id).put("name", it.name)
    }))
}).toString()

internal class TalkGroups(
    private val context: Context,
    private val scope: CoroutineScope,
    private val device: AndroidAudioDevice,
) {
    private val preferences = context.getSharedPreferences("talk_groups_v1", Context.MODE_PRIVATE)
    private val legacy = context.getSharedPreferences("whisper_targets_v1", Context.MODE_PRIVATE)
    val history = TalkGroupHistory(context, scope)

    var groups by mutableStateOf(readGroups())
        private set
    var filters by mutableStateOf(preferences.getStringSet("filtered", emptySet()).orEmpty().toSet())
        private set
    var showOwnHistory by mutableStateOf(!preferences.getBoolean("hide_own_history", false))
        private set
    val hasSenderFilters get() = filters.isNotEmpty() || !showOwnHistory
    var sending by mutableStateOf<String?>(null)
        private set
    var unavailableServers by mutableStateOf(emptyList<String>())
        private set
    var inputFailed by mutableStateOf(false)
        private set
    private var hold by mutableStateOf<Hold?>(null)
    private var capture: Job? = null
    val held get() = hold != null

    private data class Route(
        val audio: AndroidVoice, val token: ULong, val targets: List<TalkTarget>,
    )

    private class Hold(
        val owner: ConnectionModel, val group: TalkGroup, val channel: ULong,
        val generation: ULong, val historyRevision: Long,
    ) {
        val suppressed = mutableListOf<AndroidVoice>()
        val routes = mutableListOf<Route>()
    }

    private fun readGroups() = runCatching {
        decodeTalkGroups(preferences.getString("groups", "[]").orEmpty())
    }.getOrDefault(emptyList())

    private fun updateGroups(value: List<TalkGroup>) {
        groups = value
        preferences.edit().putString("groups", encodeTalkGroups(value)).apply()
    }

    fun save(group: TalkGroup) {
        if (group.targets.isEmpty() || group.name.isBlank()) return
        val index = groups.indexOfFirst { it.id == group.id }
        val edited = group.copy(name = group.name.trim(), targets = group.targets.distinctBy { it.key })
        updateGroups(if (index < 0) groups + edited else groups.toMutableList().apply { set(index, edited) })
    }

    fun delete(id: String) = updateGroups(groups.filterNot { it.id == id })

    fun migrate(account: ChatHistoryAccount, serverName: String) {
        val key = "legacy:${account.storageKey}"
        val alreadyMigrated = preferences.getBoolean(key, false)
        val existing = groups.firstOrNull { it.id == key }
        if (alreadyMigrated && (existing == null || existing.targets.none { it.identityUid.isBlank() })) return
        val text = legacy.getString(account.storageKey, null) ?: return
        val targets = runCatching { decodeLegacyTalkTargets(account, serverName, text) }.getOrNull() ?: return
        val next = when {
            existing != null -> groups.map { group ->
                if (group.id != key) group else group.copy(targets = group.targets.map { old ->
                    if (old.identityUid.isBlank() && old.server == account.server &&
                        targets.any { it.kind == old.kind && it.id == old.id }) {
                        old.copy(identityUid = account.identity)
                    } else old
                }.distinctBy { it.key })
            }
            targets.isNotEmpty() -> groups + TalkGroup(key, serverName, targets)
            else -> groups
        }
        preferences.edit().putBoolean(key, true).putString("groups", encodeTalkGroups(next)).apply()
        groups = next
    }

    fun toggleFilter(uid: String, models: List<ConnectionModel>) {
        filters = if (uid in filters) filters - uid else filters + uid
        preferences.edit().putStringSet("filtered", filters).apply()
        models.forEach { it.talkAudio?.filterTalkSenders(filters) }
    }

    fun toggleOwnHistory() {
        showOwnHistory = !showOwnHistory
        preferences.edit().putBoolean("hide_own_history", !showOwnHistory).apply()
    }

    fun clearSenderFilters(models: List<ConnectionModel>) {
        filters = emptySet()
        showOwnHistory = true
        preferences.edit().remove("filtered").remove("hide_own_history").apply()
        models.forEach { it.talkAudio?.filterTalkSenders(emptySet()) }
    }

    @SuppressLint("MissingPermission")
    fun begin(group: TalkGroup, owner: ConnectionModel, models: List<ConnectionModel>): Boolean {
        if (hold != null || !owner.canStartTalkGroup) return false
        val state = owner.currentTalkSnapshot() ?: return false
        val channel = state.currentChannel ?: return false
        inputFailed = false
        unavailableServers = emptyList()
        val request = Hold(owner, group, channel, state.audioGeneration, history.revision)
        hold = request
        models.mapNotNull { it.talkAudio }.distinct().forEach {
            it.suppressChannel(true)
            request.suppressed += it
        }
        owner.pauseChannelCapture()
        val previous = capture
        capture = scope.launch {
            try {
                previous?.join()
                device.communication.capture {
                    openRoutes(request, models)
                    if (request.routes.isEmpty()) return@capture
                    withContext(Dispatchers.IO) {
                        record(request)
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                android.util.Log.w("OpenTS.Audio", "Talk group capture failed", failure)
                inputFailed = true
            } finally {
                closeRoutes(request)
            }
        }
        return true
    }

    private fun openRoutes(request: Hold, models: List<ConnectionModel>) {
        val failures = mutableListOf<String>()
        for ((account, targets) in request.group.targets.groupBy { it.account }) {
            val serverName = targets.first().routeName
            val opened = models.firstNotNullOfOrNull { model ->
                val state = model.currentTalkSnapshot() ?: return@firstNotNullOfOrNull null
                if (state.connectedChatAccount() != account) return@firstNotNullOfOrNull null
                val audio = model.talkAudio ?: return@firstNotNullOfOrNull null
                val resolution = state.resolveTalkTargets(targets)
                val wire = resolution.wire ?: return@firstNotNullOfOrNull null
                val token = audio.beginGroupWhisper(wire)
                if (token == 0uL) return@firstNotNullOfOrNull null
                if (resolution.failed) failures += serverName
                Route(audio, token, resolution.opened)
            }
            if (opened == null) failures += serverName else request.routes += opened
        }
        unavailableServers = failures.distinct()
    }

    private suspend fun record(request: Hold) {
        val routes = request.routes.toList()
        val pcm = ShortArray(16_000 * 60)
        var size = 0
        var timestamp = System.currentTimeMillis()
        var opened = routes
        fun finish() {
            val sent = opened.filter { it.audio.groupWhisperHasSent(it.token) }
            if (size > 0 && sent.isNotEmpty()) {
                val destinations = sent.flatMap { it.targets }.distinctBy { it.key }
                val details = destinations.groupBy { it.account }.values
                val qualified = details.map { targets ->
                    val first = targets.first()
                    val label = first.serverName.ifBlank { first.server }
                    val routeLabel = if (details.count { it.first().server == first.server } > 1) first.routeName else label
                    "$routeLabel · ${targets.joinToString { it.name }}"
                }
                val clip = TalkClip(UUID.randomUUID().toString(), timestamp, request.group.name,
                    qualified, outgoing = true, targetNames = destinations.map { it.name },
                    serverKeys = details.map { it.first().server })
                val samples = pcm.copyOf(size)
                scope.launch { history.add(clip, samples, request.historyRevision) }
            }
            size = 0
        }
        var reportedSending = false
        try {
            captureCommunicationAudio({}) { samples ->
                val alive = routes.filter { it.audio.groupWhisperActive(it.token) }
                if (alive != opened) {
                    finish()
                    opened = alive
                    scope.launch {
                        if (hold === request) {
                            unavailableServers = (unavailableServers + (routes - alive.toSet())
                                .flatMap { route -> route.targets.map { it.routeName } }).distinct()
                            if (alive.isEmpty()) {
                                sending = null
                                capture?.cancel()
                            }
                        }
                    }
                }
                val nowSending = alive.any { it.audio.groupWhisperHasSent(it.token) }
                if (nowSending != reportedSending) {
                    reportedSending = nowSending
                    scope.launch {
                        if (hold === request) sending = request.group.id.takeIf { nowSending }
                    }
                }
                if (alive.isNotEmpty()) {
                    val frame = samples.map { it / 32768f }
                    alive.forEach { it.audio.submitGroupPcm(it.token, frame) }
                }
                if (alive.isNotEmpty()) {
                    if (size == 0) {
                        timestamp = System.currentTimeMillis()
                    }
                    for (i in samples.indices step 3) {
                        pcm[size++] = ((samples[i].toInt() + samples[i + 1] + samples[i + 2]) / 3).toShort()
                    }
                    if (size == pcm.size) {
                        finish()
                    }
                }
            }
        } finally {
            finish()
        }
    }

    private fun closeRoutes(request: Hold) {
        request.routes.forEach { it.audio.endGroupWhisper(it.token) }
        if (hold === request) sending = null
    }

    fun cancel(owner: ConnectionModel) {
        if (hold?.owner === owner) end()
    }

    fun end() {
        val request = hold ?: return
        closeRoutes(request)
        hold = null
        capture?.cancel()
        request.suppressed.forEach { it.suppressChannel(false) }
        request.owner.resumeChannelCapture()
    }

    fun ownerStateChanged(owner: ConnectionModel, state: Snapshot) {
        val request = hold ?: return
        if (request.owner === owner && (state.reconnecting || state.currentChannel != request.channel ||
                state.audioGeneration != request.generation)) {
            end()
        }
    }

    fun connectionAudioLost(owner: ConnectionModel, audio: AndroidVoice) {
        val request = hold ?: return
        if (request.owner === owner) {
            end()
        } else {
            request.routes.filter { it.audio === audio }.forEach { audio.endGroupWhisper(it.token) }
        }
    }
}
