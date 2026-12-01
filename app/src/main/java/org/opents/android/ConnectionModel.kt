package org.opents.android

import android.app.Application
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.opents_core.ChatLine
import uniffi.opents_core.ChatScope
import uniffi.opents_core.LoginOptions
import uniffi.opents_core.Session
import uniffi.opents_core.Snapshot
import uniffi.opents_core.WhisperActivity
import uniffi.opents_core.storedIdentityUid
import uniffi.opents_core.exportIdentityBackup
import uniffi.opents_core.parseIdentityExport

class ConnectionModel(application: Application) : AndroidViewModel(application) {
    private val store by lazy { ConnectionStore(application) }
    private var polling: Job? = null
    private var testCapture: Job? = null
    var testingMicrophone by mutableStateOf(false)
        private set
    var microphoneLevel by mutableStateOf(0f)
        private set
    private var connectionAttempt = 0
    private var session: Session? = null
    private var audio: AndroidVoice? = null
    private var audioGeneration: ULong? = null
    private val drafts = androidx.compose.runtime.mutableStateMapOf<String, String>()
    private val sends = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    var login by mutableStateOf(Login())
    var bookmarks by mutableStateOf(emptyList<Bookmark>())
        private set
    var active by mutableStateOf(false)
        private set
    var snapshot by mutableStateOf<Snapshot?>(null)
        private set
    var messages by mutableStateOf(emptyList<ChatLine>())
        private set
    var poke by mutableStateOf<uniffi.opents_core.ClientPoke?>(null)
        private set
    var whispers by mutableStateOf(emptyList<WhisperActivity>())
        private set
    var identityUids by mutableStateOf(emptyList<String>())
        private set
    var identityUid by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
    var blockedUids by mutableStateOf(emptySet<String>())
        private set
    var friends by mutableStateOf(emptyMap<String, String>())
        private set
    var whispersBlocked by mutableStateOf(false)
        private set
    var outputMuted by mutableStateOf(false)
        private set
    var transmissionMode by mutableStateOf(TransmissionMode.PUSH_TO_TALK)
        private set
    var voiceThreshold by mutableStateOf(-35f)
        private set
    var sharingMicrophone by mutableStateOf(false)
        private set
    var echoCancellation by mutableStateOf(EchoCancellation.IDLE)
        private set
    private var visible = true

    init {
        viewModelScope.launch {
            report {
                withContext(Dispatchers.IO) {
                    val storedBookmarks = store.bookmarks()
                    val storedBlocks = store.blockedUids()
                    val storedFriends = store.friends()
                    val storedWhisperPreference = store.whispersBlocked()
                    withContext(Dispatchers.Main.immediate) {
                        bookmarks = storedBookmarks
                        blockedUids = storedBlocks
                        friends = storedFriends
                        whispersBlocked = storedWhisperPreference
                    }
                }
                refreshIdentities()
            }
        }
    }

    private suspend fun refreshIdentities() {
        val (entries, selected) = withContext(Dispatchers.IO) {
            store.identityUids() to storedIdentityUid(store.identity())
        }
        identityUids = entries
        identityUid = selected
    }

    fun selectIdentity(uid: String) {
        viewModelScope.launch {
            report {
                withContext(Dispatchers.IO) { store.selectIdentity(uid) }
                refreshIdentities()
            }
        }
    }

    fun importIdentity(source: Uri) {
        viewModelScope.launch {
            report {
                withContext(Dispatchers.IO) {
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
                }
                refreshIdentities()
            }
        }
    }

    fun exportIdentity(destination: Uri) {
        viewModelScope.launch {
            report {
                withContext(Dispatchers.IO) {
                    val bytes = exportIdentityBackup(store.identity()) ?: error("Identity cannot be exported.")
                    val resolver = getApplication<Application>().contentResolver
                    val stream = resolver.openOutputStream(destination) ?: error("Cannot open destination.")
                    stream.use { it.write(bytes) }
                }
            }
        }
    }

    fun channelFiles(channel: ULong, password: String): uniffi.opents_core.ChannelFileJob? {
        val state = snapshot ?: return null
        if (state.reconnecting || state.currentChannel == null) return null
        return session?.channelFileJobForGeneration(channel, password, state.audioGeneration)
    }

    fun setSubscription(room: uniffi.opents_core.Room, subtree: Boolean) {
        command { session, generation ->
            session.changeChannelSubscription(room.id, subtree, !room.subscribed, generation)?.toString()
        }
    }

    fun sendPoke(clientId: UShort, uid: String, message: String) {
        command { session, generation -> session.sendPoke(clientId, uid, message, generation) }
    }

    fun updateNickname(nickname: String) {
        command { session, generation -> session.changeNickname(nickname, generation) }
    }

    fun updateAway(reason: String?) {
        command { session, generation -> session.setAway(reason, generation) }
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

    fun memberQuality(member: uniffi.opents_core.RoomMember) = audio?.memberQuality(member)
    fun isSpeaking(member: uniffi.opents_core.RoomMember) = audio?.speaking(member) == true
    fun speakerMix(member: uniffi.opents_core.RoomMember) = audio?.speakerMix(member)
    fun setSpeakerMix(member: uniffi.opents_core.RoomMember, mix: uniffi.opents_core.SpeakerMix) {
        audio?.setSpeakerMix(member, mix)
    }

    private fun command(action: suspend (Session, ULong) -> String?) {
        val current = session ?: return
        val state = snapshot ?: return
        if (state.reconnecting || state.currentChannel == null) return
        viewModelScope.launch {
            report {
                val failure = action(current, state.audioGeneration)
                if (failure != null && session === current) error = failure
            }
        }
    }

    fun saveBookmarks(entries: List<Bookmark>) {
        viewModelScope.launch {
            report {
                withContext(Dispatchers.IO) { store.saveBookmarks(entries) }
                bookmarks = entries
            }
        }
    }

    fun connect() {
        if (active || login.address.isBlank() || login.nickname.isBlank()) return
        stopMicrophoneTest()
        val request = login
        val attempt = ++connectionAttempt
        active = true
        error = null
        messages = emptyList()
        drafts.clear()
        sends.clear()
        whispers = emptyList()
        polling = viewModelScope.launch {
            try {
                testCapture?.join()
                val identity = withContext(Dispatchers.IO) { store.identity() }
                val connected = Session.withBlockedSenders(
                    request.address.trim(), request.nickname.trim(), identity, BuildConfig.VERSION_NAME,
                    LoginOptions(request.password, request.channel, request.channelPassword), blockedUids.toList(),
                )
                session = connected
                connected.setIncomingWhispersBlocked(whispersBlocked)
                val initialDeadline = SystemClock.elapsedRealtime() + 35_000
                var established = false
                while (true) {
                    val state = connected.snapshot()
                    snapshot = state
                    if (state.error != null && !state.reconnecting) {
                        error = state.error
                        break
                    }
                    if (!established && state.currentChannel == null &&
                        SystemClock.elapsedRealtime() >= initialDeadline) {
                        error = "Server connection timed out."
                        break
                    }
                    if (state.reconnecting || state.currentChannel == null) {
                        releaseAudio()
                    } else if (audioGeneration != state.audioGeneration) {
                        established = true
                        releaseAudio()
                        val manager = getApplication<Application>().getSystemService(AudioManager::class.java)
                        audio = AndroidVoice(manager, connected.audio(), viewModelScope, { echoCancellation = it }) {
                            if (attempt == connectionAttempt) error = it
                        }
                        audio?.blockSpeakers(blockedUids)
                        audioGeneration = state.audioGeneration
                        refreshAudio()
                    }
                    val incoming = connected.takeChat()
                    if (incoming.isNotEmpty()) messages = (messages + incoming).takeLast(1000)
                    connected.takePokes(state.audioGeneration).lastOrNull()?.let { poke = it }
                    sharingMicrophone = audio?.isRecording == true
                    val events = audio?.whisperEvents().orEmpty()
                    if (events.isNotEmpty()) whispers = (whispers + events).takeLast(100)
                    delay(160)
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                error = failure.localizedMessage ?: "Connection failed."
            } finally {
                if (attempt == connectionAttempt) release()
            }
        }
    }

    fun dismissPoke() { poke = null }

    fun disconnect() {
        connectionAttempt++
        polling?.cancel()
        release()
    }

    private fun release() {
        releaseAudio()
        session?.disconnect()
        session?.close()
        session = null
        snapshot = null
        poke = null
        sharingMicrophone = false
        active = false
    }

    private fun releaseAudio() {
        audio?.close()
        audio = null
        audioGeneration = null
        sharingMicrophone = false
    }

    fun isSending(scope: ChatScope?): Boolean = scope != null && sends[scope.draftKey()] == true

    fun draftsFor(scope: ChatScope?): String = scope?.let { drafts[it.draftKey()] }.orEmpty()

    fun editDraft(scope: ChatScope?, text: String) {
        if (scope == null) return
        val key = scope.draftKey()
        if (text.isBlank()) drafts.remove(key) else drafts[key] = text
    }

    fun startMicrophoneTest() {
        if (active || !visible || testCapture?.isCompleted == false) return
        val manager = getApplication<Application>().getSystemService(AudioManager::class.java)
        val previous = manager.mode
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        testingMicrophone = true
        testCapture = viewModelScope.launch {
            report {
                try {
                    withContext(Dispatchers.IO) {
                        var frames = 0
                        captureCommunicationAudio({ echoCancellation = it }) { samples ->
                            if (++frames % 4 == 0) {
                                val level = rms(samples)
                                viewModelScope.launch {
                                    if (testingMicrophone) microphoneLevel = level
                                }
                            }
                        }
                    }
                } finally {
                    if (manager.mode == AudioManager.MODE_IN_COMMUNICATION) manager.mode = previous
                    microphoneLevel = 0f
                    echoCancellation = EchoCancellation.IDLE
                    testingMicrophone = false
                }
            }
        }
    }

    fun stopMicrophoneTest() {
        testCapture?.cancel()
    }

    fun setVisible(isVisible: Boolean) {
        visible = isVisible
        if (!isVisible) {
            stopMicrophoneTest()
            endTalk()
        }
        refreshAudio()
    }

    private fun refreshAudio() {
        audio?.playback(visible, outputMuted)
    }

    fun toggleOutput() {
        outputMuted = !outputMuted
        refreshAudio()
    }

    fun changeTransmissionMode(mode: TransmissionMode) {
        endTalk()
        transmissionMode = mode
    }

    fun changeVoiceThreshold(db: Float) {
        if (voiceThreshold != db) {
            endTalk()
            voiceThreshold = db
        }
    }

    fun beginTalk(channel: ULong? = null, memberUid: String? = null) {
        if (!visible || snapshot?.reconnecting != false || snapshot?.currentChannel == null) return
        val useGate = channel == null && memberUid == null && transmissionMode == TransmissionMode.VOICE_ACTIVATION
        val gate = if (useGate) VoiceActivity(voiceThreshold) else null
        sharingMicrophone = audio?.talk(channel, memberUid, gate) == true
    }

    fun endTalk() {
        audio?.stopTalking()
        sharingMicrophone = false
    }

    fun join(channel: ULong, password: String) {
        val current = session ?: return
        if (snapshot?.reconnecting != false) return
        viewModelScope.launch {
            report {
                val failure = current.joinChannel(channel, password)
                if (session === current && failure != null) error = failure.toString()
            }
        }
    }

    fun send(scope: ChatScope, message: String) {
        val current = session ?: return
        val state = snapshot ?: return
        if (state.reconnecting || state.currentChannel == null || isSending(scope)) return
        val key = scope.draftKey()
        sends[key] = true
        viewModelScope.launch {
            try {
                report {
                    val failure = current.sendChat(scope, message, state.audioGeneration)
                    if (session === current) {
                        if (failure != null) error = failure
                        else if (draftsFor(scope) == message) editDraft(scope, "")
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
            error = failure.localizedMessage ?: "Operation failed."
        }
    }

    override fun onCleared() {
        stopMicrophoneTest()
        disconnect()
    }
}

internal fun ChatScope.draftKey(): String = when (this) {
    ChatScope.Server -> "server"
    is ChatScope.Channel -> "channel:$id"
    is ChatScope.Direct -> "direct:$uid"
}
