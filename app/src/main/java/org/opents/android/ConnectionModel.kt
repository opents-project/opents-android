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
import uniffi.opents_core.ClientPoke
import uniffi.opents_core.ConnectionQuality
import uniffi.opents_core.GroupKind
import uniffi.opents_core.ListedGroup
import uniffi.opents_core.ReconnectStatus
import uniffi.opents_core.RoomMember
import uniffi.opents_core.LoginOptions
import uniffi.opents_core.OfflineMessageAction
import uniffi.opents_core.OfflineMessageResponse
import uniffi.opents_core.Session
import uniffi.opents_core.Snapshot
import uniffi.opents_core.SnapshotUpdate
import uniffi.opents_core.storedIdentityUid
import uniffi.opents_core.exportIdentityBackup
import uniffi.opents_core.parseIdentityExport

// Owned by the tab ViewModel. Passwords and pasted links never enter saved instance state.
internal class BookmarkEdit(val original: Bookmark, val create: Boolean) {
    var draft by mutableStateOf(original)
    var saving by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

class ConnectionModel internal constructor(
    application: Application,
    internal val pokes: PokeInbox,
) : AndroidViewModel(application) {
    private var privilegeKeyServer: String? = null
    var privilegeKey by mutableStateOf("")
        private set
    private val store by lazy { ConnectionStore.shared(application) }
    internal val clientDiagnostics by lazy { (application as OpenTsApplication).clientDiagnostics }
    private val voiceApp = application as OpenTsApplication
    internal val audioDevice = voiceApp.audioDevice
    private val sessionDisconnects = (application as OpenTsApplication).sessionDisconnects
    private val capturePreferences = CapturePreferences(application)
    internal val awayPreferences by lazy { (application as OpenTsApplication).awayPreferences }
    private var appliedAway by mutableStateOf<Pair<AwayTarget, DesiredAway>?>(null)
    private var temporaryTalkReturn by mutableStateOf<TemporaryTalkReturn?>(null)
    private var failedTalkReturn by mutableStateOf<TemporaryTalkReturn?>(null)
    private var awayInFlight by mutableStateOf<Pair<AwayTarget, DesiredAway>?>(null)
    internal var canBecomeAvailable: () -> Boolean = { true }
    internal val parkedForAnotherConnection: Boolean
        get() {
            val target = awayTarget ?: return true
            return appliedAway?.let { it.first == target && it.second.reason != null } == true &&
                awayInFlight?.let { it.first == target && it.second.source == AwaySource.AVAILABLE } != true
        }
    private var awayJob: Job? = null
    private var retryAwayAfter = 0L
    private var awayRetryDelay = 800L
    internal val manuallyAway: Boolean get() = voiceApp.manualAwayReason != null
    internal val awayTarget: AwayTarget?
        get() {
            val state = snapshot ?: return null
            val server = state.serverKey ?: return null
            if (state.currentRoom == null || state.reconnecting || state.selfMember() == null) return null
            return AwayTarget(notificationConnection, server, state.audioGeneration)
        }
    private val cues = RoomCueTracker()
    private val sounds by lazy { RoomSounds.get(application) }
    private var captureServer: String? = null
    private var calibrationJob: Job? = null
    var calibrating by mutableStateOf(false)
        private set
    var calibrationFailed by mutableStateOf(false)
        private set
    @Volatile private var calibrationLevel = -100f
    internal val captureLevel get() = if (calibrating) calibrationLevel else audio?.inputLevel ?: -100f
    val canCalibrate: Boolean
        get() = visible && !calibrating && !microphoneTest.busy && !recordingVoice &&
            transmissionMode == TransmissionMode.VOICE_ACTIVATION &&
            snapshot?.let { state ->
                !state.reconnecting && state.rooms.any { it.id == state.currentRoom && it.audioSupported }
            } == true
    private val alerts by lazy { ClientNotifications(application) }
    internal var notificationConnection = UUID.randomUUID().toString()
        private set
    private var polling: Job? = null
    internal val microphoneTest = MicrophoneTest(
        viewModelScope,
        audioDevice,
        canStart = { canTestMicrophone },
        pauseSending = ::pauseRoomCapture,
    )
    internal val canTestMicrophone get() = visible && !calibrating && !recordingVoice && !talkGroups.held
    private var connectionAttempt = 0
    private var connectionDiagnostic: ConnectionDiagnosticAttempt? = null
    private var session: Session? = null
    private var audio by mutableStateOf<AndroidVoice?>(null)
    private var audioGeneration: ULong? = null
    private val memberVolumePreferences by lazy {
        application.getSharedPreferences("member_volumes", Application.MODE_PRIVATE)
    }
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
    var active by mutableStateOf(false)
        private set
    internal val hostMessagePreferences = HostMessagePreferences.shared(application)
    internal var hostMessagePrompt by mutableStateOf<HostMessagePrompt?>(null)
        private set
    internal var reconnectPrompt by mutableStateOf<ReconnectPrompt?>(null)
        private set
    var snapshot by mutableStateOf<Snapshot?>(null)
        private set
    val chatThreads: Map<String, ChatHistoryThread>
        get() = chatAccount?.let(chatHistory::threads).orEmpty()
    val chatUnreadCount: Int
        get() = chatThreads.values.sumOf { it.unread.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    internal val talkGroups get() = (getApplication<Application>() as OpenTsApplication).talkGroups
    internal val talkAudio get() = audio
    private val roomResume = RoomCaptureResume()
    internal fun currentTalkSnapshot(): Snapshot? = session?.snapshot()?.takeIf {
        it.error == null && !it.reconnecting && it.currentRoom != null && it.audioGeneration == audioGeneration
    }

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
    var recordingVoice by mutableStateOf(false)
        private set
    var recordingPending by mutableStateOf(false)
        private set
    private var recordingAttempt = 0
    internal val muteIntent get() = voiceApp.localVoiceMute.intent
    val microphoneMuted get() = muteIntent.microphone
    val outputMuted get() = muteIntent.output
    private val voiceMuteListener: (VoiceMuteIntent) -> Unit = ::applyVoiceMute
    var transmissionMode by mutableStateOf(TransmissionMode.PUSH_TO_TALK)
        private set
    var voiceThreshold by mutableStateOf(DEFAULT_THRESHOLD)
        private set
    private var transmission by mutableStateOf<ActiveTransmission?>(null)
    internal var voiceConnectedAtMillis by mutableStateOf(0L)
        private set
    private var activationAttempted = false
    var locallySpeaking by mutableStateOf(false)
        private set
    var sharingMicrophone by mutableStateOf(false)
        private set
    var echoCancellation by mutableStateOf(EchoCancellation.IDLE)
        private set
    var automaticGainState by mutableStateOf(AutomaticGainState.IDLE)
        private set
    private var visible = true
    private var selected = true

    init {
        voiceApp.localVoiceMute.add(voiceMuteListener)
        refreshLocalData()
    }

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
                    withContext(Dispatchers.Main.immediate) {
                        bookmarkLibrary = storedBookmarks
                        blockedUids = storedBlocks
                        friends = storedFriends
                        session?.setBlockedSenders(storedBlocks.toList())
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
        download: suspend (uniffi.opents_core.RoomFileJob, String) -> String?,
    ): Bitmap? {
        if (key == null) return null
        return artworkMutex.withLock {
            artworkCache.get(key)?.let { return@withLock it }
            val job = roomFiles(0uL, "") ?: return@withLock null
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
        val job = roomFiles(0uL, "") ?: return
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

    fun roomFiles(room: ULong, password: String): uniffi.opents_core.RoomFileJob? {
        val state = snapshot ?: return null
        if (state.reconnecting || state.currentRoom == null) return null
        return session?.roomFileJobForGeneration(room, password, state.audioGeneration)
    }

    internal suspend fun readRoomFileQuota(
        server: String, identity: String, generation: ULong,
    ): uniffi.opents_core.ServerPropertiesResponse? {
        fun isCurrent(): Boolean = snapshot?.let {
            !it.reconnecting && it.currentRoom != null && it.audioGeneration == generation &&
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
        if (state == null || current == null || state.reconnecting || state.currentRoom == null) {
            return uniffi.opents_core.OfflineMessageResponse.Failed("Connection unavailable.")
        }
        val result = current.offlineMessage(action, state.audioGeneration)
        if (session !== current || snapshot?.audioGeneration != state.audioGeneration) {
            return OfflineMessageResponse.Failed("Connection changed.")
        }
        if (result is OfflineMessageResponse.PermissionDenied) playDenial()
        return result
    }

    internal fun sendOfflineDraft(
        account: ChatHistoryAccount, generation: ULong, slot: String, expectedRevision: String,
    ): Deferred<OfflineDraftSendResult>? {
        val current = session ?: return null
        val state = snapshot ?: return null
        val scope = viewModelScope
        if (!scope.isActive || state.reconnecting || state.currentRoom == null ||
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
            if (session === current && snapshot?.audioGeneration == generation &&
                response is OfflineMessageResponse.PermissionDenied) playDenial()
            OfflineDraftSendResult(response, removed)
        }
    }

    internal fun serverAdminTarget(): ServerAdminTarget? {
        val current = session ?: return null
        val state = snapshot ?: return null
        if (!selected || state.reconnecting || state.currentRoom == null) return null
        return ServerAdminTarget(current, state.audioGeneration, state.server) {
            selected && session === current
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
        room: ULong = 0uL,
        roomPassword: String = "",
    ): String? {
        val current = session ?: return "Connection unavailable."
        val state = snapshot ?: return "Connection unavailable."
        if (state.reconnecting) return "Connection unavailable."
        return if (seconds == null) current.revokeTemporaryServerPassword(password, state.audioGeneration)
        else current.createTemporaryServerPassword(
            password, description, seconds, room, roomPassword, state.audioGeneration,
        )
    }

    fun recordings(): List<java.io.File> = recordingDirectory().listFiles()
        ?.filter { it.isFile && it.extension == "wav" }?.sortedByDescending { it.lastModified() }.orEmpty()

    private fun recordingDirectory() = java.io.File(getApplication<Application>().filesDir, "recordings")

    fun startRecording() {
        val current = session ?: return
        val state = snapshot ?: return
        val room = state.currentRoom ?: return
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
                        room, state.audioGeneration)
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
                            room, state.audioGeneration)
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
        val room = snapshot?.currentRoom ?: return
        command { current, generation ->
            current.changeTalkPower(uniffi.opents_core.TalkPowerChange.Recording(false), room, generation)
                ?.let(OperationIssue::fromRecordingStatus)
        }
    }

    fun requestTalkPower(reason: String?) {
        val room = snapshot?.currentRoom ?: return
        command { current, generation ->
            current.changeTalkPower(uniffi.opents_core.TalkPowerChange.Request(reason), room, generation)?.let(OperationIssue::fromTalkPower)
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

    internal fun manageMember(target: MemberGroupTarget, action: MemberAction) {
        command { current, generation ->
            if (!visible || !selected || current !== target.session || generation != target.generation ||
                target.memberIn(snapshot)?.isSelf != false
            ) return@command OperationIssue(R.string.member_unavailable)
            action.send(target)
        }
    }

    internal data class MemberGroupContext(
        val target: MemberGroupTarget,
        val actorRoom: ULong,
        val actorGroups: List<ULong>,
        val targetGroups: List<ULong>,
        val roomCatalog: List<ULong>,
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
        val actorRoom = current.currentRoom ?: return null
        val actor = current.rooms.firstOrNull { it.id == actorRoom }?.memberDetails?.firstOrNull { it.isSelf } ?: return null
        fun groups(client: RoomMember): List<ULong> =
            listOf(client.clientId.toULong(), client.databaseId, client.roomGroup?.id ?: 0uL,
                client.inheritedRoomGroupFrom ?: 0uL) + client.serverGroups.map { it.id }.sorted()
        return MemberGroupContext(target, actorRoom, groups(actor), groups(member), current.roomGroups.map { it.id }.sorted())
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
                val room = readMemberGroupOptions(GroupKind.ROOM, context.target).isNotEmpty()
                if (isCurrent()) MemberGroupAccess(server, room) else null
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
        if (liveGroupMember(target) == null) null else MemberGroupResult(options, issue?.also(::playDenial))
    }

    internal suspend fun canChangePrioritySpeaker(member: RoomMember, room: ULong, generation: ULong): Boolean =
        memberPermissionMutex.withLock {
            val current = session ?: return@withLock false
            fun targetIsCurrent(): Boolean {
                val state = snapshot ?: return false
                return session === current && !state.reconnecting && state.currentRoom == room &&
                    state.audioGeneration == generation && state.rooms.firstOrNull { it.id == room }
                        ?.memberDetails?.any {
                            it.clientId == member.clientId && it.databaseId == member.databaseId && it.uid == member.uid
                        } == true
            }
            targetIsCurrent() &&
                current.canChangePrioritySpeaker(member.clientId, member.databaseId, room, generation) &&
                targetIsCurrent()
        }

    fun changeMemberTalkPower(member: RoomMember, priority: Boolean, enabled: Boolean) {
        val uid = member.uid ?: return
        val room = snapshot?.currentRoom ?: return
        val change = if (priority) {
            uniffi.opents_core.TalkPowerChange.PrioritySpeaker(member.clientId, member.databaseId, uid, enabled)
        } else {
            uniffi.opents_core.TalkPowerChange.Member(member.clientId, member.databaseId, uid, enabled)
        }
        command { current, generation ->
            if (priority && !canChangePrioritySpeaker(member, room, generation)) return@command null
            current.changeTalkPower(change, room, generation)?.let(OperationIssue::fromTalkPower)
        }
    }

    fun submitComplaint(member: uniffi.opents_core.RoomMember, reason: String) {
        command { current, generation ->
            current.complainAboutMember(member.clientId, member.databaseId, reason, generation)?.let(::coreOperationIssue)
        }
    }

    fun setSubscription(room: uniffi.opents_core.Room, subtree: Boolean) {
        command { session, generation ->
            session.changeRoomSubscription(room.id, subtree, !room.subscribed, generation)?.let(OperationIssue::fromSubscription)
        }
    }

    fun sendPoke(clientId: UShort, uid: String, message: String) {
        command { session, generation -> session.sendPoke(clientId, uid, message, generation)?.let(::coreOperationIssue) }
    }

    fun updateNickname(nickname: String) {
        command { session, generation -> session.changeNickname(nickname, generation)?.let(::coreOperationIssue) }
    }

    internal fun lastAwayReason(target: AwayTarget? = awayTarget): String = awayPreferences.reason(target?.server)

    internal fun saveAwayDefaultReason(reason: String) = awayPreferences.setReason(reason)

    internal fun updateAway(reason: String?, skipFuturePrompt: Boolean = false) {
        if (reason == voiceApp.manualAwayReason) return
        voiceApp.setManualAway(reason)
        if (reason != null) {
            awayPreferences.recordManualAway(reason, skipFuturePrompt)
            roomResume.cancel()
            endTalk()
        }
        retryAwayAfter = 0
        synchronizeAway()
    }

    internal suspend fun returnForGroupTalk(hold: Any, expected: Snapshot): Snapshot? {
        val target = awayTarget ?: return null
        if (target.generation != expected.audioGeneration || expected.connectedChatAccount() == null) return null
        val request = TemporaryTalkReturn(hold, target)
        temporaryTalkReturn = request
        failedTalkReturn = null
        retryAwayAfter = 0
        synchronizeAway()
        return withTimeoutOrNull(1_500) {
            snapshotFlow {
                val state = snapshot
                when {
                    temporaryTalkReturn !== request || !request.matches(hold, awayTarget) || failedTalkReturn === request -> false
                    state?.selfMember() == null || state.confirmedTalkAway || awayInFlight != null -> null
                    !selected && appliedAway?.let { it.first == target && it.second.source == AwaySource.AVAILABLE } != true -> null
                    else -> true
                }
            }.first { it != null }.takeIf { it == true }
                ?.let { currentTalkSnapshot()?.takeIf { it.selfMember() != null && !it.confirmedTalkAway && it.audioGeneration == target.generation } }
        }
    }

    internal fun finishGroupTalkReturn(hold: Any) {
        if (temporaryTalkReturn?.hold !== hold) return
        temporaryTalkReturn = null
        failedTalkReturn = null
        retryAwayAfter = 0
        synchronizeAway()
    }

    private fun synchronizeAway() {
        val current = session ?: return
        val target = awayTarget ?: return
        if (awayJob?.isActive == true || SystemClock.elapsedRealtime() < retryAwayAfter) return
        val temporary = temporaryTalkReturn?.takeIf { it.target == target }
        val returningForTalk = temporary != null
        if (returningForTalk && failedTalkReturn === temporary) return
        val next = desiredAway(selected, voiceApp.manualAwayReason, returningForTalk)
        val previous = appliedAway?.takeIf { it.first == target }?.second
        if (previous == next ||
            (previous == null && (!returningForTalk || selected) && next.source == AwaySource.AVAILABLE && snapshot?.selfMember()?.awayMessage == null)) return
        if (next.source == AwaySource.AVAILABLE && !returningForTalk && !canBecomeAvailable()) return
        val request = target to next
        awayInFlight = request
        awayJob = viewModelScope.launch {
            try {
                report {
                    val failure = current.setAway(next.reason, target.generation)
                    if (session !== current || awayTarget != target) return@report
                    if (failure == null) {
                        appliedAway = request
                        awayRetryDelay = 800L
                        retryAwayAfter = 0
                    } else {
                        retryAwayAfter = SystemClock.elapsedRealtime() + awayRetryDelay
                        awayRetryDelay = (awayRetryDelay * 2).coerceAtMost(8_000L)
                        if (returningForTalk && temporaryTalkReturn === temporary) {
                            failedTalkReturn = temporary
                        } else if (!returningForTalk && selected && next.source != AwaySource.AUTOMATIC &&
                            desiredAway(selected, voiceApp.manualAwayReason) == next) {
                            error = operationMessage(coreOperationIssue(failure))
                        }
                    }
                }
            } finally {
                if (awayInFlight === request) awayInFlight = null
            }
        }
    }

    fun toggleFriend(uid: String, name: String) {
        friends = if (uid in friends) friends - uid else friends + (uid to name)
        store.saveFriends(friends)
    }

    fun toggleBlocked(uid: String) {
        blockedUids = if (uid in blockedUids) blockedUids - uid else blockedUids + uid
        store.saveBlockedUids(blockedUids)
        pokes.removeIf { it.uid in blockedUids }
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
        if (state.reconnecting || state.currentRoom == null || state.audioGeneration != generation ||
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

    private fun playDenial(issue: OperationIssue? = null) {
        if (issue == null || issue.label == R.string.operation_permission_denied ||
            issue.label == R.string.chat_send_permission_denied || issue.label == R.string.recording_permission_denied) {
            sounds.playEvent("permission.denied") { selected && !outputMuted }
        }
    }

    private fun operationMessage(issue: OperationIssue): String {
        playDenial(issue)
        return issue.message(getApplication<Application>())
    }

    private fun command(action: suspend (Session, ULong) -> OperationIssue?) {
        val current = session ?: return
        val state = snapshot ?: return
        if (state.reconnecting || state.currentRoom == null) return
        viewModelScope.launch {
            report {
                val failure = action(current, state.audioGeneration)
                if (failure != null && session === current && snapshot?.audioGeneration == state.audioGeneration) {
                    error = operationMessage(failure)
                }
            }
        }
    }

    internal var bookmarkEdit by mutableStateOf<BookmarkEdit?>(null)
        private set

    internal fun openBookmarkEditor(bookmark: Bookmark, create: Boolean = false) {
        bookmarkEdit = BookmarkEdit(bookmark, create)
    }

    internal fun closeBookmarkEditor() {
        if (bookmarkEdit?.saving != true) bookmarkEdit = null
    }

    internal fun saveBookmarkEditor() {
        val editor = bookmarkEdit ?: return
        if (editor.saving) return
        val draft = editor.draft
        val resolved = draft.login.resolvedConnection(store.preferredNickname())
        if (resolved == null) {
            editor.error = getApplication<Application>().getString(R.string.invalid_invite)
            return
        }
        if (draft.login.address.requiresInviteParsing) {
            // Let the user review the actual room and nickname before committing the decoded fields.
            editor.draft = draft.copy(login = resolved.login)
            editor.error = null
            return
        }
        val edited = draft.copy(name = draft.name.trim(), login = resolved.login)
        editor.saving = true
        viewModelScope.launch {
            try {
                bookmarkLibrary = withContext(Dispatchers.IO) {
                    store.updateBookmarks { library ->
                        if (editor.create) library.save(edited, null) else library.editBookmark(editor.original, edited)
                    }
                }
                if (bookmarkEdit === editor && draft == editor.draft) bookmarkEdit = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                editor.error = getApplication<Application>().getString(R.string.bookmark_save_failed)
            } finally {
                editor.saving = false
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

    internal fun editConnectionAddress(value: String) {
        login = login.withEditedAddress(value)
        if (privilegeKeyServer != value.trim()) {
            privilegeKey = ""
            privilegeKeyServer = null
        }
        error = null
    }

    fun receiveInvite(link: String) {
        cancelConnectionFailure()
        showConnectionForm = true
        editConnectionAddress(link)
        prepareConnection()
    }

    internal fun prepareConnection(): Boolean {
        val invited = login.address.requiresInviteParsing
        val resolved = login.resolvedConnection(store.preferredNickname())
        if (resolved == null) {
            error = getApplication<Application>().getString(R.string.invalid_invite)
            return false
        }
        if (invited || privilegeKeyServer != resolved.login.address) {
            privilegeKey = resolved.privilegeKey.orEmpty()
            privilegeKeyServer = resolved.login.address
        }
        error = null
        login = resolved.login
        showConnectionForm = true
        return true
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
        if (!active || state.reconnecting || state.currentRoom == null || state.error != null) return null
        val nickname = state.rooms.firstOrNull { it.id == state.currentRoom }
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
        if (entered.address.requiresInviteParsing && !prepareConnection()) return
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
        polling = viewModelScope.launch {
            var established = false
            val disconnectAlert = DisconnectAlert()
            var serverName = connection.address
            fun endedMessage(failure: ConnectionFailure): String {
                val app = getApplication<Application>()
                return app.getString(R.string.connection_ended_reason, serverName, app.getString(failure.endedTitle))
            }
            fun observeConnection(connected: Boolean, lost: Boolean) {
                if (attempt != connectionAttempt ||
                    !disconnectAlert.observe(connected, lost, voiceApp.voiceActivityResumed)) return
                val heading = getApplication<Application>().getString(R.string.unexpected_disconnect)
                alerts.post(NotificationEvent(NotificationKind.DISCONNECT, notificationConnection,
                    serverName, heading, ""))
            }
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
                    LoginOptions(connection.password, connection.room, connection.roomPassword), blockedUids.toList(),
                )
                sessionDisconnects.track(connected)
                session = connected
                connectionChatIdentity = storedIdentityUid(identity)
                val initialDeadline = SystemClock.elapsedRealtime() + 35_000
                var lastReady: Snapshot? = null
                var latest: SnapshotUpdate? = null
                while (true) {
                    // Inboxes can change without a new room snapshot. Probe all of them
                    // together, but never defer the audio, timeout or away checks below.
                    val revision = latest?.revision
                    val pending = revision == null || connected.hasPendingUpdates(revision)
                    val change = if (pending) connected.snapshotIfChanged(revision) else null
                    val state = checkNotNull(change ?: latest).snapshot
                    if (change != null) {
                        latest = change
                        if (state.server.isNotBlank()) serverName = state.server
                        observeConnection(state.currentRoom != null, state.reconnecting || state.error != null ||
                            (change.selfMovement == "self.kicked" && state.currentRoom == null))
                        if (state.reconnecting || lastReady?.audioGeneration != state.audioGeneration) {
                            pokes.retainSession(notificationConnection, state.audioGeneration.takeUnless { state.reconnecting })
                        }
                        reconnectPrompt = reconnectPrompt.updated(established && state.reconnecting)
                        snapshot = visibleSnapshot(lastReady, state)
                    }
                    // The retry timer advances without publishing another room snapshot.
                    reconnectPrompt?.let { prompt ->
                        prompt.progress = if (selected && visible && !prompt.background) connected.reconnectStatus() else null
                    }
                    synchronizeAway()
                    if (change != null) {
                        memberGroupAccess.retain { memberGroupContext(it.target, state) == it }
                        if (!state.reconnecting && state.currentRoom != null) {
                            val account = state.connectedChatAccount()
                            if (account != chatAccount) {
                                endTalk()
                                readingChat = null
                                if (account != null) {
                                    chatHistory.open(account)
                                    talkGroups.migrate(account, state.server)
                                }
                                chatAccount = account
                            }
                        }
                        if ((recordingVoice || recordingPending) && !state.reconnecting &&
                            lastReady?.currentRoom != state.currentRoom) {
                            stopRecording()
                        }
                        if (state.reconnecting || state.error != null ||
                            (change.selfMovement == "self.kicked" && state.currentRoom == null)) {
                            updateRoomCues(null, change.selfMovement ?: "server.lost")
                        } else if (state.server.isNotEmpty()) {
                            state.currentRoom?.let { room ->
                                val reconnected = established && lastReady?.audioGeneration != state.audioGeneration
                                // A quick reconnect can skip the intermediate disconnected snapshot.
                                if (reconnected) cues.update(null)
                                updateRoomCues(RoomPresence(room, state.peerIds.toSet()),
                                    if (reconnected) "server.reconnected" else change.selfMovement)
                            }
                        }
                        if (!state.reconnecting && state.currentRoom != null) lastReady = state
                        if (state.reconnecting || hostMessagePrompt?.generation?.let { it != state.audioGeneration } == true) {
                            hostMessagePrompt = null
                        }
                    }
                    // Inboxes, timeouts and audio advance independently of room state.
                    val hostMessageServer = state.serverKey
                    if (pending && !state.reconnecting && state.currentRoom != null && hostMessageServer != null) {
                        connected.takeHostMessage(state.audioGeneration)?.let { message ->
                            val prompt = HostMessagePrompt(state.server, hostMessageServer, message, state.audioGeneration)
                            if (prompt !in hostMessagePreferences) hostMessagePrompt = prompt
                        }
                    }
                    val coreError = state.error
                    if (coreError != null && !state.reconnecting) {
                        diagnostic.fail()
                        val failure = ConnectionFailure.fromCore(coreError, connection.nickname)
                        if (established) error = endedMessage(failure)
                        else if (failure == ConnectionFailure.HOST_MESSAGE) {
                            connectionFailure = failure
                            connectionFailureMessage = coreError.substringAfter('\n', "").takeIf { it.isNotBlank() }
                        } else {
                            connectionFailure = failure
                            connectionFailureCode = coreError.removePrefix("Server refused connection: ").takeIf {
                                failure == ConnectionFailure.SERVER_REFUSED && it.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,80}"))
                            }
                        }
                        break
                    }
                    if (!established && state.currentRoom == null &&
                        SystemClock.elapsedRealtime() >= initialDeadline) {
                        diagnostic.fail()
                        connectionFailure = ConnectionFailure.TIMEOUT
                        break
                    }
                    diagnostic.observe(state.reconnecting, state.currentRoom != null, state.audioGeneration)
                    if (state.reconnecting || state.currentRoom == null) {
                        if (state.reconnecting) cancelCalibration()
                        releaseAudio()
                    } else if (audioGeneration != state.audioGeneration) {
                        if (!established) {
                            voiceConnectedAtMillis = System.currentTimeMillis()
                            established = true
                            report { store.rememberLogin(connection) }
                            showConnectionForm = false
                        }
                        val server = state.serverKey ?: "address:${connection.address.trim()}"
                        if (server != captureServer) {
                            captureServer = server
                            restoreCaptureSettings(server)
                        }
                        releaseAudio()
                        audio = AndroidVoice(
                            audioDevice, connected.audio(), viewModelScope,
                            { echoCancellation = it }, ::stopRecording, { automaticGainState = it }, sounds,
                            MemberVolumes(memberVolumePreferences),
                        )
                        audio?.blockSpeakers(blockedUids)
                        audio?.filterTalkSenders(talkGroups.mutedSenders)
                        audioGeneration = state.audioGeneration
                        audio?.restoreMemberVolumes(state)
                        refreshAudio()
                    } else if (change != null) {
                        audio?.restoreMemberVolumes(state)
                    }
                    if (pending) {
                        receiveChat(connected.takeChat())
                        receivePokes(state, connected.takePokes(state.audioGeneration))
                    }
                    refreshMicrophoneAccess()
                    sharingMicrophone = audio?.isRecording == true
                    talkGroups.ownerStateChanged(this@ConnectionModel, state)
                    if (transmission != null && (!sharingMicrophone || transmission?.stillAvailable(state) != true)) endTalk()
                    locallySpeaking = sharingMicrophone && audio?.locallySpeaking == true
                    updateAutomaticCapture(state)
                    archiveTalkHistory(false)
                    delay(160)
                }
            } catch (failure: CancellationException) {
                diagnostic.disconnect()
                throw failure
            } catch (failure: Exception) {
                diagnostic.fail()
                observeConnection(connected = false, lost = true)
                if (established) updateRoomCues(null, "server.lost")
                val reason = ConnectionFailure.fromCore(failure.localizedMessage.orEmpty(), connection.nickname)
                if (established) error = endedMessage(reason) else connectionFailure = reason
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

    private fun playIncomingSound(kind: NotificationKind) {
        val current = session ?: return
        val key = kind.soundKey ?: return
        if (outputMuted || sounds.volume == 0f || !sounds.enabled(key)) return
        if (kind == NotificationKind.POKE && !cues.allowPoke(SystemClock.elapsedRealtime())) return
        // SoundPool may finish loading after a background transition or a new connection.
        sounds.playEvent(key) { active && session === current && !outputMuted }
    }

    private fun receivePokes(state: Snapshot, incoming: List<ClientPoke>) {
        if (incoming.isEmpty() || state.reconnecting || state.error != null) return
        val blocked = store.blockedUids()
        // A different tab can be selected while this app is in the foreground.
        val foreground = voiceApp.voiceActivityResumed
        val received = pokes.receive(notificationConnection, state.audioGeneration,
            incoming.filterNot { it.senderUid in blocked }, foreground)
        if (received.isEmpty()) return
        playIncomingSound(NotificationKind.POKE)
        if (foreground) return
        for (event in received) {
            alerts.post(NotificationEvent(
                NotificationKind.POKE, notificationConnection, state.server,
                getApplication<Application>().getString(R.string.mention_poke, event.sender), event.message,
                pokeId = event.id,
            ))
        }
    }

    fun disconnect() {
        connectionDiagnostic?.disconnect()
        connectionDiagnostic = null
        connectionAttempt++
        polling?.cancel()
        release()
        cancelConnectionFailure()
    }

    private fun release() {
        voiceApp.releaseForegroundMicrophone(notificationConnection)
        awayJob?.cancel()
        awayJob = null
        appliedAway = null
        temporaryTalkReturn = null
        failedTalkReturn = null
        awayRetryDelay = 800L
        awayInFlight = null
        retryAwayAfter = 0
        voiceConnectedAtMillis = 0
        pokes.retainSession(notificationConnection, null)
        notificationConnection = UUID.randomUUID().toString()
        cancelCalibration()
        updateRoomCues(null)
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
        reconnectPrompt = null
        snapshot = null
        hostMessagePrompt = null
        sharingMicrophone = false
        active = false
    }

    private fun releaseAudio() {
        audio?.let { talkGroups.connectionAudioLost(this, it) }
        roomResume.cancel()
        endTalk()
        archiveTalkHistory(true)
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
                    if (line.scope is ChatScope.Room || line.outgoing) {
                        chatScopeName(line.scope)?.let { put(line.scope.draftKey(), it) }
                    }
                }
            } else emptyMap()
            val messages = chatHistory.receive(account, batch, readingChat.takeIf { selected && visible }, names)
            if (selected) for ((line, message) in batch.zip(messages)) {
                if (line.outgoing || (line.scope as? ChatScope.Direct)?.uid?.let(blockedUids::contains) == true) continue
                val kind = line.scope.notificationKind()
                playIncomingSound(kind)
                if (visible) continue
                alerts.post(NotificationEvent(
                    kind, notificationConnection, snapshot?.server.orEmpty(),
                    line.sender, line.text, line.scope.draftKey(), message.id,
                ))
            }
        }
    }

    private fun chatScopeName(scope: ChatScope): String? = when (scope) {
        ChatScope.Server -> null
        is ChatScope.Room -> snapshot?.rooms?.firstOrNull { it.id == scope.id }?.name
        is ChatScope.Direct -> snapshot?.rooms?.asSequence()?.flatMap { it.memberDetails.asSequence() }
            ?.firstOrNull { it.uid == scope.uid && !it.isSelf }?.name
    }

    private fun updateRoomCues(presence: RoomPresence?, cause: String? = null) {
        val changes = cues.update(presence)
        if (!selected || outputMuted) return
        for (cue in changes) {
            val key = cue.specificEvent(cause)
            if (key != null) sounds.playEvent(key) { selected && !outputMuted }
            else sounds.play(cue) { selected && !outputMuted }
        }
    }

    fun setVisible(isVisible: Boolean, selected: Boolean = isVisible) {
        if (isVisible && !visible && transmission == null) captureServer?.let(::restoreCaptureSettings)
        visible = isVisible
        val selectionChanged = this.selected != selected
        this.selected = selected
        if (selectionChanged) {
            retryAwayAfter = 0
            synchronizeAway()
        }
        if (isVisible) markChatRead()
        if (!isVisible) {
            pauseTransientVoice()
            if (!hasBackgroundCapture()) endTalk()
            stopRecording()
        }
        refreshMicrophoneAccess()
    }

    internal fun pauseTransientVoice(keepMicrophonePermissionRequest: Boolean = false) {
        talkGroups.cancel(this)
        roomResume.cancel()
        if (!keepMicrophonePermissionRequest || microphoneTest.state != MicrophoneTest.State.REQUESTING) microphoneTest.stop()
        cancelCalibration()
        if (transmissionMode == TransmissionMode.PUSH_TO_TALK) endTalk()
    }

    internal fun resumeForegroundVoice() {
        if (visible && transmission != null && audio?.isRecording == true && transmissionMode.keepsCaptureInBackground) {
            voiceApp.requestForegroundMicrophone(notificationConnection)
        }
    }

    private fun hasBackgroundCapture(): Boolean = mayRetainBackgroundCapture(
        selected = selected,
        mode = transmissionMode,
        capturing = transmission != null && audio?.isRecording == true,
        microphoneForeground = voiceApp.hasForegroundMicrophone(notificationConnection),
        permissionGranted = voiceApp.recordAudioAllowed,
    )

    private fun refreshAudio() {
        audio?.muteInput(microphoneMuted)
        audio?.playback(!connectionDraft, outputMuted)
        refreshMicrophoneAccess()
    }

    private fun refreshMicrophoneAccess() {
        val input = audio ?: return
        val available = (visible || hasBackgroundCapture()) && !connectionDraft && !microphoneTest.reservesMicrophone &&
            voiceApp.recordAudioAllowed && audioDevice.microphoneAvailable()
        if (input.setInputAccess(available)) activationAttempted = false
        if (!available) {
            talkGroups.cancel(this)
            if (transmission != null) endTalk()
        }
    }

    val microphoneAvailable get() = audio?.microphoneAvailable == true

    fun setMicrophoneMuted(muted: Boolean) = voiceApp.localVoiceMute.setMicrophoneMuted(muted)

    fun toggleOutput() = voiceApp.localVoiceMute.toggleOutput()

    private fun applyVoiceMute(intent: VoiceMuteIntent) {
        audio?.muteInput(intent.microphone)
        if (intent.blocksSending) {
            roomResume.cancel()
            endTalk()
        }
        if (intent.output) stopRecording()
        refreshAudio()
    }

    val playbackEnabled get() = audio?.outputEnabled == true

    val speakerRequested get() = audioDevice.speakerRequested

    fun toggleSpeakerRoute() {
        if (audio == null) return
        if (!audioDevice.requestSpeaker(!speakerRequested)) {
            error = getApplication<Application>().getString(R.string.speaker_route_failed)
        }
    }

    private fun restoreCaptureSettings(server: String) {
        transmissionMode = capturePreferences.mode(server)
        voiceThreshold = capturePreferences.threshold(server)
    }

    fun changeTransmissionMode(mode: TransmissionMode) {
        if (transmissionMode == mode || calibrating) return
        talkGroups.cancel(this)
        roomResume.cancel()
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
                withTimeoutOrNull(3_000) {
                    audioDevice.captureAudio(
                        reportEcho = { echoCancellation = it },
                        reportGain = { automaticGainState = it },
                    ) { samples ->
                        val level = levelDbfs(rms(samples))
                        if (levels.size < 150) {
                            levels.add(level)
                            calibrationLevel = level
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
                calibrationLevel = -100f
                echoCancellation = EchoCancellation.IDLE
                automaticGainState = AutomaticGainState.IDLE
            }
        }
    }

    fun cancelCalibration() {
        calibrationJob?.cancel()
    }

    internal suspend fun talkServerGroups(): List<TalkTarget> {
        val connection = session ?: return emptyList()
        val state = currentTalkSnapshot() ?: return emptyList()
        val account = state.connectedChatAccount() ?: return emptyList()
        val listed = connection.listPermissionDirectoryGroups(GroupKind.SERVER, state.audioGeneration)
        if (session !== connection || currentTalkSnapshot()?.audioGeneration != state.audioGeneration) return emptyList()
        return listed.groups.map {
            TalkTarget(account.server, account.identity, state.server, TalkTargetKind.SERVER_GROUP, it.id.toString(), it.name)
        }
    }

    internal val canStartTalkGroup: Boolean
        get() {
            refreshMicrophoneAccess()
            return visible && voiceApp.voiceActivityResumed && !calibrating && !microphoneMuted && !outputMuted &&
                audio?.canCapture == true && currentTalkSnapshot() != null
        }

    private fun archiveTalkHistory(finish: Boolean) {
        val server = snapshot?.server.orEmpty()
        for (item in audio?.talkHistory(finish).orEmpty()) {
            val clip = TalkClip(UUID.randomUUID().toString(), item.timestampMs.toLong(), item.sender,
                listOf(server), senderUid = item.senderUid, notPlayed = item.notPlayedLive,
                serverKeys = listOfNotNull(snapshot?.serverKey))
            talkGroups.history.add(clip, item.pcm.toShortArray())
            if (!finish && !visible && !item.notPlayedLive) {
                val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(clip.time))
                alerts.post(NotificationEvent(
                    NotificationKind.TALK_GROUP, notificationConnection, server,
                    getApplication<Application>().getString(R.string.received_talk_group), "${clip.name}\n$date",
                ))
            }
        }
    }

    internal fun pauseRoomCapture() {
        roomResume.pause(transmissionMode, transmission.takeIf { sharingMicrophone })
        endTalk()
    }

    internal fun resumeRoomCapture() {
        activationAttempted = false
    }

    fun setVoiceControlsVisible(shown: Boolean) {
        roomResume.controlsVisible = shown
        if (!shown) voiceControlsDismissed()
    }

    internal fun voiceControlsDismissed() {
        pauseTransientVoice()
        if (voiceApp.voiceActivityResumed || !hasBackgroundCapture()) endTalk()
    }

    val voiceErrorLabel get() = audio?.errorLabel
    val captureFailed get() = audio?.captureFailed == true

    fun retryVoiceActivation() { activationAttempted = false }

    private fun updateAutomaticCapture(state: Snapshot) {
        val input = audio ?: return
        if (!roomResume.controlsVisible || microphoneTest.reservesMicrophone || talkGroups.held || !visible ||
            !voiceApp.voiceActivityResumed || calibrating || microphoneMuted || outputMuted || manuallyAway ||
            state.confirmedTalkAway || state.reconnecting || state.audioGeneration != audioGeneration || !input.canCapture ||
            sharingMicrophone || !input.captureIdle ||
            state.rooms.firstOrNull { it.id == state.currentRoom }?.mayTransmit() != true) return
        if (roomResume.consumeAutomaticStart(transmissionMode, state, activationAttempted)) {
            val started = beginTalk()
            if (transmissionMode == TransmissionMode.VOICE_ACTIVATION) activationAttempted = started
        }
    }

    fun beginTalk(): Boolean {
        if (!roomResume.controlsVisible) return false
        if (microphoneTest.reservesMicrophone || talkGroups.held || sharingMicrophone || calibrating || microphoneMuted || outputMuted || manuallyAway) return false
        val state = currentTalkSnapshot() ?: return false
        val room = state.currentRoom ?: return false
        if (state.confirmedTalkAway || !visible || !voiceApp.voiceActivityResumed || state.rooms.firstOrNull { it.id == room }?.mayTransmit() != true) return false
        refreshMicrophoneAccess()
        val gate = if (transmissionMode == TransmissionMode.VOICE_ACTIVATION) VoiceActivity(voiceThreshold) else null
        if (audio?.talk(gate) != true) return false
        transmission = ActiveTransmission(room, state.audioGeneration)
        sharingMicrophone = true
        resumeForegroundVoice()
        return true
    }

    fun endTalk() {
        activationAttempted = false
        transmission = null
        locallySpeaking = false
        audio?.stopTalking()
        sharingMicrophone = false
        voiceApp.releaseForegroundMicrophone(notificationConnection)
    }

    internal suspend fun join(room: ULong, password: String): OperationIssue? {
        val current = session ?: return OperationIssue(R.string.operation_connection_unavailable)
        val state = snapshot ?: return OperationIssue(R.string.operation_connection_unavailable)
        if (state.reconnecting) return OperationIssue(R.string.operation_connection_unavailable)
        val failure = current.joinRoom(room, password)
        if (session !== current || snapshot?.audioGeneration != state.audioGeneration) {
            return OperationIssue(R.string.operation_interrupted)
        }
        return failure?.let(OperationIssue::fromJoin)?.also(::playDenial)
    }

    internal suspend fun changeRoom(change: uniffi.opents_core.RoomChange): OperationIssue? {
        val current = session ?: return OperationIssue(R.string.operation_connection_unavailable)
        val state = snapshot ?: return OperationIssue(R.string.operation_connection_unavailable)
        if (state.reconnecting || state.currentRoom == null) {
            return OperationIssue(R.string.operation_connection_unavailable)
        }
        val failure = current.changeRoom(change, state.audioGeneration)
        return if (session === current && snapshot?.audioGeneration == state.audioGeneration) {
            failure?.let { OperationIssue.fromCore(it, R.string.operation_room_change_failed) }
                ?.also { if (change !is uniffi.opents_core.RoomChange.ReadDescription) playDenial(it) }
        } else OperationIssue(R.string.operation_interrupted)
    }

    fun send(scope: ChatScope, message: String) {
        val current = session ?: return
        val state = snapshot ?: return
        if (state.reconnecting || state.currentRoom == null || isSending(scope)) return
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
        voiceApp.localVoiceMute.remove(voiceMuteListener)
        microphoneTest.stop()
        disconnect()
    }
}

internal fun ChatScope.draftKey(): String = when (this) {
    ChatScope.Server -> "server"
    is ChatScope.Room -> "channel:$id"
    is ChatScope.Direct -> "direct:$uid"
}

internal class ReconnectPrompt {
    var progress by mutableStateOf<ReconnectStatus?>(null)
    var background by mutableStateOf(false)
}

// Keep dismissal across retries but never apply it to a later outage.
internal fun ReconnectPrompt?.updated(reconnecting: Boolean): ReconnectPrompt? =
    if (reconnecting) this ?: ReconnectPrompt() else null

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

// Specific cues replace the generic transition. A retained movement cause must
// never replace subsequent member changes in the same room.
internal fun RoomCue.specificEvent(cause: String?): String? = when (this) {
    RoomCue.CONNECTED -> cause?.takeIf { it == "server.reconnected" }
    RoomCue.DISCONNECTED -> cause?.takeIf { it == "server.lost" || it == "self.kicked" }
    RoomCue.ROOM_CHANGED -> cause?.takeIf { it == "self.moved" || it == "self.kicked" }
    else -> null
}
