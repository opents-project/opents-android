package org.opents.android

import android.app.Application
import android.media.AudioManager
import android.net.Uri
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
    private var connectionAttempt = 0
    private var session: Session? = null
    private var audio: AndroidVoice? = null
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
    var outputMuted by mutableStateOf(false)
        private set
    var sharingMicrophone by mutableStateOf(false)
        private set
    var echoCancellation by mutableStateOf(EchoCancellation.IDLE)
        private set
    private var visible = true

    init {
        viewModelScope.launch {
            report {
                bookmarks = withContext(Dispatchers.IO) { store.bookmarks() }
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
        val request = login
        val attempt = ++connectionAttempt
        active = true
        error = null
        messages = emptyList()
        whispers = emptyList()
        polling = viewModelScope.launch {
            try {
                val identity = withContext(Dispatchers.IO) { store.identity() }
                val connected = Session.withLoginOptions(
                    request.address.trim(), request.nickname.trim(), identity, BuildConfig.VERSION_NAME,
                    LoginOptions(request.password, request.channel, request.channelPassword),
                )
                session = connected
                val manager = getApplication<Application>().getSystemService(AudioManager::class.java)
                val voice = AndroidVoice(manager, connected.audio(), viewModelScope, { echoCancellation = it }) {
                    if (attempt == connectionAttempt) {
                        sharingMicrophone = false
                        error = it
                    }
                }
                audio = voice
                refreshAudio()
                while (true) {
                    val state = connected.snapshot()
                    snapshot = state
                    if (state.error != null && !state.reconnecting) {
                        error = state.error
                        break
                    }
                    if (state.reconnecting || state.currentChannel == null) endTalk()
                    val incoming = connected.takeChat()
                    if (incoming.isNotEmpty()) messages = (messages + incoming).takeLast(1000)
                    connected.takePokes(state.audioGeneration).lastOrNull()?.let { poke = it }
                    val events = voice.whisperEvents()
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
        audio?.close()
        audio = null
        session?.disconnect()
        session?.close()
        session = null
        snapshot = null
        poke = null
        sharingMicrophone = false
        active = false
    }

    fun setVisible(isVisible: Boolean) {
        visible = isVisible
        if (!isVisible) endTalk()
        refreshAudio()
    }

    private fun refreshAudio() {
        audio?.playback(visible, outputMuted)
    }

    fun toggleOutput() {
        outputMuted = !outputMuted
        refreshAudio()
    }

    fun beginTalk(channel: ULong? = null, memberUid: String? = null) {
        if (!visible || snapshot?.reconnecting != false || snapshot?.currentChannel == null) return
        sharingMicrophone = audio?.talk(channel, memberUid) == true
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

    fun send(scope: ChatScope, message: String, sent: () -> Unit) {
        val current = session ?: return
        val state = snapshot ?: return
        if (state.reconnecting || state.currentChannel == null) return
        viewModelScope.launch {
            report {
                val failure = current.sendChat(scope, message, state.audioGeneration)
                if (session === current) {
                    if (failure == null) sent() else error = failure
                }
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
        disconnect()
    }
}
