package com.nova.assistant

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application entry point (Nova v21.0 Apex):
 * - Installs global UncaughtExceptionHandler to capture sanitized crash diagnostics cleanly.
 * - Applies saved Light / Auto / Dark editorial theme before any Activity renders.
 * - Pre-warms AppIndex, NovaMemoryDb chat context + Playbooks, and offline Vosk pack on Dispatchers.IO
 *   so MainActivity cold-starts instantaneously with zero main-thread blocking.
 */
class NovaApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val appCtx = applicationContext
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { NovaDiagnostics.recordCrash(appCtx, throwable) }
            previousHandler?.uncaughtException(thread, throwable)
        }

        Prefs.applyThemeMode(this)
        appScope.launch {
            runCatching { AppIndex(appCtx).refresh(force = true) }
            runCatching {
                if (Prefs.saveHistory(appCtx) && GeminiClient.chatHistorySize() == 0) {
                    val recent = NovaMemoryDb.get(appCtx).getHistory(limit = 7)
                        .reversed()
                        .map { it.heard to it.reply }
                    if (recent.isNotEmpty()) GeminiClient.restoreChatHistory(recent)
                }
            }
            runCatching {
                if (Prefs.offlineDictationSync(appCtx) && !ModelFiles.isReady(appCtx) && PhoneInfoHelper.isOnline(appCtx)) {
                    ModelFiles.ensure(appCtx)
                }
            }
        }
    }
}
