package org.opents.android

import android.app.Application
import android.content.Context
import android.media.AudioManager

class OpenTsApplication : Application() {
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
