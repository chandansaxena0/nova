package com.nova.assistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale

/**
 * Comprehensive Self-Diagnostics & Recovery Helper (Nova v13.0 Ultimate):
 * Checks Mic, Wake Engines (ONNX + Vosk + live RMS + audio source), AI Health,
 * Internet, SpeechRecognizer, Camera, Accessibility, Notifications, Battery Unrestricted,
 * Bundled/Cached Models, Encrypted SQLite DB integrity, and Device/Android SDK compatibility.
 */
object NovaDiagnostics {

    fun isServiceTrulyActive(): Boolean =
        ListenService.running && NovaState.mode != ListenMode.STOPPED

    fun isBatteryUnrestricted(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    private fun checkDbIntegrity(context: Context): String = try {
        val db = NovaMemoryDb.get(context)
        val memCount = db.getActiveMemories().size
        val kbCount = db.getKbDocuments().size
        "OK ($memCount memories, $kbCount vault docs)"
    } catch (e: Exception) {
        "ERROR (${e.message?.take(45)})"
    }

    private fun checkModelsPresence(context: Context): String {
        val wakeDir = File(context.filesDir, "wake_models")
        val hasOnnxAsset = runCatching { context.assets.list("wake")?.contains("hey_nova.onnx") == true }.getOrDefault(false)
            val hasOnnxCached = File(wakeDir, "hey_nova.onnx").exists()
        val hasVosk = ModelFiles.isReady(context)
        val offlineGguf = OfflineModelManager.installedModels(context).size
        return "ONNX=${if (hasOnnxAsset || hasOnnxCached) "OK" else "MISSING"}, Vosk=${if (hasVosk) "OK" else "NOT CACHED"}, GGUF=$offlineGguf"
    }

    fun buildDiagnosticsReport(context: Context): String {
        val running = isServiceTrulyActive()
        val wakePref = Prefs.wake(context)
        val paused = Prefs.privacyPaused(context)
        val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val camGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val overlayOk = Settings.canDrawOverlays(context)
        val batteryOk = isBatteryUnrestricted(context)
        val srOk = SpeechRecognizer.isRecognitionAvailable(context)
        val bat = PhoneInfoHelper.battery(context)

        val uptimeStr = if (running && NovaState.serviceStartedAtMs > 0L) {
            val mins = ((System.currentTimeMillis() - NovaState.serviceStartedAtMs) / 60_000L).coerceAtLeast(0L)
            "${mins}m"
        } else "0m"

        val batteryDelta = if (running && NovaState.batteryAtStartPct >= 0 && bat.percent >= 0) {
            val diff = NovaState.batteryAtStartPct - bat.percent
            if (diff >= 0) "-${diff}% since start" else "+${-diff}% (charging)"
        } else "N/A"

        val wakeEngineStr = buildString {
            append("Hey Nova (ONNX): ").append(if (NovaState.neuralWakeReady) "READY" else "OFF/INIT")
            append(" | Hi/Okay/Hello (Vosk): ").append(if (NovaState.multiPhraseWakeReady) "READY" else "LOADING/OFF")
        }

        val lastReason = NovaState.lastErrorReason.ifEmpty { Prefs.lastServiceFailure(context) }.ifEmpty { "None" }

        return buildString {
            append("Service State: ").append(
                when {
                    paused -> "PAUSED (Privacy Mode)"
                    running -> "RUNNING (${NovaState.mode.name}, uptime $uptimeStr)"
                    wakePref -> "STOPPED UNEXPECTEDLY (Wake toggle ON, service not running)"
                    else -> "STOPPED (Off)"
                }
            ).append('\n')
            append("Wake Engines: ").append(wakeEngineStr).append('\n')
            append("Models: ").append(checkModelsPresence(context)).append('\n')
            append("Triggers: ").append(NovaState.wakeTriggerCount)
            if (NovaState.lastWakePhrase.isNotEmpty()) append(" (last: ${NovaState.lastWakePhrase})")
            append(" | False Blocked: ").append(NovaState.falseTriggersBlockedCount)
            append(" | Threshold: ").append(String.format(Locale.US, "%.2f", Prefs.wakeThreshold(context)))
            append(" | Strict: ").append(if (Prefs.strictWakeVerify(context)) "ON" else "OFF").append('\n')
            append("Mic Telemetry: RMS=").append(NovaState.lastMicRms)
            append(" | Noise=").append(NovaState.noiseFloorRms)
            append(" | Source=").append(NovaState.audioSourceName)
            append(" | SpeechRec=").append(if (srOk) "OK" else "UNAVAILABLE").append('\n')
            append("Battery: ").append(bat.percent).append("% (").append(batteryDelta).append(") | Unrestricted: ")
            append(if (batteryOk) "YES" else "NO (Recommended)").append('\n')
            append("Permissions: Mic=").append(if (micGranted) "OK" else "MISSING")
            append(", Cam=").append(if (camGranted) "OK" else "ASK")
            append(", Overlay=").append(if (overlayOk) "OK" else "MISSING")
            append(", Acc=").append(if (NovaAccessibility.instance != null) "ON" else "OFF")
            append(", Notif=").append(if (NovaNotificationListener.connected) "ON" else "OFF").append('\n')
            append("Database Integrity: ").append(checkDbIntegrity(context)).append('\n')
            append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
            append(" (Android SDK ").append(Build.VERSION.SDK_INT).append(")").append('\n')
            append("Theme: ").append(Prefs.themeMode(context)).append(" | Power: ").append(Prefs.powerMode(context)).append(" | ").append(PhoneInfoHelper.memoryRamStatus(context)).append('\n')
            append("Network: ").append(PhoneInfoHelper.internetStatus(context)).append('\n')
            append(AiRouter.usageAndHealthSummary(context)).append('\n')
            append(AppHealthTracker.getTelemetrySummary(context)).append('\n')
            append("Cached Playbooks: ").append(PlaybookCacheStore.listPlaybooks(context).size).append('\n')
            append("Smart TV: ").append(if (SmartTvController.lastConnectedTv.isNotEmpty()) "${SmartTvController.lastConnectedTv} (${if (SmartTvController.lastConnectionOk) "OK" else "Offline"})" else Prefs.tvIp(context).ifEmpty { "Not paired" }).append('\n')
            append("Last Failure / Stop Reason: ").append(sanitizeDiagnosticText(lastReason)).append('\n')
            append("Last Crash Trace: ").append(getLastCrashReport(context).ifEmpty { "None" })
        }
    }

    /** Opens Vivo / iQOO / OriginOS / FuntouchOS background power or autostart settings with safe fallback. */
    fun openOemBackgroundSettings(context: Context): String {
        val candidates = listOf(
            Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")),
            Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")),
            Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")),
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        )
        for (i in candidates) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
                return "Background battery / autostart settings khol di hain."
            } catch (_: Exception) {}
        }
        return "Settings > Apps > Nova > Battery me jakar 'Unrestricted / High background power consumption' aur Autostart ON karo."
    }

    fun vivoSetupInstructions(): String =
        "Vivo / iQOO (OriginOS / FuntouchOS) Best Reliability Steps:\n\n" +
        "1. Settings > Apps > Nova > Battery > select 'Unrestricted' (or Allow high background power consumption).\n" +
        "2. Settings > Apps > Nova > Permissions > enable Autostart / Background Start.\n" +
        "3. Open Recent Apps, tap the menu above Nova, and select 'Lock' so the system doesn't clear it.\n" +
        "4. Note: Android OS still enforces microphone & Doze limits on all apps; Nova automatically recovers where permitted."

    fun sanitizeDiagnosticText(raw: String): String = raw
        .replace(Regex("(AIza[0-9A-Za-z_\\-]{15,}|sk-(?:ant-|proj-)?[0-9A-Za-z_\\-]{15,}|gsk_[0-9A-Za-z_\\-]{15,}|xai-[0-9A-Za-z_\\-]{15,}|AQ\\.[0-9A-Za-z_\\-.]{15,}|gh[pousr]_[0-9A-Za-z_]{15,}|github_pat_[0-9A-Za-z_]{15,}|hf_[0-9A-Za-z_]{15,})"), "[REDACTED_KEY]")
        .replace(Regex("(?i)(bearer\\s+)[0-9A-Za-z._\\-]{10,}"), "$1[REDACTED]")

    fun recordCrash(context: Context, t: Throwable) {
        runCatching {
            val trace = sanitizeDiagnosticText("${t::class.java.simpleName}: ${t.message.orEmpty()}\n${t.stackTraceToString().take(900)}")
            context.getSharedPreferences("nova_diag", Context.MODE_PRIVATE)
                .edit()
                .putString("last_crash_trace", trace)
                .putLong("last_crash_at_ms", System.currentTimeMillis())
                .commit()
        }
    }

    fun getLastCrashReport(context: Context): String = runCatching {
        val sp = context.getSharedPreferences("nova_diag", Context.MODE_PRIVATE)
        sp.getString("last_crash_trace", "")?.trim().orEmpty()
    }.getOrDefault("")

    fun buildSanitizedExportReport(context: Context): String {
        val report = buildDiagnosticsReport(context)
        return sanitizeDiagnosticText(
            "=== Nova v21.0 Apex Diagnostic Report ===\n" +
                "Android SDK: ${Build.VERSION.SDK_INT} (${Build.MANUFACTURER} ${Build.MODEL})\n" +
                "$report\n" +
                "Note: API keys, GitHub tokens, user memories, and private chat history are automatically excluded."
        )
    }
}
