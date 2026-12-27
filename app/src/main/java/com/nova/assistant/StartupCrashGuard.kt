package com.nova.assistant

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Zero-XML emergency crash catcher & persisted last_crash.txt logger.
 * Uses pure programmatic Android framework views (no XML inflation, no Material theme,
 * no custom font lookups) so any startup or real-device crash displays visibly on screen.
 */
object StartupCrashGuard {

    private const val CRASH_FILE = "last_crash.txt"

    @Volatile
    private var installed = false

    @Volatile
    private var inHandler = false

    fun installGlobalHandler(context: Context) {
        if (installed) return
        installed = true
        val appCtx = context.applicationContext ?: context
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            if (!inHandler) {
                inHandler = true
                runCatching {
                    saveCrashTrace(appCtx, throwable, "Uncaught exception on thread '${thread.name}'")
                }
            }
            if (prev != null) {
                prev.uncaughtException(thread, throwable)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    fun crashFile(context: Context): File = File(context.filesDir, CRASH_FILE)

    fun buildCrashReportText(context: Context, stage: String, throwable: Throwable): String {
        val ts = runCatching {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())
        }.getOrDefault("unknown-time")
        val verName = runCatching { BuildConfig.VERSION_NAME }.getOrDefault("?")
        val verCode = runCatching { BuildConfig.VERSION_CODE }.getOrDefault(-1)
        val stack = runCatching { Log.getStackTraceString(throwable) }
            .getOrDefault("${throwable.javaClass.name}: ${throwable.message}")
        return buildString {
            appendLine("=== NOVA STARTUP CRASH REPORT ===")
            appendLine("Time: $ts")
            appendLine("Stage: $stage")
            appendLine("App: v$verName (code $verCode)")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine()
            append(stack)
        }
    }

    fun saveCrashTrace(context: Context, throwable: Throwable, stage: String = "MainActivity.onCreate") {
        runCatching {
            val text = buildCrashReportText(context, stage, throwable)
            crashFile(context).writeText(text, Charsets.UTF_8)
        }
    }

    fun readLastCrash(context: Context): String? =
        runCatching {
            val f = crashFile(context)
            if (!f.exists()) return null
            val text = f.readText(Charsets.UTF_8).trim()
            text.ifBlank { null }
        }.getOrNull()

    fun clearLastCrash(context: Context) {
        runCatching {
            val f = crashFile(context)
            if (f.exists()) f.delete()
        }
    }

    fun buildCrashView(
        activity: Activity,
        title: String,
        stackTraceText: String,
        onContinue: (() -> Unit)? = null
    ): View {
        val d = activity.resources?.displayMetrics?.density?.takeIf { it > 0f } ?: 2.5f
        val pad = (16 * d).toInt()
        val gap = (12 * d).toInt()

        val rootScroll = ScrollView(activity).apply {
            isFillViewport = true
            setBackgroundColor(0xFF0A0B0E.toInt())
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0A0B0E.toInt())
            setPadding(pad, (pad * 2), pad, (pad * 2))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val titleTv = TextView(activity).apply {
            text = title
            textSize = 18f
            typeface = Typeface.MONOSPACE
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(0xFFF0442E.toInt())
        }
        container.addView(titleTv)

        val infoTv = TextView(activity).apply {
            text = "Tap Copy Error below and share this trace so the crash can be fixed immediately."
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(0xFFA1A7B5.toInt())
            setPadding(0, (6 * d).toInt(), 0, gap)
        }
        container.addView(infoTv)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, gap)
        }

        val copyBtn = Button(activity).apply {
            text = "Copy Error"
            isAllCaps = false
            setBackgroundColor(0xFFF0442E.toInt())
            setTextColor(0xFFFFFFFF.toInt())
            typeface = Typeface.MONOSPACE
            setPadding(pad, (10 * d).toInt(), pad, (10 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                runCatching {
                    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Nova Crash", stackTraceText))
                    Toast.makeText(activity, "Error copied to clipboard", Toast.LENGTH_SHORT).show()
                }
            }
        }
        btnRow.addView(copyBtn)

        if (onContinue != null) {
            val retryBtn = Button(activity).apply {
                text = "Dismiss & Retry"
                isAllCaps = false
                setBackgroundColor(0xFF191C24.toInt())
                setTextColor(0xFFF4F5F7.toInt())
                typeface = Typeface.MONOSPACE
                setPadding(pad, (10 * d).toInt(), pad, (10 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (10 * d).toInt()
                }
                setOnClickListener {
                    clearLastCrash(activity)
                    onContinue()
                }
            }
            btnRow.addView(retryBtn)
        }

        container.addView(btnRow)

        val traceTv = TextView(activity).apply {
            text = stackTraceText
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(0xFFF4F5F7.toInt())
            setBackgroundColor(0xFF12141A.toInt())
            setTextIsSelectable(true)
            setPadding(pad, pad, pad, pad)
        }
        container.addView(traceTv)

        rootScroll.addView(container)
        return rootScroll
    }
}
