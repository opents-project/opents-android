package org.opents.android

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.opents_core.ChatLine
import uniffi.opents_core.ChatScope
import uniffi.opents_core.ConnectionQuality
import uniffi.opents_core.GroupKind
import uniffi.opents_core.ListedGroup
import uniffi.opents_core.RoomMember
import uniffi.opents_core.LoginOptions
import uniffi.opents_core.OfflineMessageAction
import uniffi.opents_core.OfflineMessageResponse
import uniffi.opents_core.Session
import uniffi.opents_core.Snapshot
import uniffi.opents_core.WhisperActivity
import uniffi.opents_core.storedIdentityUid
import uniffi.opents_core.exportIdentityBackup
import uniffi.opents_core.parseIdentityExport

class ConnectionModel(application: Application) : AndroidViewModel(application) {
    private var privilegeKeyServer: String? = null
    var privilegeKey by mutableStateOf("")
        private set
    private val store by lazy { ConnectionStore.shared(application) }
    internal val clientDiagnostics by lazy { (application as OpenTsApplication).clientDiagnostics }
    private val audioDevice = (application as OpenTsApplication).audioDevice
    private val sessionDisconnects = (application as OpenTsApplication).sessionDisconnects
    private val capturePreferences = CapturePreferences(application)
    internal val awayPreferences by lazy { (application as OpenTsApplication).awayPreferences }
    private var pendingAway by mutableStateOf<AwayTarget?>(null)
    internal val awayTarget: AwayTarget?
        get() {
            val state = snapshot ?: return null
            val server = state.serverKey ?: return null
            if (state.currentChannel == null || state.reconnecting || state.selfMember() == null) return null
            return AwayTarget(notificationConnection, server, state.audioGeneration)
        }
    internal val updatingAway: Boolean
        get() = pendingAway?.let { it == awayTarget } == true
    private val cues = ChannelCueTracker()
    private val sounds by lazy { ChannelSounds.get(application) }
    private var captureServer: String? = null
    private var calibrationJob: Job? = null
    var calibrating by mutableStateOf(false)
        private set
    var calibrationFailed by mutableStateOf(false)
        private set
    var captureLevel by mutableStateOf(-100f)
        private set
    val canCalibrate: Boolean
        get() = visible && !calibrating && !microphoneTest.busy && !recordingVoice &&
            transmissionMode == TransmissionMode.VOICE_ACTIVATION &&
            snapshot?.let { state ->
                !state.reconnecting && state.rooms.any { it.id == state.currentChannel && it.audioSupported }
            } == true
    private val alerts by lazy { ClientNotifications(application) }
    internal var notificationConnection = UUID.randomUUID().toString()
        private set
    private var polling: Job? = null
    internal val microphoneTest = MicrophoneTest(
        viewModelScope,
        audioDevice,
        canStart = { !active && visible && !calibrating },
    )
    private var connectionAttempt = 0
    private var connectionDiagnostic: ConnectionDiagnosticAttempt? = null
    private var session: Session? = null
    private var audio by mutableStateOf<AndroidVoice?>(null)
    private var audioGeneration: ULong? = null
    private val artworkMutex = Mutex()
    private val artworkCache = object : android.util.LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val chatHistory by lazy { ChatHistoryStore.shared(application) }
    private var connectionChatIdentity: String? = null
    private var chatAccount by mutableStateOf<ChatHistoryAccount?>(null)
    private var readingChat: String? = null
    private val sends = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    var login by mutableStateOf(store.lastLogin())
    internal var bookmarkLibrary by mutableStateOf(BookmarkLibrary())
        private set
    val bookmarks: List<Bookmark> get() = bookmarkLibrary.bookmarks
    var active by mutableStateOf(false)
        private set
    internal val hostMessagePreferences = HostMessagePreferences.shared(application)
    internal var hostMessagePrompt by mutableStateOf<HostMessagePrompt?>(null)
        private set
    var snapshot by mutableStateOf<Snapshot?>(null)
        private set
    val chatThreads: Map<String, ChatHistoryThread>
        get() = chatAccount?.let(chatHistory::threads).orEmpty()
    val chatUnreadCount: Int
        get() = chatThreads.values.sumOf { it.unread.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    var poke by mutableStateOf<uniffi.opents_core.ClientPoke?>(null)
        private set
    private val whisperTargetStore by lazy { WhisperTargetStore.shared(application) }
    private val whisperTargets: WhisperTargetSelection
        get() = chatAccount?.let(whisperTargetStore::selection) ?: WhisperTargetSelection.EMPTY
    val whisperChannels: Map<ULong, String> get() = whisperTargets.channels
    val whisperMembers: Map<String, String> get() = whisperTargets.members
    private var whisperAccount: String? = null
    var whispers by mutableStateOf(emptyList<WhisperActivity>())
        private set
    var identityUids by mutableStateOf(emptyList<String>())
        private set
    var defaultIdentityUid by mutableStateOf<String?>(null)
        private set
    var identityAliases by mutableStateOf(emptyMap<String, String>())
        private set
    private var lastError by mutableStateOf<String?>(null)
    internal var errorSequence by mutableIntStateOf(0)
        private set
    var error: String?
        get() = lastError
        set(value) {
            lastError = value
            if (value != null) errorSequence++
        }
    var blockedUids by mutableStateOf(emptySet<String>())
        private set
    var friends by mutableStateOf(emptyMap<String, String>())
        private set
    var whispersBlocked by mutableStateOf(false)
        private set
    var recordingVoice by mutableStateOf(false)
        private set
    var recordingPending by mutableStateOf(false)
        private set
    private var recordingAttempt = 0
    var microphoneMuted by mutableStateOf(false)
        private set
    var outputMuted by mutableStateOf(false)
        private set
    var transmissionMode by mutableStateOf(TransmissionMode.PUSH_TO_TALK)
        private set
    var voiceThreshold by mutableStateOf(DEFAULT_THRESHOLD)
        private set
    private var transmission by mutableStateOf<ActiveTransmission?>(null)
    private var voiceControlsVisible = false
    private var activationAttempted = false
    private var pendingWhisper: ActiveTransmission? = null
    private var accessibleWhisperHold = false
    var whisperHeld by mutableStateOf(false)
        private set
    val transmittingWhisper: Boolean get() = sharingMicrophone && transmission?.targets != null
    var locallySpeaking by mutableStateOf(false)
        private set
    var sharingMicrophone by mutableStateOf(false)
        private set
    var echoCancellation by mutableStateOf(EchoCancellation.IDLE)
        private set
    private var visible = true
    private var selected = true

    init { refreshLocalData() }

    fun newLogin() = Login(nickname = store.preferredNickname())

    internal fun bookmarkLogin(bookmark: Bookmark): Login = bookmark.login.let { saved ->
        if (saved.nickname.isBlank()) saved.copy(nickname = store.preferredNickname()) else saved
    }

    fun refreshLocalData() {
        viewModelScope.launch {
            report {
                withContext(Dispatchers.IO) {
                    val storedBookmarks = store.bookmarkLibrary()
                    val storedBlocks = store.blockedUids()
                    val storedFriends = store.friends()
                    val storedWhisperPreference = store.whispersBlocked()
                    withContext(Dispatchers.Main.immediate) {
                        bookmarkLibrary = storedBookmarks
                        blockedUids = storedBlocks
                        friends = storedFriends
                        whispersBlocked = storedWhisperPreference
                        session?.setBlockedSenders(storedBlocks.toList())
                        session?.setIncomingWhispersBlocked(storedWhisperPreference)
                        audio?.blockSpeakers(storedBlocks)
                    }
                }
                refreshIdentities()
            }
        }
    }

    private suspend fun refreshIdentities() {
        val (entries, defaultUid, aliases) = withContext(Dispatchers.IO) {
            val defaultUid = store.defaultIdentityUid()
            Triple(store.identityUids(), defaultUid, store.identityAliases(defaultUid))
        }
        identityUids = entries
        defaultIdentityUid = defaultUid
        identityAliases = aliases
    }

    fun selectIdentity(uid: String?) {
        login = login.copy(identityUid = uid)
    }

    fun renameIdentity(uid: String, alias: String) {
        viewModelScope.launch {
            report {
                withContext(Dispatchers.IO) { store.setIdentityAlias(uid, alias) }
                refreshIdentities()
            }
        }
    }

    fun importIdentity(source: Uri) {
        viewModelScope.launch {
            report {
                val importedUid = withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    val bytes = resolver.openInputStream(source)?.use { stream ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(4096)
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            check(output.size() + count <= 1024 * 1024) { "Identity file is too large." }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    } ?: error("Identity file is unavailable.")
                    val imported = parseIdentityExport(bytes) ?: error("Invalid TeamSpeak identity file.")
                    store.importIdentity(imported.uid, imported.credential)
                    imported.uid
                }
                refreshIdentities()
                if (importedUid in identityUids) selectIdentity(importedUid)
            }
        }
    }

    fun exportIdentity(destination: Uri, selectedUid: String?) {
        viewModelScope.launch {
            report {
                withContext(Dispatchers.IO) {
                    val bytes = exportIdentityBackup(store.identity(selectedUid)) ?: error("Identity cannot be exported.")
                    val resolver = getApplication<Application>().contentResolver
                    val stream = resolver.openOutputStream(destination) ?: error("Cannot open destination.")
                    stream.use { it.write(bytes) }
                }
            }
        }
    }

    fun artworkKey(icon: UInt): String? = if (icon == 0u) null else snapshot?.serverKey?.let { "$it:icon:$icon" }

    fun avatarKey(member: uniffi.opents_core.RoomMember): String? {
        val uid = member.uid ?: return null
        val revision = member.avatarRevision?.takeIf { it.isNotBlank() } ?: return null
        return snapshot?.serverKey?.let { "$it:avatar:$uid:$revision" }
    }

    suspend fun icon(icon: UInt): Bitmap? = loadArtwork(artworkKey(icon)) { job, path ->
        job.downloadServerIcon(icon, path).error
    }

    suspend fun avatar(member: uniffi.opents_core.RoomMember): Bitmap? {
        val uid = member.uid ?: return null
        return loadArtwork(avatarKey(member), member.avatarRevision) { job, path ->
            job.downloadAvatar(uid, path).error
        }
    }

    private suspend fun loadArtwork(
        key: String?,
        revision: String? = null,
        download: suspend (uniffi.opents_core.ChannelFileJob, String) -> String?,
    ): Bitmap? {
        if (key == null) return null
        return artworkMutex.withLock {
            artworkCache.get(key)?.let { return@withLock it }
            val job = channelFiles(0uL, "") ?: return@withLock null
            val directory = getApplication<Application>().cacheDir
            val target = kotlin.io.path.createTempDirectory(directory.toPath(), "art-").toFile()
            val file = java.io.File(target, "image")
            try {
                if (download(job, file.path) != null) return@withLock null
                val bitmap = withContext(Dispatchers.IO) {
                    if (revision != null) require(artworkRevision(file).equals(revision, ignoreCase = true))
                    fileArtwork(file, 192)
                }
                artworkCache.put(key, bitmap)
                bitmap
            } catch (failure: CancellationException) {
                job.cancel()
                throw failure
            } catch (_: Exception) {
                null
            } finally {
                target.deleteRecursively()
                job.close()
            }
        }
    }

    fun changeAvatar(source: Uri?) {
        val current = session ?: return
        val state = snapshot ?: return
        val job = channelFiles(0uL, "") ?: return
        viewModelScope.launch {
            report {
                val app = getApplication<Application>()
                val prepared = java.io.File.createTempFile("avatar-", ".png", app.cacheDir)
                try {
                    val revision = if (source != null) {
                        val hash = withContext(Dispatchers.IO) {
                            val image = decodeArtwork({ app.contentResolver.openInputStream(source) }, 192)
                            prepared.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                            artworkRevision(prepared)
                        }
                        job.uploadAvatar(prepared.path).error?.let { throw java.io.IOException(it) }
                        hash
                    } else {
                        job.removeAvatar().error?.let { throw java.io.IOException(it) }
                        ""
                    }
                    if (session === current && snapshot?.audioGeneration == state.audioGeneration) {
                        current.setAvatarRevision(revision, state.audioGeneration)?.let { error = operationMessage(OperationIssue.fromTalkPower(it)) }
                    }
                } finally {
                    prepared.delete()
                    job.close()
                }
            }
        }
    }

    fun channelFiles(channel: ULong, password: String): uniffi.opents_core.ChannelFileJob? {
        val state = snapshot ?: return null
        if (state.reconnecting || state.currentChannel == null) return null
        return session?.channelFileJobForGeneration(channel, password, state.audioGeneration)
    }

    internal suspend fun readChannelFileQuota(
        server: String, identity: String, generation: ULong,
    ): uniffi.opents_core.ServerPropertiesResponse? {
        fun isCurrent(): Boolean = snapshot?.let {
            !it.reconnecting && it.currentChannel != null && it.audioGeneration == generation &&
                it.serverKey == server && it.identityUid == identity
        } == true
        val current = session ?: return null
        if (!isCurrent()) return null
        val result = current.readServerProperties(generation)
        return result.takeIf { session === current && isCurrent() }
    }

    suspend fun offlineMessage(action: uniffi.opents_core.OfflineMessageAction): uniffi.opents_core.OfflineMessageResponse {
        val state = snapshot
        val current = session
        if (state == null || current == null || state.reconnecting || state.currentChannel == null) {
            return uniffi.opents_core.OfflineMessageResponse.Failed("Connection unavailable.")
        }
        val result = current.offlineMessage(action, state.audioGeneration)
        return if (session === current && snapshot?.audioGeneration == state.audioGeneration) result
        else uniffi.opents_core.OfflineMessageResponse.Failed("Connection changed.")
    }

    internal fun sendOfflineDraft(
        account: ChatHistoryAccount, generation: ULong, slot: String, expectedRevision: String,
    ): Deferred<OfflineDraftSendResult>? {
        val current = session ?: return null
        val state = snapshot ?: return null
        val scope = viewModelScope
        if (!scope.isActive || state.reconnecting || state.currentChannel == null ||
            state.audioGeneration != generation || state.serverKey != account.server ||
            state.identityUid != account.identity) return null
        val drafts = OfflineDrafts.forAccount(getApplication<Application>(), account)
        val sent = drafts.beginSend(slot, expectedRevision) ?: return null
        return scope.async(start = CoroutineStart.UNDISPATCHED) {
            var response: OfflineMessageResponse? = null
            var removed: Boolean
            try {
                response = current.offlineMessage(
                    OfflineMessageAction.Send(sent.recipient.trim(), sent.subject.trim(), sent.body), generation,
                )
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                // The native request may have reached the server before the exception.
            } finally {
                removed = drafts.finishSend(slot, sent, confirmed = response == OfflineMessageResponse.Confirmed,
                    uncertain = offlineDeliveryUnconfirmed(response))
            }
            OfflineDraftSendResult(response, removed)
        }
    }

    suspend fun listTemporaryPasswords(): uniffi.opents_core.TemporaryServerPasswordResponse {
        val current = session ?: return uniffi.opents_core.TemporaryServerPasswordResponse(emptyList(), "Connection unavailable.")
        val state = snapshot ?: return uniffi.opents_core.TemporaryServerPasswordResponse(emptyList(), "Connection unavailable.")
        return current.listTemporaryServerPasswords(state.audioGeneration)
    }

    suspend fun changeTemporaryPassword(
        password: String,
        description: String = "",
        seconds: UInt? = null,
        channel: ULong = 0uL,
        channelPassword: String = "",
    ): String? {
        val current = session ?: return "Connection unavailable."
        val state = snapshot ?: return "Connection unavailable."
        if (state.reconnecting) return "Connection unavailable."
        return if (seconds == null) current.revokeTemporaryServerPassword(password, state.audioGeneration)
        else current.createTemporaryServerPassword(
            password, description, seconds, channel, channelPassword, state.audioGeneration,
        )
    }

    fun recordings(): List<java.io.File> = recordingDirectory().listFiles()
        ?.filter { it.isFile && it.extension == "wav" }?.sortedByDescending { it.lastModified() }.orEmpty()

    private fun recordingDirectory() = java.io.File(getApplication<Application>().filesDir, "recordings")

    fun startRecording() {
        val current = session ?: return
        val state = snapshot ?: return
        val channel = state.currentChannel ?: return
        if (state.reconnecting || outputMuted || !visible || recordingPending || recordingVoice || calibrating) return
        val output = audio?.takeIf { it.canRecord } ?: return
        val directory = recordingDirectory()
        if (!directory.isDirectory && !directory.mkdirs()) {
            error = "Cannot create the recording directory."
            return
        }
        val file = java.io.File(directory, "OpenTS-${System.currentTimeMillis()}-${UUID.randomUUID()}.wav")
        val attempt = ++recordingAttempt
        recordingPending = true
        viewModelScope.launch {
            try {
                report {
                    val failure = current.changeTalkPower(uniffi.opents_core.TalkPowerChange.Recording(true),
                        channel, state.audioGeneration)
                    if (session !== current || snapshot?.audioGeneration != state.audioGeneration) return@report
                    if (failure != null) {
                        error = operationMessage(OperationIssue.fromRecordingStatus(failure))
                    } else if (attempt == recordingAttempt && audio === output && visible && output.canRecord) {
                        output.setRecorder(WavRecording(file, viewModelScope) { failureMessage ->
                            viewModelScope.launch reportFailure@{
                                if (session !== current || snapshot?.audioGeneration != state.audioGeneration ||
                                    audio !== output) return@reportFailure
                                if (attempt == recordingAttempt && recordingVoice) {
                                    error = failureMessage
                                    stopRecording()
                                } else if (recordingAttempt == attempt + 1 && !recordingPending) {
                                    error = failureMessage
                                }
                            }
                        })
                        recordingVoice = true
                    } else {
                        current.changeTalkPower(uniffi.opents_core.TalkPowerChange.Recording(false),
                            channel, state.audioGeneration)
                    }
                }
            } finally {
                if (session === current) recordingPending = false
            }
        }
    }

    fun stopRecording() {
        if (!recordingVoice && !recordingPending) return
        recordingAttempt++
        if (!recordingVoice) return
        recordingPending = false
        audio?.setRecorder(null)
        recordingVoice = false
        val channel = snapshot?.currentChannel ?: return
        command { current, generation ->
            current.changeTalkPower(uniffi.opents_core.TalkPowerChange.Recording(false), channel, generation)
                ?.let(OperationIssue::fromRecordingStatus)
        }
    }

    fun requestTalkPower(reason: String?) {
        val channel = snapshot?.currentChannel ?: return
        command { current, generation ->
            current.changeTalkPower(uniffi.opents_core.TalkPowerChange.Request(reason), channel, generation)?.let(OperationIssue::fromTalkPower)
        }
    }

    internal fun memberGroupTarget(member: RoomMember, verifyLive: Boolean = true): MemberGroupTarget? {
        val current = session ?: return null
        val state = snapshot ?: return null
        val uid = member.uid?.takeUnless(String::isBlank) ?: return null
        if (!visible || state.reconnecting || member.databaseId == 0uL) return null
        val room = state.rooms.firstOrNull { room -> room.memberDetails.any {
            it.clientId == member.clientId && it.databaseId == member.databaseId && it.uid == uid
        } } ?: return null
        return MemberGroupTarget(current, state.audioGeneration, state.identityUid, room.id, member.clientId,
            member.databaseId, uid).takeIf { !verifyLive || liveGroupMember(it) != null }
    }

    internal fun liveGroupMember(target: MemberGroupTarget): RoomMember? {
        if (!visible || session !== target.session || target.memberIn(snapshot) == null) return null
        return target.memberIn(target.session.snapshot())
    }

    internal data class MemberGroupContext(
        val target: MemberGroupTarget,
        val actorRoom: ULong,
        val actorGroups: List<ULong>,
        val targetGroups: List<ULong>,
        val channelCatalog: List<ULong>,
    )

    private val memberGroupAccess = MemberGroupAccessCache<MemberGroupContext>(
        viewModelScope, SystemClock::elapsedRealtime,
    )

    internal fun memberGroupContext(member: RoomMember): MemberGroupContext? =
        memberGroupTarget(member, verifyLive = false)?.let { memberGroupContext(it, snapshot) }

    private fun memberGroupContext(target: MemberGroupTarget, state: Snapshot?): MemberGroupContext? {
        if (session !== target.session) return null
        val current = state ?: return null
        val member = target.memberIn(current) ?: return null
        val actorRoom = current.currentChannel ?: return null
        val actor = current.rooms.firstOrNull { it.id == actorRoom }?.memberDetails?.firstOrNull { it.isSelf } ?: return null
        fun groups(client: RoomMember): List<ULong> =
            listOf(client.clientId.toULong(), client.databaseId, client.channelGroup?.id ?: 0uL,
                client.inheritedChannelGroupFrom ?: 0uL) + client.serverGroups.map { it.id }.sorted()
        return MemberGroupContext(target, actorRoom, groups(actor), groups(member), current.channelGroups.map { it.id }.sorted())
    }

    internal fun knownMemberGroupAccess(context: MemberGroupContext?): MemberGroupAccess? =
        context?.let(memberGroupAccess::access)

    internal suspend fun refreshMemberGroupAccess(context: MemberGroupContext) {
        memberGroupAccess.refresh(context) {
            memberPermissionMutex.withLock {
                fun isCurrent() = session === context.target.session &&
                    memberGroupContext(context.target, context.target.session.snapshot()) == context &&
                    liveGroupMember(context.target) != null
                if (!isCurrent()) return@withLock null
                val server = readMemberGroupOptions(GroupKind.SERVER, context.target).isNotEmpty()
                val channel = readMemberGroupOptions(GroupKind.CHANNEL, context.target).isNotEmpty()
                if (isCurrent()) MemberGroupAccess(server, channel) else null
            }
        }
    }

    private val memberPermissionMutex = Mutex()

    internal suspend fun memberGroupAssignmentOptions(kind: GroupKind, target: MemberGroupTarget): List<ListedGroup> =
        memberPermissionMutex.withLock { readMemberGroupOptions(kind, target) }

    private suspend fun readMemberGroupOptions(kind: GroupKind, target: MemberGroupTarget): List<ListedGroup> {
        if (liveGroupMember(target) == null) return emptyList()
        val options = target.session.memberGroupAssignmentOptions(
            kind, target.clientId, target.databaseId, target.roomId, target.generation,
        )
        return if (liveGroupMember(target) != null) options else emptyList()
    }

    internal suspend fun changeMemberGroup(
        kind: GroupKind, target: MemberGroupTarget, change: MemberGroupChange,
    ): MemberGroupResult? = memberPermissionMutex.withLock {
        val options = readMemberGroupOptions(kind, target)
        val refreshed = liveGroupMember(target) ?: return@withLock null
        val issue = when {
            !change.unchanged(refreshed) -> OperationIssue(R.string.member_group_selection_changed)
            options.none { it.id == change.group.id } -> OperationIssue(R.string.operation_permission_denied)
            else -> change.send(target)?.let(::coreOperationIssue)
        }
        if (liveGroupMember(target) == null) null else MemberGroupResult(options, issue)
    }

    internal suspend fun canChangePrioritySpeaker(member: RoomMember, channel: ULong, generation: ULong): Boolean =
        memberPermissionMutex.withLock {
            val current = session ?: return@withLock false
            fun targetIsCurrent(): Boolean {
                val state = snapshot ?: return false
                return session === current && !state.reconnecting && state.currentChannel == channel &&
                    state.audioGeneration == generation && state.rooms.firstOrNull { it.id == channel }
                        ?.memberDetails?.any {
                            it.clientId == member.clientId && it.databaseId == member.databaseId && it.uid == member.uid
                        } == true
            }
            targetIsCurrent() &&
                current.canChangePrioritySpeaker(member.clientId, member.databaseId, channel, generation) &&
                targetIsCurrent()
        }

    fun changeMemberTalkPower(member: RoomMember, priority: Boolean, enabled: Boolean) {
        val uid = member.uid ?: return
        val channel = snapshot?.currentChannel ?: return
        val change = if (priority) {
            uniffi.opents_core.TalkPowerChange.PrioritySpeaker(member.clientId, member.databaseId, uid, enabled)
        } else {
            uniffi.opents_core.TalkPowerChange.Member(member.clientId, member.databaseId, uid, enabled)
        }
        command { current, generation ->
            if (priority && !canChangePrioritySpeaker(member, channel, generation)) return@command null
            current.changeTalkPower(change, channel, generation)?.let(OperationIssue::fromTalkPower)
        }
    }

    fun submitComplaint(member: uniffi.opents_core.RoomMember, reason: String) {
        command { current, generation ->
            current.complainAboutMember(member.clientId, member.databaseId, reason, generation)?.let(::coreOperationIssue)
        }
    }

    fun setSubscription(room: uniffi.opents_core.Room, subtree: Boolean) {
        command { session, generation ->
            session.changeChannelSubscription(room.id, subtree, !room.subscribed, generation)?.let(OperationIssue::fromSubscription)
        }
    }

    fun sendPoke(clientId: UShort, uid: String, message: String) {
        command { session, generation -> session.sendPoke(clientId, uid, message, generation)?.let(::coreOperationIssue) }
    }

    fun updateNickname(nickname: String) {
        command { session, generation -> session.changeNickname(nickname, generation)?.let(::coreOperationIssue) }
    }

    internal fun lastAwayReason(target: AwayTarget): String = awayPreferences.reason(target.server)

    internal fun saveAwayDefaultReason(target: AwayTarget, reason: String): Boolean {
        if (target != awayTarget || updatingAway) return false
        awayPreferences.setReason(target.server, reason)
        return true
    }

    internal fun updateAway(target: AwayTarget, reason: String?, skipFuturePrompt: Boolean = false) {
        val current = session ?: return
        if (target != awayTarget || updatingAway) return
        val isAway = snapshot?.selfMember()?.awayMessage != null
        if ((reason != null) == isAway) return
        val skipPromptRevision = awayPreferences.promptRevision.takeIf { skipFuturePrompt }
        pendingAway = target
        viewModelScope.launch {
            try {
                report {
                    val failure = current.setAway(reason, target.generation)
                    if (failure != null) {
                        if (target == awayTarget) error = operationMessage(coreOperationIssue(failure))
                    } else {
                        if (reason != null) awayPreferences.recordConfirmedAway(target.server, reason, skipPromptRevision)
                        // The confirmed snapshot can arrive in the poll after the command reply.
                        withTimeoutOrNull(2_000) {
                            snapshotFlow { awayTarget != target || (snapshot?.selfMember()?.awayMessage != null) != isAway }
                                .first { it }
                        }
                    }
                }
            } finally {
                if (pendingAway == target) pendingAway = null
            }
        }
    }

    fun toggleWhispersBlocked() {
        whispersBlocked = !whispersBlocked
        store.saveWhispersBlocked(whispersBlocked)
        session?.setIncomingWhispersBlocked(whispersBlocked)
    }

    fun toggleFriend(uid: String, name: String) {
        friends = if (uid in friends) friends - uid else friends + (uid to name)
        store.saveFriends(friends)
    }

    fun toggleBlocked(uid: String) {
        blockedUids = if (uid in blockedUids) blockedUids - uid else blockedUids + uid
        store.saveBlockedUids(blockedUids)
        session?.setBlockedSenders(blockedUids.toList())
        audio?.blockSpeakers(blockedUids)
    }

    fun diagnostics() = audio?.diagnostics()
    internal fun voiceRoutes() = audio?.routes() ?: VoiceRoutes(null, null)
    fun connectionQuality() = audio?.connectionQuality()
    fun spatialPosition(memberId: ULong) = audio?.spatialPosition(memberId)
    fun setSpatialPosition(memberId: ULong, position: uniffi.opents_core.SpeakerSpatialPosition?) {
        audio?.setSpatialPosition(memberId, position)
    }

    fun requestMemberDetails(member: uniffi.opents_core.RoomMember, generation: ULong) {
        if (member.databaseId != 0uL && snapshot?.audioGeneration == generation && snapshot?.reconnecting == false) {
            session?.requestMemberDetails(member.clientId, member.databaseId, generation)
        }
    }

    internal fun memberQuality(
        member: RoomMember,
        generation: ULong,
        roomId: ULong? = null,
    ): ConnectionQuality? {
        val state = snapshot ?: return null
        if (state.reconnecting || state.currentChannel == null || state.audioGeneration != generation ||
            audioGeneration != generation) return null
        val latest = state.rooms.asSequence().filter { roomId == null || it.id == roomId }
            .flatMap { it.memberDetails.asSequence() }.firstOrNull {
                it.clientId == member.clientId && it.databaseId == member.databaseId && it.uid == member.uid
            } ?: return null
        return audio?.memberQuality(latest)
    }
    fun isSpeaking(member: uniffi.opents_core.RoomMember) = audio?.speaking(member) == true
    fun speakerMix(member: uniffi.opents_core.RoomMember) = audio?.speakerMix(member)
    fun setSpeakerMix(member: uniffi.opents_core.RoomMember, mix: uniffi.opents_core.SpeakerMix) {
        audio?.setSpeakerMix(member, mix)
    }

    private fun coreOperationIssue(message: String) = OperationIssue.fromCore(message, R.string.operation_failed)

    private fun operationMessage(issue: OperationIssue) = issue.message(getApplication<Application>())

    private fun command(action: suspend (Session, ULong) -> OperationIssue?) {
        val current = session ?: return
        val state = snapshot ?: return
        if (state.reconnecting || state.currentChannel == null) return
        viewModelScope.launch {
            report {
                val failure = action(current, state.audioGeneration)
                if (failure != null && session === current && snapshot?.audioGeneration == state.audioGeneration) {
                    error = operationMessage(failure)
                }
            }
        }
    }

    internal fun duplicateBookmark(id: String) {
        val context = getApplication<Application>()
        updateBookmarks { library ->
            library.duplicateBookmark(id) { name -> context.getString(R.string.bookmark_copy_name, name) }
        }
    }

    internal fun updateBookmarks(edit: (BookmarkLibrary) -> BookmarkLibrary) {
        viewModelScope.launch {
            report {
                bookmarkLibrary = withContext(Dispatchers.IO) { store.updateBookmarks(edit) }
            }
        }
    }

    var showConnectionForm by mutableStateOf(false)
    internal var connectionFailure by mutableStateOf<ConnectionFailure?>(null)
        private set

    internal var connectionFailureCode by mutableStateOf<String?>(null)
        private set
    internal var connectionFailureMessage by mutableStateOf<String?>(null)
        private set

    private class ConnectionAttempt(val login: Login, val privilegeKey: String)

    private var attemptedConnection: ConnectionAttempt? = null
    internal val connectingAddress: String get() = attemptedConnection?.login?.address.orEmpty()
        .substringBefore('?').substringBefore('#').substringAfter("://").substringBefore('/').substringAfterLast('@')

    internal fun cancelConnectionFailure() {
        if (active) return
        connectionFailure = null
        connectionFailureCode = null
        connectionFailureMessage = null
        attemptedConnection = null
        privilegeKey = ""
        privilegeKeyServer = null
    }

    internal fun editFailedConnection() {
        val failed = attemptedConnection ?: return
        cancelConnectionFailure()
        login = failed.login
        privilegeKey = failed.privilegeKey
        privilegeKeyServer = failed.login.address.trim()
        showConnectionForm = true
    }

    internal fun retryConnection() {
        if (active || connectionFailure?.canRetry != true) return
        val failed = attemptedConnection ?: return
        startConnection(failed)
    }

    fun receiveInvite(link: String) {
        cancelConnectionFailure()
        showConnectionForm = true
        val parsed = parseServerInvite(link)
        if (parsed == null) error = getApplication<Application>().getString(R.string.invalid_invite)
        else applyInvite(parsed)
    }

    private fun applyInvite(invite: ServerInvite) {
        error = null
        login = invite.login.copy(
            nickname = invite.login.nickname.ifBlank { login.nickname.ifBlank { store.preferredNickname() } },
            identityUid = login.identityUid,
        )
        privilegeKey = invite.privilegeKey.orEmpty()
        privilegeKeyServer = invite.login.address
    }

    fun redeemPrivilegeKey(key: String) {
        command { current, generation ->
            val failure = current.redeemPrivilegeKey(key.trim(), generation)
            if (failure == null && session === current) privilegeKey = ""
            failure?.let(::coreOperationIssue)
        }
    }

    internal fun currentConnectionBookmark(): Bookmark? {
        val state = snapshot ?: return null
        val connection = attemptedConnection?.login ?: return null
        val uid = connectionChatIdentity?.takeIf { it.isNotBlank() } ?: return null
        if (!active || state.reconnecting || state.currentChannel == null || state.error != null) return null
        val nickname = state.rooms.firstOrNull { it.id == state.currentChannel }
            ?.memberDetails?.firstOrNull { it.isSelf }?.name?.takeIf(String::isNotBlank)
            ?: connection.nickname
        return currentServerBookmark(state.server, connection.copy(nickname = nickname), uid)
    }

    private var connectionDraft = false

    internal fun beginConnectionDraft() {
        connectionDraft = true
        login = newLogin()
    }

    internal fun promoteConnectionDraft() {
        connectionDraft = false
        refreshAudio()
    }

    fun connect() {
        if (active) return
        val entered = login
        if (entered.address.trim().startsWith("ts3server://", true) || entered.address.trim().startsWith("tsserver://", true)) {
            val parsed = parseServerInvite(entered.address)
            if (parsed == null) {
                clientDiagnostics.begin().fail()
                showConnectionForm = false
                attemptedConnection = ConnectionAttempt(entered, "")
                connectionFailure = ConnectionFailure.INVALID_INVITE
                return
            }
            applyInvite(parsed)
        }
        if (login.address.isBlank() || login.nickname.isBlank()) return
        val request = ConnectionAttempt(login, privilegeKey.takeIf { login.address.trim() == privilegeKeyServer }.orEmpty())
        startConnection(request)
    }

    private fun startConnection(request: ConnectionAttempt) {
        microphoneTest.stop()
        cancelCalibration()
        val connection = request.login
        login = connection
        privilegeKey = request.privilegeKey
        privilegeKeyServer = connection.address.trim()
        showConnectionForm = false
        attemptedConnection = request
        connectionFailure = null
        connectionFailureCode = null
        connectionFailureMessage = null
        val attempt = ++connectionAttempt
        val diagnostic = clientDiagnostics.begin()
        connectionDiagnostic = diagnostic
        active = true
        error = null
        artworkCache.evictAll()
        whispers = emptyList()
        whisperAccount = null
        polling = viewModelScope.launch {
            var established = false
            try {
                microphoneTest.awaitStopped()
                calibrationJob?.join()
                val identity = try {
                    withContext(Dispatchers.IO) { store.identity(connection.identityUid) }
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) {
                    diagnostic.identityUnavailable()
                    connectionFailure = ConnectionFailure.IDENTITY_UNAVAILABLE
                    return@launch
                }
                val address = connection.address.trim()
                if (isMissingServerNickname(address)) {
                    diagnostic.fail()
                    connectionFailure = ConnectionFailure.NICKNAME_NOT_FOUND
                    return@launch
                }
                val resolved = androidServerAddress(address)
                val connected = Session.withBlockedSenders(
                    resolved, connection.nickname.trim(), identity, BuildConfig.VERSION_NAME,
                    LoginOptions(connection.password, connection.channel, connection.channelPassword), blockedUids.toList(),
                )
                sessionDisconnects.track(connected)
                session = connected
                connectionChatIdentity = storedIdentityUid(identity)
                connected.setIncomingWhispersBlocked(whispersBlocked)
                val initialDeadline = SystemClock.elapsedRealtime() + 35_000
                var lastReady: Snapshot? = null
                while (true) {
                    val state = connected.snapshot()
                    snapshot = visibleSnapshot(lastReady, state)
                    memberGroupAccess.retain { memberGroupContext(it.target, state) == it }
                    if (!state.reconnecting && state.currentChannel != null) {
                        val account = state.connectedChatAccount()
                        if (account != chatAccount) {
                            endTalk()
                            readingChat = null
                            if (account != null) {
                                chatHistory.open(account)
                                whisperTargetStore.open(account)
                            }
                            chatAccount = account
                        }
                    }
                    if ((recordingVoice || recordingPending) && !state.reconnecting &&
                        lastReady?.currentChannel != state.currentChannel) {
                        stopRecording()
                    }
                    if (state.reconnecting || state.error != null) {
                        updateChannelCues(null)
                    } else if (state.server.isNotEmpty()) {
                        state.currentChannel?.let { channel ->
                            updateChannelCues(ChannelPresence(channel, state.peerIds.toSet()))
                        }
                    }
                    if (!state.reconnecting && state.currentChannel != null) lastReady = state
                    if (state.reconnecting || hostMessagePrompt?.generation?.let { it != state.audioGeneration } == true) {
                        hostMessagePrompt = null
                    }
                    val hostMessageServer = state.serverKey
                    if (!state.reconnecting && state.currentChannel != null && hostMessageServer != null) {
                        connected.takeHostMessage(state.audioGeneration)?.let { message ->
                            val prompt = HostMessagePrompt(state.server, hostMessageServer, message, state.audioGeneration)
                            if (prompt !in hostMessagePreferences) hostMessagePrompt = prompt
                        }
                    }
                    val coreError = state.error
                    if (coreError != null && !state.reconnecting) {
                        diagnostic.fail()
                        val failure = ConnectionFailure.fromCore(coreError, connection.nickname)
                        if (failure == ConnectionFailure.HOST_MESSAGE) {
                            connectionFailure = failure
                            connectionFailureMessage = coreError.substringAfter('\n', "").takeIf { it.isNotBlank() }
                        } else if (established) error = coreError
                        else {
                            connectionFailure = failure
                            connectionFailureCode = coreError.removePrefix("Server refused connection: ").takeIf {
                                failure == ConnectionFailure.SERVER_REFUSED && it.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,80}"))
                            }
                        }
                        break
                    }
                    if (!established && state.currentChannel == null &&
                        SystemClock.elapsedRealtime() >= initialDeadline) {
                        diagnostic.fail()
                        connectionFailure = ConnectionFailure.TIMEOUT
                        break
                    }
                    diagnostic.observe(state.reconnecting, state.currentChannel != null, state.audioGeneration)
                    if (state.reconnecting || state.currentChannel == null) {
                        if (state.reconnecting) cancelCalibration()
                        releaseAudio()
                    } else if (audioGeneration != state.audioGeneration) {
                        if (!established) {
                            established = true
                            report { store.rememberLogin(connection) }
                            showConnectionForm = false
                        }
                        val server = state.serverKey ?: "address:${connection.address.trim()}"
                        if (server != captureServer) {
                            captureServer = server
                            restoreCaptureSettings(server)
                        }
                        val account = state.serverKey?.let { "$it:${state.identityUid}" }
                        if (account != null && account != whisperAccount) {
                            whisperAccount = account
                            whispers = runCatching { store.whisperHistory(account) }.getOrDefault(emptyList())
                        }
                        releaseAudio()
                        audio = AndroidVoice(audioDevice, connected.audio(), viewModelScope, { echoCancellation = it }, ::stopRecording)
                        audio?.blockSpeakers(blockedUids)
                        audioGeneration = state.audioGeneration
                        refreshAudio()
                    }
                    val incoming = connected.takeChat()
                    receiveChat(incoming)
                    val pokes = connected.takePokes(state.audioGeneration)
                    if (visible) pokes.lastOrNull()?.let { poke = it }
                    else for (event in pokes) {
                        alerts.post(NotificationEvent(
                            NotificationKind.POKE, notificationConnection, state.server,
                            getApplication<Application>().getString(R.string.mention_poke, event.sender), event.message,
                        ))
                    }
                    refreshMicrophoneAccess()
                    sharingMicrophone = audio?.isRecording == true
                    if (sharingMicrophone && transmission?.stillAvailable(state, whisperChannels.keys, whisperMembers.keys) != true) {
                        // A recipient leaving stops audio; only releasing the whisper control opens public VAD again.
                        endTalk(keepWhisperHold = whisperHeld && transmission?.targets != null)
                    }
                    locallySpeaking = sharingMicrophone && audio?.locallySpeaking == true
                    updateAutomaticCapture(state)
                    val events = audio?.whisperEvents().orEmpty()
                    if (events.isNotEmpty()) {
                        val account = whisperAccount
                        whispers = if (account == null) (whispers + events).takeLast(100)
                            else store.appendWhisperHistory(account, events)
                    }
                    if (!visible) for (event in events.filterNot { it.outgoing }) {
                        val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(event.timestampMs.toLong()))
                        val detail = listOf(event.members.joinToString(), event.channels.joinToString(), date)
                            .filter { it.isNotBlank() }.joinToString("\n")
                        alerts.post(NotificationEvent(
                            NotificationKind.WHISPER, notificationConnection, state.server,
                            getApplication<Application>().getString(R.string.received_whisper), detail,
                        ))
                    }
                    delay(160)
                }
            } catch (failure: CancellationException) {
                diagnostic.disconnect()
                throw failure
            } catch (failure: Exception) {
                diagnostic.fail()
                if (established) error = failure.localizedMessage ?:
                    getApplication<Application>().getString(R.string.connection_session_error)
                else connectionFailure = ConnectionFailure.fromCore(failure.localizedMessage.orEmpty(), connection.nickname)
            } finally {
                if (attempt == connectionAttempt) {
                    connectionDiagnostic = null
                    release()
                }
            }
        }
    }

    internal fun acknowledgeHostMessage(prompt: HostMessagePrompt, ignore: Boolean) {
        val current = snapshot ?: return
        if (hostMessagePrompt != prompt || current.reconnecting || current.audioGeneration != prompt.generation ||
            current.serverKey != prompt.serverKey) return
        if (ignore) hostMessagePreferences.ignore(prompt)
        hostMessagePrompt = null
    }

    fun dismissPoke() { poke = null }

    fun disconnect() {
        connectionDiagnostic?.disconnect()
        connectionDiagnostic = null
        connectionAttempt++
        polling?.cancel()
        release()
        cancelConnectionFailure()
    }

    private fun release() {
        notificationConnection = UUID.randomUUID().toString()
        cancelCalibration()
        updateChannelCues(null)
        captureServer = null
        releaseAudio()
        val current = session
        session = null
        memberGroupAccess.retain { false }
        current?.let {
            try {
                receiveChat(current.takeChat())
            } finally {
                sessionDisconnects.release(current)
            }
        }
        chatAccount = null
        connectionChatIdentity = null
        readingChat = null
        sends.clear()
        recordingPending = false
        snapshot = null
        hostMessagePrompt = null
        poke = null
        sharingMicrophone = false
        active = false
    }

    private fun releaseAudio() {
        endTalk()
        if (recordingVoice || recordingPending) stopRecording()
        audio?.close()
        audio = null
        audioGeneration = null
    }

    fun isSending(scope: ChatScope?): Boolean = scope != null && sends[scope.draftKey()] == true

    fun draftsFor(scope: ChatScope?): String = scope?.let { chatThreads[it.draftKey()]?.draft }.orEmpty()

    fun editDraft(scope: ChatScope?, text: String) {
        val account = chatAccount ?: return
        if (scope == null) return
        chatHistory.editDraft(account, scope.draftKey(), text, chatScopeName(scope))
    }

    fun nameChat(key: String, name: String) {
        val account = chatAccount ?: return
        chatHistory.name(account, key, name)
    }

    fun enterChat(key: String) {
        readingChat = key
        markChatRead()
    }

    fun leaveChat(key: String) {
        if (readingChat == key) readingChat = null
    }

    private fun markChatRead() {
        val account = chatAccount ?: return
        val key = readingChat ?: return
        if (visible) chatHistory.markRead(account, key)
    }

    private fun receiveChat(lines: List<ChatLine>) {
        if (lines.isEmpty()) return
        val identity = connectionChatIdentity ?: return
        for ((server, batch) in lines.groupBy { it.serverKey }) {
            if (server.isEmpty()) continue
            val account = ChatHistoryAccount(server, identity)
            val selected = account == chatAccount
            val names = if (selected) buildMap {
                for (line in batch) {
                    if (line.scope is ChatScope.Channel || line.outgoing) {
                        chatScopeName(line.scope)?.let { put(line.scope.draftKey(), it) }
                    }
                }
            } else emptyMap()
            val messages = chatHistory.receive(account, batch, readingChat.takeIf { selected && visible }, names)
            if (!visible && selected) for ((line, message) in batch.zip(messages)) {
                if (line.outgoing || (line.scope as? ChatScope.Direct)?.uid?.let(blockedUids::contains) == true) continue
                alerts.post(NotificationEvent(
                    NotificationKind.CHAT, notificationConnection, snapshot?.server.orEmpty(),
                    line.sender, line.text, line.scope.draftKey(), message.id,
                ))
            }
        }
    }

    private fun chatScopeName(scope: ChatScope): String? = when (scope) {
        ChatScope.Server -> null
        is ChatScope.Channel -> snapshot?.rooms?.firstOrNull { it.id == scope.id }?.name
        is ChatScope.Direct -> snapshot?.rooms?.asSequence()?.flatMap { it.memberDetails.asSequence() }
            ?.firstOrNull { it.uid == scope.uid && !it.isSelf }?.name
    }

    private fun updateChannelCues(presence: ChannelPresence?) {
        val changes = cues.update(presence)
        if (selected && !outputMuted) changes.forEach { cue -> sounds.play(cue) { selected && !outputMuted } }
    }

    fun setVisible(isVisible: Boolean, selected: Boolean = isVisible) {
        if (isVisible && !visible) captureServer?.let(::restoreCaptureSettings)
        visible = isVisible
        this.selected = selected
        if (isVisible) markChatRead()
        refreshMicrophoneAccess()
        if (!isVisible) {
            microphoneTest.stop()
            cancelCalibration()
            whisperHeld = false
            endTalk()
            stopRecording()
        }
    }

    private fun refreshAudio() {
        audio?.muteInput(microphoneMuted)
        audio?.playback(!connectionDraft, outputMuted)
        refreshMicrophoneAccess()
    }

    private fun refreshMicrophoneAccess() {
        val input = audio ?: return
        val available = visible && !connectionDraft &&
            getApplication<Application>().checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED && audioDevice.microphoneAvailable()
        if (input.setInputAccess(available)) activationAttempted = false
    }

    val microphoneAvailable get() = audio?.microphoneAvailable == true

    fun toggleMicrophoneMute() {
        microphoneMuted = !microphoneMuted
        if (microphoneMuted) endTalk()
        audio?.muteInput(microphoneMuted)
    }

    val playbackEnabled get() = audio?.outputEnabled == true

    val speakerRequested get() = audioDevice.speakerRequested

    fun toggleSpeakerRoute() {
        if (audio == null) return
        if (!audioDevice.requestSpeaker(!speakerRequested)) {
            error = getApplication<Application>().getString(R.string.speaker_route_failed)
        }
    }

    fun toggleOutput() {
        if (!outputMuted) {
            endTalk()
            stopRecording()
        }
        outputMuted = !outputMuted
        refreshAudio()
    }

    private fun restoreCaptureSettings(server: String) {
        transmissionMode = capturePreferences.mode(server)
        voiceThreshold = capturePreferences.threshold(server)
    }

    fun changeTransmissionMode(mode: TransmissionMode) {
        if (transmissionMode == mode || calibrating) return
        endTalk()
        transmissionMode = mode
        captureServer?.let { capturePreferences.mode(it, mode) }
        calibrationFailed = false
    }

    fun changeVoiceThreshold(db: Float) {
        val value = db.validThreshold()
        if (voiceThreshold != value) {
            audio?.changeThreshold(value)
            voiceThreshold = value
            captureServer?.let { capturePreferences.threshold(it, value) }
        }
    }

    fun startCalibration() {
        val server = captureServer ?: return
        if (!canCalibrate || calibrationJob?.isCompleted == false) return
        endTalk()
        calibrating = true
        calibrationFailed = false
        calibrationJob = viewModelScope.launch {
            try {
                microphoneTest.awaitStopped()
                audio?.awaitCaptureStopped()
                val levels = mutableListOf<Float>()
                audioDevice.communication.capture {
                    withContext(Dispatchers.IO) {
                        withTimeoutOrNull(3_000) {
                            captureCommunicationAudio({ echoCancellation = it }) { samples ->
                                val level = levelDbfs(rms(samples))
                                if (levels.size < 150) {
                                    levels.add(level)
                                    if (levels.size % 4 == 0) viewModelScope.launch {
                                        if (calibrating) captureLevel = level
                                    }
                                }
                            }
                        }
                    }
                }
                if (captureServer != server) return@launch
                val threshold = calibratedThreshold(levels)
                calibrationFailed = threshold == null
                if (threshold != null) changeVoiceThreshold(threshold)
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                calibrationFailed = true
            } finally {
                calibrating = false
                captureLevel = -100f
                echoCancellation = EchoCancellation.IDLE
            }
        }
    }

    fun cancelCalibration() {
        calibrationJob?.cancel()
    }

    fun toggleWhisperTarget(expected: Snapshot, channel: ULong?, memberUid: String?) {
        val state = currentWhisperTargetSnapshot(expected) ?: return
        val account = state.connectedChatAccount() ?: return
        val selected = whisperTargetStore.selection(account)
        val updated = if (channel != null) {
            val room = state.rooms.firstOrNull { it.id == channel } ?: return
            selected.toggleChannel(room.id, room.name)
        } else {
            val member = state.rooms.asSequence().flatMap { it.memberDetails.asSequence() }
                .firstOrNull { it.uid == memberUid && !it.isSelf } ?: return
            selected.toggleMember(memberUid ?: return, member.name)
        }
        if (updated != selected) {
            endTalk()
            whisperTargetStore.update(account) { updated }
        }
    }

    fun clearWhisperHistory() {
        whispers = emptyList()
        whisperAccount?.let { store.saveWhisperHistory(it, emptyList()) }
    }

    fun removeWhisperTarget(expected: Snapshot, channel: ULong?, memberUid: String?) {
        val account = currentWhisperTargetSnapshot(expected)?.connectedChatAccount() ?: return
        val selected = whisperTargetStore.selection(account)
        val updated = when {
            channel != null -> selected.removeChannel(channel)
            memberUid != null -> selected.removeMember(memberUid)
            else -> return
        }
        if (updated == selected) return
        endTalk()
        whisperTargetStore.update(account) { updated }
    }

    fun clearWhisperTargets(expected: Snapshot) {
        val account = currentWhisperTargetSnapshot(expected)?.connectedChatAccount() ?: return
        endTalk()
        whisperTargetStore.update(account) { WhisperTargetSelection.EMPTY }
    }

    private fun currentWhisperTargetSnapshot(expected: Snapshot): Snapshot? {
        val account = expected.connectedChatAccount() ?: return null
        if (!visible || account != chatAccount) return null
        val current = session?.snapshot() ?: return null
        return current.takeIf {
            it.audioGeneration == expected.audioGeneration && it.connectedChatAccount() == account
        }
    }

    fun activeWhisperTargets(state: Snapshot): uniffi.opents_core.WhisperTargets? {
        val account = state.connectedChatAccount() ?: return null
        if (account != chatAccount) return null
        return whisperTargetStore.selection(account).active(state)
    }

    fun setVoiceControlsVisible(shown: Boolean) {
        voiceControlsVisible = shown
        if (!shown) {
            whisperHeld = false
            endTalk()
        }
    }

    val voiceErrorLabel get() = audio?.errorLabel
    val captureFailed get() = audio?.captureFailed == true

    fun retryVoiceActivation() { activationAttempted = false }

    fun beginWhisperHold(accessible: Boolean = false): Boolean {
        if (!visible || whisperHeld || (sharingMicrophone && transmissionMode != TransmissionMode.VOICE_ACTIVATION)) return false
        val state = session?.snapshot() ?: return false
        val channel = state.currentChannel ?: return false
        val request = activeWhisperTargets(state)?.let { ActiveTransmission(channel, state.audioGeneration, it) }
            ?.takeIf { it.stillAvailable(state, whisperChannels.keys, whisperMembers.keys) }
        // A physical press still silences channel VAD if the last recipient just went offline.
        if (request == null && (accessible || transmissionMode != TransmissionMode.VOICE_ACTIVATION)) return false
        endTalk()
        whisperHeld = true
        accessibleWhisperHold = accessible
        pendingWhisper = request
        updateAutomaticCapture(state)
        return true
    }

    fun endWhisperHold() {
        if (!whisperHeld) return
        whisperHeld = false
        endTalk()
    }

    private fun updateAutomaticCapture(state: Snapshot) {
        val input = audio ?: return
        if (!visible || !voiceControlsVisible || calibrating || microphoneMuted || outputMuted ||
            state.reconnecting || state.audioGeneration != audioGeneration || !input.canCapture) return
        if (whisperHeld) {
            val request = pendingWhisper ?: return
            if (!request.stillAvailable(state, whisperChannels.keys, whisperMembers.keys)) {
                pendingWhisper = null
            } else if (input.captureIdle) {
                pendingWhisper = null
                startTransmission(request)
            }
            return
        }
        if (transmissionMode != TransmissionMode.VOICE_ACTIVATION || activationAttempted ||
            sharingMicrophone || !input.captureIdle ||
            state.rooms.firstOrNull { it.id == state.currentChannel }?.mayTransmit() != true) return
        if (getApplication<Application>().checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            activationAttempted = beginTalk()
        }
    }

    fun beginTalk(): Boolean = !whisperHeld && startTransmission(null)

    private fun startTransmission(whisper: ActiveTransmission?): Boolean {
        if (sharingMicrophone) return false
        if (calibrating || microphoneMuted) return false
        val state = session?.snapshot() ?: return false
        val channel = state.currentChannel ?: return false
        if (!visible || state.reconnecting || state.audioGeneration != audioGeneration ||
            state.rooms.firstOrNull { it.id == channel }?.mayTransmit() != true) return false
        if (whisper != null && !whisper.stillAvailable(state, whisperChannels.keys, whisperMembers.keys)) return false
        val targets = whisper?.targets
        refreshMicrophoneAccess()
        val useGate = targets == null && transmissionMode == TransmissionMode.VOICE_ACTIVATION
        val gate = if (useGate) VoiceActivity(voiceThreshold) else null
        if (audio?.talk(targets, gate) { captureLevel = it } != true) return false
        transmission = ActiveTransmission(channel, state.audioGeneration, targets)
        sharingMicrophone = true
        return true
    }

    fun endTalk(keepWhisperHold: Boolean = false) {
        if (accessibleWhisperHold && !keepWhisperHold) {
            whisperHeld = false
            accessibleWhisperHold = false
        }
        activationAttempted = false
        pendingWhisper = null
        transmission = null
        locallySpeaking = false
        captureLevel = -100f
        audio?.stopTalking()
        sharingMicrophone = false
    }

    internal suspend fun join(channel: ULong, password: String): OperationIssue? {
        val current = session ?: return OperationIssue(R.string.operation_connection_unavailable)
        val state = snapshot ?: return OperationIssue(R.string.operation_connection_unavailable)
        if (state.reconnecting) return OperationIssue(R.string.operation_connection_unavailable)
        val failure = current.joinChannel(channel, password)
        if (session !== current || snapshot?.audioGeneration != state.audioGeneration) {
            return OperationIssue(R.string.operation_interrupted)
        }
        return failure?.let(OperationIssue::fromJoin)
    }

    internal suspend fun changeChannel(change: uniffi.opents_core.ChannelChange): OperationIssue? {
        val current = session ?: return OperationIssue(R.string.operation_connection_unavailable)
        val state = snapshot ?: return OperationIssue(R.string.operation_connection_unavailable)
        if (state.reconnecting || state.currentChannel == null) {
            return OperationIssue(R.string.operation_connection_unavailable)
        }
        val failure = current.changeChannel(change, state.audioGeneration)
        return if (session === current && snapshot?.audioGeneration == state.audioGeneration) {
            failure?.let { OperationIssue.fromCore(it, R.string.operation_channel_change_failed) }
        } else OperationIssue(R.string.operation_interrupted)
    }

    fun send(scope: ChatScope, message: String) {
        val current = session ?: return
        val state = snapshot ?: return
        if (state.reconnecting || state.currentChannel == null || isSending(scope)) return
        val key = scope.draftKey()
        val sentDraft = chatAccount?.takeIf { it.server == state.serverKey && it.identity == state.identityUid }
            ?.let { chatHistory.draftForSend(it, key, message) }
        sends[key] = true
        viewModelScope.launch {
            try {
                report {
                    val failure = current.sendChat(scope, message, state.audioGeneration)
                    chatHistory.finishDraftSend(sentDraft, succeeded = failure == null)
                    if (session === current) {
                        receiveChat(current.takeChat())
                        if (failure != null && snapshot?.audioGeneration == state.audioGeneration) {
                            error = operationMessage(coreOperationIssue(failure))
                        }
                    }
                }
            } finally {
                if (session === current) sends.remove(key)
            }
        }
    }

    private suspend fun report(action: suspend () -> Unit) {
        try {
            action()
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            error = if (failure is UnavailableIdentityException) {
                getApplication<Application>().getString(R.string.selected_identity_unavailable)
            } else failure.localizedMessage ?: "Operation failed."
        }
    }

    override fun onCleared() {
        microphoneTest.stop()
        disconnect()
    }
}

internal fun ChatScope.draftKey(): String = when (this) {
    ChatScope.Server -> "server"
    is ChatScope.Channel -> "channel:$id"
    is ChatScope.Direct -> "direct:$uid"
}

internal fun visibleSnapshot(lastReady: Snapshot?, current: Snapshot): Snapshot =
    if (current.reconnecting && lastReady != null) {
        lastReady.copy(reconnecting = true, audioGeneration = current.audioGeneration, error = current.error)
    } else current


internal fun uniffi.opents_core.Room.mayTransmit(): Boolean {
    if (!audioSupported) return false
    val required = neededTalkPower ?: return true
    val self = memberDetails.firstOrNull { it.isSelf } ?: return true
    return self.talkPowerGranted || self.talkPower >= required
}
