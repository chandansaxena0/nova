package com.nova.assistant

import android.app.Application

/**
 * Application entry point ensuring saved Light / Auto / Dark editorial theme
 * is applied before any Activity or Splash screen renders.
 */
class NovaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.applyThemeMode(this)
    }
}
