package org.opents.android

import android.app.Application
import android.content.Context

class OpenTsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        System.loadLibrary("opents_core")
        initializeTls(this)
    }

    private external fun initializeTls(context: Context)
}
