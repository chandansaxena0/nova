package com.nova.assistant

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application entry point (Nova v20.0 Ultimate):
 * - Applies saved Light / Auto / Dark editorial theme before any Activity renders.
 * - Pre-warms AppIndex, NovaMemoryDb chat context, and offline Vosk pack on Dispatchers.IO
 *   so MainActivity cold-starts instantaneously with zero main-thread blocking.
 */
class NovaApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        StartupCrashGuard.installGlobalHandler(this)
        runCatching { Prefs.applyThemeMode(this) }
        val appCtx = applicationContext
        appScope.launch {
            try { AppIndex(appCtx).refresh(force = true) } catch (_: Throwable) {}
            try {
                if (Prefs.saveHistory(appCtx) && GeminiClient.chatHistorySize() == 0) {
                    val recent = NovaMemoryDb.get(appCtx).getHistory(limit = 7)
                        .reversed()
                        .map { it.heard to it.reply }
                    if (recent.isNotEmpty()) GeminiClient.restoreChatHistory(recent)
                }
            } catch (_: Throwable) {}
            try {
                if (Prefs.offlineDictationSync(appCtx) && !ModelFiles.isReady(appCtx) && PhoneInfoHelper.isOnline(appCtx)) {
                    ModelFiles.ensure(appCtx)
                }
            } catch (_: Throwable) {}
        }
    }
}
