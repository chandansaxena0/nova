package com.nova.assistant

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlin.math.abs

/**
 * Optional Draggable Editorial Floating Mini-Orb Bubble (Nova v15.0 Ultra).
 * Enabled ONLY when user grants Overlay permission and toggles Floating Mini-Orb ON in Settings.
 */
class FloatingOrbService : Service() {

    companion object {
        @Volatile
        var isShowing: Boolean = false
            private set

        fun syncState(context: Context) {
            val want = Prefs.floatingOrb(context) &&
                !Prefs.privacyPaused(context) &&
                Settings.canDrawOverlays(context)
            val i = Intent(context, FloatingOrbService::class.java)
            if (want) {
                runCatching { context.startService(i) }
            } else {
                runCatching { context.stopService(i) }
            }
        }
    }

    private var wm: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var orbWave: VoiceWaveformView? = null
    private var lp: WindowManager.LayoutParams? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = windowManager
        val density = resources.displayMetrics.density

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_floating_orb_pill)
            val hPad = (12 * density).toInt()
            val vPad = (7 * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
        }

        val wave = VoiceWaveformView(this).apply {
            displayMode = VoiceWaveformView.DisplayMode.MINI_ORB
            continuousIdleWave = true
        }
        orbWave = wave
        container.addView(wave, LinearLayout.LayoutParams((28 * density).toInt(), (20 * density).toInt()))

        val lbl = TextView(this).apply {
            text = "Nova"
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(this@FloatingOrbService, R.color.nova_on_surface))
            setPadding((6 * density).toInt(), 0, 0, 0)
        }
        container.addView(lbl)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (16 * density).toInt()
            y = (220 * density).toInt()
        }
        lp = params

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        container.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    moved = false
                    container.animate().scaleX(0.95f).scaleY(0.95f).setDuration(90).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) moved = true
                    params.x = startX + dx
                    params.y = startY + dy
                    runCatching { windowManager.updateViewLayout(container, params) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    container.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    if (!moved && ev.actionMasked == MotionEvent.ACTION_UP) {
                        val launch = Intent(this, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { startActivity(launch) }
                    }
                    true
                }
                else -> false
            }
        }

        rootView = container
        runCatching {
            windowManager.addView(container, params)
            isShowing = true
        }.onFailure {
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        orbWave?.updateFromState(NovaState.mode)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isShowing = false
        rootView?.let { v -> runCatching { wm?.removeView(v) } }
        rootView = null
        orbWave = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
