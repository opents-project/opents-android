package org.opents.android

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class OpenTsApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val sessionDisconnects = SessionDisconnects(applicationScope)
    internal val voiceSessionStatus = MutableStateFlow<VoiceSessionStatus?>(null)

    internal fun startVoiceSessionService() {
        try {
            startForegroundService(Intent(this, VoiceSessionService::class.java))
        } catch (failure: IllegalStateException) {
            android.util.Log.w("OpenTS", "Could not start the voice foreground service.", failure)
        }
    }

    internal fun stopVoiceServiceWhenIdle() {
        applicationScope.launch {
            sessionDisconnects.awaitIdle()
            if (sessionDisconnects.isIdle) {
                stopService(Intent(this@OpenTsApplication, VoiceSessionService::class.java))
            }
        }
    }

    internal val talkGroups by lazy { TalkGroups(this, applicationScope, audioDevice) }

    internal val audioDevice by lazy { AndroidAudioDevice(getSystemService(AudioManager::class.java)) }

    internal val awayPreferences by lazy {
        AwayPreferences(getSharedPreferences("away_reasons", MODE_PRIVATE))
    }

    internal val clientDiagnostics by lazy {
        val preferences = getSharedPreferences("client_diagnostics", MODE_PRIVATE)
        val key = "events_v1"
        ClientDiagnostics(preferences.getString(key, null), save = { saved ->
            preferences.edit().apply {
                if (saved == null) remove(key) else putString(key, saved)
            }.apply()
        })
    }

    override fun onCreate() {
        super.onCreate()
        System.loadLibrary("opents_core")
        initializeTls(this)
    }

    private external fun initializeTls(context: Context)
}
