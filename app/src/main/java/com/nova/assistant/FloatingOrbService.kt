package com.nova.assistant

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Floating Nova Orb + Screen-Edge Glow Aura + Live Step/Confirmation/Summary Bubbles.
 * Gives human-like real-time visibility while Nova automates Outlook, WhatsApp, Meta AI, Websites, etc.
 */
class FloatingOrbService : Service() {

    companion object {
        @Volatile var isShowing: Boolean = false
        private val mainHandler = Handler(Looper.getMainLooper())

        fun syncState(context: Context) {
            val appCtx = context.applicationContext
            mainHandler.post {
                val canDraw = Settings.canDrawOverlays(appCtx)
                val hasBubble = Prefs.liveBubbleEnabled(appCtx) &&
                    NovaState.liveBubbleTitle.isNotBlank() &&
                    System.currentTimeMillis() < NovaState.liveBubbleExpiresAtMs
                val wantGlow = Prefs.edgeGlowEnabled(appCtx) && (
                    NovaState.overlayGlowActive ||
                        NovaState.taskRunning ||
                        NovaAccessibility.agentRunning ||
                        NovaState.mode == ListenMode.COMMAND_LISTENING ||
                        NovaState.mode == ListenMode.PROCESSING ||
                        NovaState.mode == ListenMode.SPEAKING
                    )
                val want = canDraw && (Prefs.floatingOrb(appCtx) || wantGlow || hasBubble)
                val i = Intent(appCtx, FloatingOrbService::class.java)
                if (want) {
                    runCatching { appCtx.startService(i) }
                } else {
                    runCatching { appCtx.stopService(i) }
                }
            }
        }

        fun setGlow(context: Context, active: Boolean) {
            NovaState.setOverlayGlow(active && Prefs.edgeGlowEnabled(context))
            syncState(context)
        }

        fun postBubble(
            context: Context,
            title: String,
            detail: String = "",
            durationMs: Long = 10_000L
        ) {
            if (Prefs.liveBubbleEnabled(context)) {
                NovaState.postBubble(title, detail, durationMs)
            } else {
                NovaState.clearBubble()
            }
            syncState(context)
        }

        fun postConfirm(
            context: Context,
            title: String,
            detail: String = "",
            confirmLabel: String = "Confirm Send",
            cancelLabel: String = "Cancel",
            onConfirm: () -> Unit,
            onCancel: () -> Unit
        ) {
            if (Prefs.liveBubbleEnabled(context)) {
                NovaState.postConfirmBubble(title, detail, confirmLabel, cancelLabel, onConfirm, onCancel)
            } else {
                NovaState.clearBubble()
            }
            if (Prefs.edgeGlowEnabled(context)) {
                NovaState.setOverlayGlow(true)
            }
            syncState(context)
        }
    }

    private var wm: WindowManager? = null
    private var glowView: EdgeGlowView? = null
    private var rootView: LinearLayout? = null
    private var orbPill: LinearLayout? = null
    private var orbWave: VoiceWaveformView? = null
    private var orbLabel: TextView? = null
    private var bubbleCard: LinearLayout? = null
    private var bubbleTitleView: TextView? = null
    private var bubbleDetailView: TextView? = null
    private var bubbleActionsRow: LinearLayout? = null
    private var btnConfirm: TextView? = null
    private var btnCancel: TextView? = null
    private var btnStop: TextView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var detailExpanded: Boolean = false
    private var idleOrbY: Int = 0
    private var dockedAtTopForBubble: Boolean = false

    private val expireRunnable = Runnable {
        val expired = NovaState.liveBubbleTitle.isNotBlank() &&
            System.currentTimeMillis() >= NovaState.liveBubbleExpiresAtMs
        if (expired && NovaState.onBubbleConfirm == null && !NovaAccessibility.agentRunning && !NovaState.taskRunning) {
            NovaState.clearBubble()
        } else {
            refreshUi()
        }
        syncState(this@FloatingOrbService)
    }

    private val stateListener: () -> Unit = {
        refreshUi()
    }

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        isShowing = true
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = windowManager
        val dm = resources.displayMetrics
        val density = dm.density
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // 1. Full-screen non-touchable animated Edge Glow Aura (INVISIBLE initially so WindowManager lays out bounds)
        val glow = EdgeGlowView(this).apply { visibility = View.INVISIBLE }
        val glowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        runCatching {
            windowManager.addView(glow, glowParams)
            glowView = glow
        }

        // 2. Floating Bubble + Draggable Orb HUD
        val bubbleBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 18 * density
            setColor(0xEB101715.toInt())
            setStroke((1.5f * density).toInt(), 0xFF1DB954.toInt())
        }
        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 26 * density
            setColor(0xEA121A17.toInt())
            setStroke((1.5f * density).toInt(), 0xFF00E5FF.toInt())
        }
        val confirmBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14 * density
            setColor(0xFF1DB954.toInt())
        }
        val cancelBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14 * density
            setColor(0xFF323C38.toInt())
        }
        val stopBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14 * density
            setColor(0xFFD32F2F.toInt())
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }

        val titleTv = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        val detailTv = TextView(this).apply {
            setTextColor(0xFFCFD8DC.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 8
            setPadding(0, (4 * density).toInt(), 0, 0)
            visibility = View.GONE
        }
        val confirmBtn = TextView(this).apply {
            background = confirmBg
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding((12 * density).toInt(), (6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt())
            text = "Confirm Send"
            setOnClickListener {
                val cb = NovaState.onBubbleConfirm
                NovaState.clearBubble()
                cb?.invoke()
                refreshUi()
            }
        }
        val cancelBtn = TextView(this).apply {
            background = cancelBg
            setTextColor(0xFFE0E0E0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((10 * density).toInt(), (6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt())
            text = "Cancel"
            val lpBtn = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (6 * density).toInt() }
            layoutParams = lpBtn
            setOnClickListener {
                val cb = NovaState.onBubbleCancel
                NovaState.clearBubble()
                cb?.invoke()
                refreshUi()
            }
        }
        val stopBtn = TextView(this).apply {
            background = stopBg
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
            text = "Stop"
            setOnClickListener {
                val cb = NovaState.onBubbleStop
                NovaAccessibility.instance?.stopAgent()
                NovaOrchestrator.cancelAutonomousRun()
                NovaState.setTaskProgress(false, "", "Stopped by user")
                NovaState.setOverlayGlow(false)
                NovaState.clearBubble()
                cb?.invoke()
                syncState(this@FloatingOrbService)
            }
        }
        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, (8 * density).toInt(), 0, 0)
            addView(confirmBtn)
            addView(cancelBtn)
            addView(stopBtn)
            visibility = View.GONE
        }

        val maxCardWidth = (dm.widthPixels * 0.72f).toInt().coerceAtMost((280 * density).toInt())
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bubbleBg
            elevation = 10 * density
            val padH = (13 * density).toInt()
            val padV = (9 * density).toInt()
            setPadding(padH, padV, padH, padV)
            addView(titleTv)
            addView(detailTv)
            addView(actionsRow)
            visibility = View.GONE
            val cardLp = LinearLayout.LayoutParams(
                maxCardWidth.coerceAtLeast((180 * density).toInt()),
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
            layoutParams = cardLp
            setOnClickListener {
                if (NovaState.liveBubbleDetail.isNotBlank()) {
                    detailExpanded = !detailExpanded
                    refreshUi()
                } else if (NovaState.onBubbleConfirm == null && !NovaAccessibility.agentRunning && !NovaState.taskRunning) {
                    NovaState.clearBubble()
                    syncState(this@FloatingOrbService)
                }
            }
        }

        val wave = VoiceWaveformView(this).apply {
            displayMode = VoiceWaveformView.DisplayMode.MINI_ORB
            layoutParams = LinearLayout.LayoutParams((28 * density).toInt(), (24 * density).toInt())
        }
        val lbl = TextView(this).apply {
            text = "Nova"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding((6 * density).toInt(), 0, (4 * density).toInt(), 0)
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg
            elevation = 12 * density
            val hPad = (11 * density).toInt()
            val vPad = (7 * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            addView(wave)
            addView(lbl)
        }

        root.addView(pill)
        root.addView(card)

        val defaultY = (dm.heightPixels * 0.62f).toInt()
        idleOrbY = defaultY
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (14 * density).toInt()
            y = defaultY
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        pill.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > 10 || kotlin.math.abs(dy) > 10) moved = true
                    params.x = (startX - dx).coerceIn(0, dm.widthPixels - 80)
                    params.y = (startY + dy).coerceIn(60, dm.heightPixels - 120)
                    if (!dockedAtTopForBubble) idleOrbY = params.y
                    runCatching { windowManager.updateViewLayout(root, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val launch = Intent(this, AssistActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { startActivity(launch) }
                    }
                    true
                }
                else -> false
            }
        }

        rootView = root
        orbPill = pill
        orbWave = wave
        orbLabel = lbl
        bubbleCard = card
        bubbleTitleView = titleTv
        bubbleDetailView = detailTv
        bubbleActionsRow = actionsRow
        btnConfirm = confirmBtn
        btnCancel = cancelBtn
        btnStop = stopBtn
        lp = params
        runCatching { windowManager.addView(root, params) }

        NovaState.addListener(stateListener)
        refreshUi()
    }

    private fun refreshUi() {
        mainHandler.post {
            val activeGlow = Prefs.edgeGlowEnabled(this) && (
                NovaState.overlayGlowActive ||
                    NovaState.taskRunning ||
                    NovaAccessibility.agentRunning ||
                    NovaState.mode == ListenMode.COMMAND_LISTENING ||
                    NovaState.mode == ListenMode.PROCESSING ||
                    NovaState.mode == ListenMode.SPEAKING
                )
            glowView?.setGlowActive(activeGlow)

            val effMode = when {
                NovaAccessibility.agentRunning || NovaState.taskRunning -> ListenMode.PROCESSING
                else -> NovaState.mode
            }
            orbWave?.updateFromState(effMode)
            orbLabel?.text = when {
                NovaState.onBubbleConfirm != null -> "Confirm?"
                NovaAccessibility.agentRunning -> "Working"
                NovaState.taskRunning -> "Multi-Task"
                NovaState.mode == ListenMode.COMMAND_LISTENING -> "Listening"
                NovaState.mode == ListenMode.SPEAKING -> "Speaking"
                else -> "Nova"
            }

            val showBubble = Prefs.liveBubbleEnabled(this) &&
                NovaState.liveBubbleTitle.isNotBlank() &&
                System.currentTimeMillis() < NovaState.liveBubbleExpiresAtMs
            orbPill?.visibility = if (Prefs.floatingOrb(this) || showBubble) View.VISIBLE else View.GONE
            val card = bubbleCard ?: return@post
            if (showBubble) {
                card.visibility = View.VISIBLE
                bubbleTitleView?.text = NovaState.liveBubbleTitle
                val hasDetail = NovaState.liveBubbleDetail.isNotBlank()
                val confirmMode = NovaState.onBubbleConfirm != null
                if (hasDetail && (detailExpanded || confirmMode)) {
                    bubbleDetailView?.text = NovaState.liveBubbleDetail
                    bubbleDetailView?.visibility = View.VISIBLE
                } else if (hasDetail) {
                    bubbleDetailView?.text = "Tap to view details ▾"
                    bubbleDetailView?.visibility = View.VISIBLE
                } else {
                    bubbleDetailView?.visibility = View.GONE
                }

                val running = NovaAccessibility.agentRunning || NovaState.taskRunning
                if (confirmMode || running) {
                    bubbleActionsRow?.visibility = View.VISIBLE
                    btnConfirm?.visibility = if (confirmMode) View.VISIBLE else View.GONE
                    btnCancel?.visibility = if (confirmMode) View.VISIBLE else View.GONE
                    btnConfirm?.text = NovaState.liveBubbleConfirmLabel.ifEmpty { "Confirm Send" }
                    btnCancel?.text = NovaState.liveBubbleCancelLabel.ifEmpty { "Cancel" }
                    btnStop?.visibility = if (!confirmMode && running) View.VISIBLE else View.GONE
                } else {
                    bubbleActionsRow?.visibility = View.GONE
                }

                val topSafeY = (resources.displayMetrics.heightPixels * 0.12f).toInt()
                val params = lp
                val rv = rootView
                if (params != null && rv != null && params.y > resources.displayMetrics.heightPixels * 0.34f) {
                    dockedAtTopForBubble = true
                    params.y = topSafeY
                    runCatching { wm?.updateViewLayout(rv, params) }
                }

                mainHandler.removeCallbacks(expireRunnable)
                val remaining = (NovaState.liveBubbleExpiresAtMs - System.currentTimeMillis()).coerceIn(500L, 120_000L)
                if (NovaState.liveBubbleExpiresAtMs != Long.MAX_VALUE) {
                    mainHandler.postDelayed(expireRunnable, remaining + 120L)
                }
            } else {
                card.visibility = View.GONE
                detailExpanded = false
                if (dockedAtTopForBubble) {
                    dockedAtTopForBubble = false
                    val params = lp
                    val rv = rootView
                    if (params != null && rv != null) {
                        params.y = idleOrbY
                        runCatching { wm?.updateViewLayout(rv, params) }
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        refreshUi()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isShowing = false
        mainHandler.removeCallbacks(expireRunnable)
        NovaState.removeListener(stateListener)
        runCatching { rootView?.let { wm?.removeView(it) } }
        runCatching { glowView?.let { wm?.removeView(it) } }
        rootView = null
        glowView = null
        orbWave = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
