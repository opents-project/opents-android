package org.opents.android

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import uniffi.opents_core.GroupWhisperReceipt
import uniffi.opents_core.Snapshot
import uniffi.opents_core.WhisperTargets

internal enum class TalkTargetKind(val storageKey: String) {
    MEMBER("MEMBER"), ROOM("CHANNEL"), SERVER_GROUP("SERVER_GROUP"), ROOM_GROUP("CHANNEL_GROUP");
}

internal data class TalkTarget(
    val server: String, val identityUid: String, val serverName: String,
    val kind: TalkTargetKind, val id: String, val name: String,
) {
    val account get() = ChatHistoryAccount(server, identityUid)
    val key get() = Triple(account, kind, id)
    val routeName get() = listOf(serverName.ifBlank { server }, identityUid.takeLast(8))
        .filter(String::isNotBlank).joinToString(" · ")
}

internal data class TalkGroup(
    val id: String, val name: String, val targets: List<TalkTarget>, val allowsContinuous: Boolean = false,
) {
    fun keepsSendingAfterRelease(heldMillis: Long, longPressMillis: Long): Boolean =
        allowsContinuous && heldMillis in 0L until longPressMillis
}

internal enum class TalkReleaseMode { TIMED, CONTINUOUS }

internal class TalkPress(private val allowsContinuous: Boolean) {
    var handsFree by mutableStateOf(false)
        private set

    fun keepSending(mode: TalkReleaseMode): Boolean {
        if (handsFree || (mode == TalkReleaseMode.CONTINUOUS) != allowsContinuous) return false
        handsFree = true
        return true
    }
}

internal val Snapshot.confirmedTalkAway: Boolean
    get() = connectedChatAccount() != null && selfMember()?.awayMessage != null

internal fun Snapshot.talkTargets(): List<TalkTarget> {
    val account = connectedChatAccount() ?: return emptyList()
    val members = rooms.flatMap { it.memberDetails }.filterNot { it.isSelf }
    fun target(kind: TalkTargetKind, id: Any, name: String) =
        TalkTarget(account.server, account.identity, server, kind, id.toString(), name)
    return (members.mapNotNull { member -> member.uid?.takeIf(String::isNotBlank)?.let {
        target(TalkTargetKind.MEMBER, it, member.name)
    } } + rooms.map { target(TalkTargetKind.ROOM, it.id, it.name) } +
        members.flatMap { it.serverGroups }.map { target(TalkTargetKind.SERVER_GROUP, it.id, it.name) } +
        roomGroups.map { target(TalkTargetKind.ROOM_GROUP, it.id, it.name) } +
        members.mapNotNull { it.roomGroup }.map { target(TalkTargetKind.ROOM_GROUP, it.id, it.name) })
        .distinctBy { it.key }
}

internal data class ResolvedTalkTargets(
    val wire: WhisperTargets?, val opened: List<TalkTarget>, val unavailable: List<TalkTarget>,
    val membersByTarget: Map<TalkTarget, Map<String, String>> = emptyMap(),
) {
    val failed get() = unavailable.isNotEmpty()
}

internal fun Snapshot.resolveTalkTargets(targets: List<TalkTarget>): ResolvedTalkTargets {
    val account = connectedChatAccount() ?: return ResolvedTalkTargets(null, emptyList(), targets)
    val people = rooms.flatMap { it.memberDetails }.filterNot { it.isSelf }
    val roomIds = linkedSetOf<ULong>()
    val uids = linkedSetOf<String>()
    val opened = mutableListOf<TalkTarget>()
    val membersByTarget = mutableMapOf<TalkTarget, Map<String, String>>()
    for (target in targets) {
        if (target.account != account) continue
        val id = target.id.toULongOrNull()
        if (target.kind == TalkTargetKind.ROOM) {
            if (id != null && rooms.any { it.id == id }) {
                roomIds.add(id)
                opened += target
            }
            continue
        }
        val matches = people.asSequence().filter {
            when (target.kind) {
                TalkTargetKind.MEMBER -> it.uid == target.id
                TalkTargetKind.SERVER_GROUP -> it.serverGroups.any { group -> group.id == id }
                TalkTargetKind.ROOM_GROUP -> it.roomGroup?.id == id
                TalkTargetKind.ROOM -> false
            }
        }.mapNotNull { member -> member.uid?.takeIf(String::isNotBlank)?.let { it to member.name } }
            .toMap().toSortedMap()
        uids += matches.keys
        if (matches.isNotEmpty()) {
            opened += target
            membersByTarget[target] = matches
        }
    }
    if (roomIds.size + uids.size > 32) return ResolvedTalkTargets(null, emptyList(), targets)
    val wire = if (roomIds.isEmpty() && uids.isEmpty()) null else WhisperTargets(roomIds.toList(), uids.toList())
    return ResolvedTalkTargets(wire, opened, targets - opened.toSet(), membersByTarget)
}

internal data class TalkRouteResult(
    val sent: List<TalkTarget>, val missingMembers: Map<TalkTarget, List<String>>,
)

internal fun openedTalkTargets(
    targets: List<TalkTarget>,
    membersByTarget: Map<TalkTarget, Map<String, String>>,
    receipt: GroupWhisperReceipt,
): TalkRouteResult {
    val rooms = receipt.rooms.toSet()
    val uids = receipt.clientUids.toSet()
    val sent = mutableListOf<TalkTarget>()
    val missing = linkedMapOf<TalkTarget, List<String>>()
    for (target in targets) {
        if (target.kind == TalkTargetKind.ROOM) {
            if (target.id.toULongOrNull() in rooms) sent += target else missing[target] = emptyList()
        } else {
            val expected = membersByTarget[target].orEmpty()
            val hasRecipient = expected.keys.any { it in uids }
            val absent = expected.filterKeys { it !in uids }
            if (hasRecipient) sent += target
            if (!hasRecipient || absent.isNotEmpty()) {
                missing[target] = if (hasRecipient) absent.values.filter(String::isNotBlank).distinct() else emptyList()
            }
        }
    }
    return TalkRouteResult(sent, missing)
}

internal fun decodeLegacyTalkTargets(account: ChatHistoryAccount, serverName: String, text: String): List<TalkTarget> {
    val saved = JSONObject(text)
    fun entries(field: String, kind: TalkTargetKind): List<TalkTarget> {
        val data = saved.getJSONObject(field)
        return data.keys().asSequence().filter(String::isNotBlank).map {
            TalkTarget(account.server, account.identity, serverName, kind, it, data.getString(it))
        }.toList()
    }
    return entries("channels", TalkTargetKind.ROOM) + entries("members", TalkTargetKind.MEMBER)
}

internal fun decodeTalkGroups(text: String): List<TalkGroup> {
    val array = JSONArray(text)
    return (0 until array.length()).map { index ->
        val group = array.getJSONObject(index)
        val targets = group.getJSONArray("targets")
        TalkGroup(group.getString("id"), group.getString("name"), (0 until targets.length()).map {
            val target = targets.getJSONObject(it)
            TalkTarget(target.getString("server"), target.optString("identityUid"), target.getString("serverName"),
                TalkTargetKind.entries.first { it.storageKey == target.getString("kind") }, target.getString("id"), target.getString("name"))
        }, group.optBoolean("allowsContinuous"))
    }
}

internal fun encodeTalkGroups(value: List<TalkGroup>): String = JSONArray(value.map { group ->
    JSONObject().put("id", group.id).put("name", group.name)
        .put("allowsContinuous", group.allowsContinuous).put("targets", JSONArray(group.targets.map {
        JSONObject().put("server", it.server).put("serverName", it.serverName)
            .put("identityUid", it.identityUid)
            .put("kind", it.kind.storageKey).put("id", it.id).put("name", it.name)
    }))
}).toString()

internal class IntercomFeedback(
    private val emit: (IntercomCue) -> Unit,
    private val haptic: () -> Unit = {},
) {
    private var reportedFailure = false
    private var started = false
    private var finished = false

    fun sent() {
        if (started || finished) return
        started = true
        emit(IntercomCue.START)
        haptic()
    }

    fun finish(failed: Boolean = false, playFailure: () -> Boolean = { false }) {
        // A receipt may arrive after release. Keep immediate end feedback, but if the
        // failure is already known use its enabled cue instead of playing both.
        val replaced = if (failed && !reportedFailure) {
            reportedFailure = true
            playFailure()
        } else false
        if (finished) return
        finished = true
        if (started) {
            if (!replaced) emit(IntercomCue.END)
            haptic()
        }
    }
}

internal class TalkGroups(
    private val context: Context,
    private val scope: CoroutineScope,
    private val device: AndroidAudioDevice,
) {
    private val sounds = RoomSounds.get(context)
    private val preferences = context.getSharedPreferences("talk_groups_v1", Context.MODE_PRIVATE)
    private val legacy = context.getSharedPreferences("whisper_targets_v1", Context.MODE_PRIVATE)
    val history = TalkGroupHistory(context, scope, device)

    var groups by mutableStateOf(readGroups())
        private set
    var filters by mutableStateOf(preferences.getStringSet("filtered", emptySet()).orEmpty().toSet())
        private set
    var mutedSenders by mutableStateOf(preferences.getStringSet("muted_live", emptySet()).orEmpty().toSet())
        private set
    var showOwnHistory by mutableStateOf(!preferences.getBoolean("hide_own_history", false))
        private set
    val hasSenderFilters get() = filters.isNotEmpty() || !showOwnHistory
    var sending by mutableStateOf<String?>(null)
        private set
    private var hold by mutableStateOf<Hold?>(null)
    private var capture: Job? = null
    val held get() = hold != null
    val heldGroupId get() = hold?.group?.id
    val latchedGroupId get() = hold?.takeIf { it.press.handsFree }?.group?.id

    private data class Route(
        val audio: AndroidVoice, val token: ULong, val targets: List<TalkTarget>,
        val membersByTarget: Map<TalkTarget, Map<String, String>>,
    )

    private data class PendingSegment(
        val number: ULong, val time: Long, val routes: List<Route>, val samples: ShortArray,
    )

    private class Hold(
        val owner: ConnectionModel, val group: TalkGroup, val room: ULong,
        val generation: ULong, val historyRevision: Long, val feedback: IntercomFeedback,
    ) {
        val press = TalkPress(group.allowsContinuous)
        val readyToRoute = CompletableDeferred<Unit>()
        val suppressed = mutableListOf<AndroidVoice>()
        val routes = CopyOnWriteArrayList<Route>()
        val temporaryReturns = mutableSetOf<ConnectionModel>()
        @Volatile var openingComplete = false
        @Volatile var released = false
        var routingAttempted = false
        @Volatile var failed = false
        val disconnectedTargets = mutableListOf<TalkTarget>()
        val history = TalkSendHistory(group)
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
        if (hold?.group?.id == group.id) end()
        val index = groups.indexOfFirst { it.id == group.id }
        val edited = group.copy(name = group.name.trim(), targets = group.targets.distinctBy { it.key })
        updateGroups(if (index < 0) groups + edited else groups.toMutableList().apply { set(index, edited) })
    }

    fun delete(id: String) {
        if (hold?.group?.id == id) end()
        updateGroups(groups.filterNot { it.id == id })
    }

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

    fun toggleFilter(uid: String) {
        filters = if (uid in filters) filters - uid else filters + uid
        preferences.edit().putStringSet("filtered", filters).apply()
    }

    fun toggleLiveMute(uid: String, models: List<ConnectionModel>) {
        setLiveMutes(if (uid in mutedSenders) mutedSenders - uid else mutedSenders + uid, models)
    }

    fun unmuteEveryone(models: List<ConnectionModel>) = setLiveMutes(emptySet(), models)

    private fun setLiveMutes(senders: Set<String>, models: List<ConnectionModel>) {
        mutedSenders = senders
        preferences.edit { putStringSet("muted_live", senders) }
        models.forEach { it.talkAudio?.filterTalkSenders(mutedSenders) }
    }

    fun toggleOwnHistory() {
        showOwnHistory = !showOwnHistory
        preferences.edit().putBoolean("hide_own_history", !showOwnHistory).apply()
    }

    fun clearSenderFilters() {
        filters = emptySet()
        showOwnHistory = true
        preferences.edit().remove("filtered").remove("hide_own_history").apply()
    }

    @SuppressLint("MissingPermission")
    fun begin(
        group: TalkGroup, owner: ConnectionModel, models: List<ConnectionModel>, waitForLongPress: Boolean,
        haptic: () -> Unit,
    ): TalkPress? {
        if (hold != null || !owner.canStartTalkGroup) return null
        val state = owner.currentTalkSnapshot() ?: return null
        val room = state.currentRoom ?: return null
        val feedback = IntercomFeedback(emit = { cue ->
            if (!owner.outputMuted) sounds.playIntercom(cue)
        }, haptic = haptic)
        val request = Hold(owner, group, room, state.audioGeneration, history.revision, feedback)
        hold = request
        models.mapNotNull { it.talkAudio }.distinct().forEach {
            it.suppressRoom(true)
            request.suppressed += it
        }
        owner.pauseRoomCapture()
        if (!waitForLongPress) request.readyToRoute.complete(Unit)
        val previous = capture
        capture = scope.launch {
            try {
                previous?.join()
                request.readyToRoute.await()
                request.routingAttempted = true
                coroutineScope {
                    val ready = CompletableDeferred<Boolean>()
                    val opening = launch {
                        openRoutes(request, models, ready)
                        request.openingComplete = true
                        ready.complete(false)
                    }
                    try {
                        if (ready.await()) record(request)
                    } finally {
                        opening.cancelAndJoin()
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                android.util.Log.w("OpenTS.Audio", "Talk group capture failed", failure)
                request.history.microphoneFailed = true
            } finally {
                closeRoutes(request)
                finishTemporaryReturns(request)
                request.history.markUnavailable(request.disconnectedTargets)
                publish(request, request.history.finish(request.routingAttempted))
                finishFeedback(request)
                if (hold === request) {
                    if (request.press.handsFree) end()
                }
            }
        }
        return request.press
    }

    fun routeAfterLongPress(press: TalkPress) {
        val request = hold
        if (request?.press === press) request.readyToRoute.complete(Unit)
    }

    fun latch(press: TalkPress): Boolean {
        val request = hold ?: return false
        if (request.press !== press || capture?.isActive != true) return false
        return press.keepSending(TalkReleaseMode.CONTINUOUS)
    }

    // A named accessibility action offers a bounded alternative to physically holding the button.
    fun limitAccessiblePress(press: TalkPress): Boolean {
        val request = hold ?: return false
        if (request.press !== press || capture?.isActive != true || !press.keepSending(TalkReleaseMode.TIMED)) return false
        scope.launch {
            delay(5_000L)
            release(press)
        }
        return true
    }

    fun release(press: TalkPress) {
        if (hold?.press === press) end()
    }

    fun stopLatched(group: TalkGroup, owner: ConnectionModel): Boolean {
        val request = hold ?: return false
        if (request.group.id != group.id || request.owner !== owner || !request.press.handsFree) return false
        end()
        return true
    }

    private suspend fun openRoutes(
        request: Hold, models: List<ConnectionModel>, ready: CompletableDeferred<Boolean>,
    ) = coroutineScope {
        request.group.targets.groupBy { it.account }.map { (account, targets) ->
            async {
                val candidates = models.mapNotNull { model ->
                    val state = model.currentTalkSnapshot() ?: return@mapNotNull null
                    if (state.connectedChatAccount() != account ||
                        state.resolveTalkTargets(targets).wire == null) return@mapNotNull null
                    model to state
                }.sortedBy { (_, state) -> state.confirmedTalkAway }
                val opened = candidates.firstNotNullOfOrNull { (model, state) ->
                    request.temporaryReturns += model
                    val route = openRoute(request, model, state, targets)
                    if (route == null) {
                        model.finishGroupTalkReturn(request)
                        request.temporaryReturns -= model
                    }
                    route
                }
                if (opened != null) {
                    request.routes += opened
                    ready.complete(true)
                }
            }
        }.awaitAll()
    }

    private suspend fun openRoute(
        request: Hold, model: ConnectionModel, initial: Snapshot, targets: List<TalkTarget>,
    ): Route? {
        val state = model.returnForGroupTalk(request, initial) ?: return null
        if (hold !== request || request.released) return null
        val audio = model.talkAudio ?: return null
        val resolution = state.resolveTalkTargets(targets)
        val wire = resolution.wire ?: return null
        val token = audio.beginGroupWhisper(wire)
        if (token == 0uL) return null
        return Route(audio, token, resolution.opened, resolution.membersByTarget)
    }

    private fun finishTemporaryReturns(request: Hold) {
        request.temporaryReturns.forEach { it.finishGroupTalkReturn(request) }
        request.temporaryReturns.clear()
    }

    private fun publish(request: Hold, entry: TalkSendHistory.Entry?) {
        if (entry == null) return
        // Several segments can fail in a single hold. Report once after all receipts have arrived.
        if (entry.clip.failedTargets.isNotEmpty() || entry.clip.microphoneFailed) request.failed = true
        scope.launch { history.add(entry.clip, entry.samples, request.historyRevision) }
    }

    private suspend fun record(request: Hold) {
        val pcm = ShortArray(16_000 * 60)
        var size = 0
        var timestamp = System.currentTimeMillis()
        var opened = emptyList<Route>()
        var segment = 1uL
        val pending = ArrayDeque<PendingSegment>()
        fun finish() {
            if (size > 0) {
                pending += PendingSegment(segment++, timestamp, opened, pcm.copyOf(size))
                size = 0
            }
        }
        fun drain() {
            while (pending.isNotEmpty()) {
                val next = pending.first()
                val receipts = next.routes.map { it.audio.groupWhisperReceipt(it.token, next.number) }
                if (receipts.any { !it.complete }) return
                pending.removeFirst()
                val results = next.routes.zip(receipts).map { (route, receipt) ->
                    openedTalkTargets(route.targets, route.membersByTarget, receipt)
                }
                val missingMembers = results.flatMap { it.missingMembers.entries }.associate { it.toPair() }
                val actual = results.flatMap { it.sent }.distinctBy { it.key }
                publish(request, request.history.segment(next.time, actual, next.samples, missingMembers))
            }
        }
        val capturePcm = CapturePcm()
        var reportedSending = false
        try {
            device.captureAudio { samples ->
                val alive = request.routes.filter { it.audio.groupWhisperActive(it.token) }
                if (alive != opened) {
                    val lost = opened - alive.toSet()
                    if (lost.isNotEmpty()) finish()
                    opened = alive
                    if (!request.released && lost.isNotEmpty()) {
                        request.history.markUnavailable(lost.flatMap { it.targets })
                        if (alive.isEmpty() && request.openingComplete) scope.launch {
                            if (hold === request) {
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
                        if (hold === request) {
                            sending = request.group.id.takeIf { nowSending }
                            if (nowSending) request.feedback.sent()
                        }
                    }
                }
                if (alive.isNotEmpty()) {
                    val frame = capturePcm.encode(samples)
                    alive.forEach { it.audio.submitGroupPcm(it.token, segment, frame) }
                    if (!request.released && nowSending && samples.hasAudibleVoice()) device.noteVoiceActivity()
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
                drain()
            }
        } finally {
            finish()
            request.routes.forEach { it.audio.endGroupWhisper(it.token) }
            drain()
        }
    }

    private fun closeRoutes(request: Hold) {
        request.routes.forEach { it.audio.endGroupWhisper(it.token) }
        if (hold === request) sending = null
    }

    fun cancel(owner: ConnectionModel) {
        if (hold?.owner === owner) end()
    }

    private fun finishFeedback(request: Hold) {
        request.feedback.finish(request.failed) {
            val enabled = sounds.enabled("intercom.failed")
            if (enabled) sounds.playEvent("intercom.failed") {
                !request.owner.outputMuted && (hold == null || hold === request)
            }
            enabled
        }
    }

    fun end() {
        val request = hold ?: return
        request.released = true
        closeRoutes(request)
        hold = null
        finishFeedback(request)
        capture?.cancel()
        finishTemporaryReturns(request)
        request.suppressed.forEach { it.suppressRoom(false) }
        request.owner.resumeRoomCapture()
    }

    fun ownerStateChanged(owner: ConnectionModel, state: Snapshot) {
        val request = hold ?: return
        if (request.owner === owner && (state.reconnecting || state.currentRoom != request.room ||
                state.audioGeneration != request.generation)) {
            end()
            return
        }

    }

    fun connectionAudioLost(owner: ConnectionModel, audio: AndroidVoice) {
        val request = hold ?: return
        val disconnected = request.routes.filter { it.audio === audio }
        request.disconnectedTargets += disconnected.flatMap { it.targets }
        if (request.owner === owner) {
            end()
        } else {
            disconnected.forEach { audio.endGroupWhisper(it.token) }
            if (request.temporaryReturns.remove(owner)) owner.finishGroupTalkReturn(request)
        }
    }
}
