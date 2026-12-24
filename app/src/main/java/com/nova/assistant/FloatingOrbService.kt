package com.nova.assistant

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlin.math.abs

/**
 * Bhavishya-Grade Floating Nova Visual Overlay (Nova v18.0 Ultra Autopilot):
 * 1) Full-screen animated Rainbow/Editorial Edge Glow Aura (`EdgeGlowView`)
 * 2) Full-screen Target Highlight Box (`TargetHighlightOverlay`) pulsing around every tap/type Rect
 * 3) Compact Top `AUTOPILOT` Control Pill (`Step X • Action` + Voice Mute + Pause/Resume + Instant Stop)
 * 4) Draggable Floating Nova Orb + Live Hinglish Commentary & Confirmation Bubble
 * 5) Interactive `ask_user` OTP/Choice Pause-Resume Card (keyboard + mic) & Rich Completion Summary Card
 */
class FloatingOrbService : Service() {

    companion object {
        @Volatile var isShowing: Boolean = false
        @Volatile private var activeInstance: FloatingOrbService? = null
        private val mainHandler = Handler(Looper.getMainLooper())

        fun syncState(context: Context) {
            val appCtx = context.applicationContext
            mainHandler.post {
                val canDraw = Settings.canDrawOverlays(appCtx)
                val hasBubble = Prefs.liveBubbleEnabled(appCtx) &&
                    NovaState.liveBubbleTitle.isNotBlank() &&
                    System.currentTimeMillis() < NovaState.liveBubbleExpiresAtMs
                val hasSummary = NovaState.summaryCardVisible &&
                    System.currentTimeMillis() < NovaState.summaryCardExpiresAtMs
                val hasInputPrompt = NovaState.autopilotWaitingInputPrompt.isNotBlank()
                val autopilotOn = NovaState.autopilotActive || NovaAccessibility.agentRunning
                val liveControlOn = NovaState.liveControlActive
                val wantGlow = Prefs.edgeGlowEnabled(appCtx) && (
                    NovaState.overlayGlowActive ||
                        NovaState.taskRunning ||
                        autopilotOn ||
                        liveControlOn ||
                        NovaState.mode == ListenMode.COMMAND_LISTENING ||
                        NovaState.mode == ListenMode.PROCESSING ||
                        NovaState.mode == ListenMode.SPEAKING
                    )
                val want = canDraw && (
                    Prefs.floatingOrb(appCtx) || wantGlow || hasBubble || autopilotOn || liveControlOn || hasInputPrompt || hasSummary
                    )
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

        fun flashTargetRect(context: Context, rect: Rect, badge: String = "", durationMs: Long = 320L) {
            if (!Settings.canDrawOverlays(context)) return
            mainHandler.post {
                activeInstance?.highlightView?.flashRect(rect, badge, durationMs)
            }
        }

        fun flashTargetPoint(context: Context, x: Float, y: Float, badge: String = "", durationMs: Long = 320L) {
            val r = Rect((x - 42f).toInt(), (y - 42f).toInt(), (x + 42f).toInt(), (y + 42f).toInt())
            flashTargetRect(context, r, badge, durationMs)
        }

        fun glideCursorClick(context: Context, x: Float, y: Float, onArrived: () -> Unit = {}) {
            if (!Settings.canDrawOverlays(context)) {
                onArrived()
                return
            }
            val cv = activeInstance?.cursorView
            if (cv == null) {
                onArrived()
                return
            }
            cv.glideAndClick(x, y, onArrived)
        }

        fun glideCursorSwipe(context: Context, x1: Float, y1: Float, x2: Float, y2: Float, onDone: () -> Unit = {}) {
            if (!Settings.canDrawOverlays(context)) {
                onDone()
                return
            }
            val cv = activeInstance?.cursorView
            if (cv == null) {
                onDone()
                return
            }
            cv.glideAndSwipe(x1, y1, x2, y2, onDone)
        }

        fun hideCursor() {
            activeInstance?.cursorView?.hide()
        }
    }

    private var wm: WindowManager? = null
    private var glowView: EdgeGlowView? = null
    private var highlightView: TargetHighlightOverlay? = null
    private var cursorView: VirtualCursorOverlay? = null

    // Top Autopilot Control Pill
    private var autopilotPillView: LinearLayout? = null
    private var autopilotDotView: View? = null
    private var autopilotStatusTv: TextView? = null
    private var autopilotMuteBtn: TextView? = null
    private var autopilotPauseBtn: TextView? = null
    private var autopilotStopBtn: TextView? = null
    private var cornerStopDot: TextView? = null

    // Floating Orb + Commentary Bubble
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

    // Interactive OTP/Input Prompt & Rich Completion Summary Card
    private var modalContainer: LinearLayout? = null
    private var modalLp: WindowManager.LayoutParams? = null
    private var inputCard: LinearLayout? = null
    private var inputTitleTv: TextView? = null
    private var inputPromptTv: TextView? = null
    private var inputEditText: EditText? = null
    private var inputMicBtn: TextView? = null
    private var inputSubmitBtn: TextView? = null
    private var inputCancelBtn: TextView? = null

    private var summaryCard: LinearLayout? = null
    private var summaryTitleTv: TextView? = null
    private var summaryBodyTv: TextView? = null
    private var summaryOpenChatBtn: TextView? = null
    private var summaryDismissBtn: TextView? = null

    private var overlaySr: SpeechRecognizer? = null
    private var lastInputPromptRendered: String = ""
    private var detailExpanded: Boolean = false
    private var idleOrbY: Int = 0
    private var dockedAtTopForBubble: Boolean = false

    private val expireRunnable = Runnable {
        val now = System.currentTimeMillis()
        val bubbleExpired = NovaState.liveBubbleTitle.isNotBlank() && now >= NovaState.liveBubbleExpiresAtMs
        if (bubbleExpired && NovaState.onBubbleConfirm == null && !NovaAccessibility.agentRunning && !NovaState.taskRunning) {
            NovaState.clearBubble()
        }
        val summaryExpired = NovaState.summaryCardVisible && now >= NovaState.summaryCardExpiresAtMs
        if (summaryExpired) {
            NovaState.clearSummaryCard()
        }
        refreshUi()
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
        activeInstance = this
        NovaState.autopilotVoiceMuted = Prefs.autopilotVoiceMuted(this)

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

        // 1. Full-screen Edge Glow Aura
        val glow = EdgeGlowView(this).apply { visibility = View.INVISIBLE }
        val fullScreenParams = WindowManager.LayoutParams(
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
            windowManager.addView(glow, fullScreenParams)
            glowView = glow
        }

        // 2. Full-screen Target Highlight Overlay + White Pointer Cursor
        val highlight = TargetHighlightOverlay(this).apply { visibility = View.INVISIBLE }
        runCatching {
            windowManager.addView(highlight, fullScreenParams)
            highlightView = highlight
        }
        val cursor = VirtualCursorOverlay(this).apply { visibility = View.INVISIBLE }
        runCatching {
            windowManager.addView(cursor, fullScreenParams)
            cursorView = cursor
        }

        // 3. Compact Top AUTOPILOT Control Pill (kept hidden in Stealth Mode) + Tiny 28dp Corner Stop Dot
        setupTopAutopilotPill(windowManager, overlayType, dm.widthPixels, density)
        setupCornerStopDot(windowManager, overlayType, density)

        // 4. Draggable Orb + Live Commentary Bubble
        setupOrbAndBubble(windowManager, overlayType, dm.widthPixels, dm.heightPixels, density)

        // 5. Interactive OTP Input & Rich Summary Card
        setupModalCards(windowManager, overlayType, dm.widthPixels, density)

        NovaState.addListener(stateListener)
        refreshUi()
    }

    private fun setupCornerStopDot(
        windowManager: WindowManager,
        overlayType: Int,
        density: Float
    ) {
        val sz = (28 * density).toInt()
        val dotBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xB8141816.toInt())
            setStroke((1 * density).toInt(), 0x88FFFFFF.toInt())
        }
        val dot = TextView(this).apply {
            text = "✕"
            textSize = 12f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            background = dotBg
            visibility = View.GONE
            setOnClickListener {
                NovaAccessibility.requestStop()
                NovaState.stopLiveControl()
                NovaState.setTaskRunning(false)
                NovaState.clearBubble()
                refreshUi()
            }
        }
        val dotLp = WindowManager.LayoutParams(
            sz,
            sz,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = (12 * density).toInt()
            y = (20 * density).toInt()
        }
        runCatching {
            windowManager.addView(dot, dotLp)
            cornerStopDot = dot
        }
    }

    private fun setupTopAutopilotPill(
        windowManager: WindowManager,
        overlayType: Int,
        screenWidth: Int,
        density: Float
    ) {
        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24 * density
            setColor(0xF0121815.toInt())
            setStroke((1.5f * density).toInt(), 0xFF1DB954.toInt())
        }
        val dotBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xFF1DB954.toInt())
        }
        val ctrlBtnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12 * density
            setColor(0xFF24302A.toInt())
        }
        val stopPillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12 * density
            setColor(0xFFD32F2F.toInt())
        }

        val dot = View(this).apply {
            background = dotBg
            val sz = (9 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (7 * density).toInt() }
        }
        val statusTv = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = "AUTOPILOT"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val muteBtn = TextView(this).apply {
            background = ctrlBtnBg
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (6 * density).toInt() }
            text = if (NovaState.autopilotVoiceMuted) "🔇" else "🔊"
            setOnClickListener {
                val nextMuted = !NovaState.autopilotVoiceMuted
                NovaState.autopilotVoiceMuted = nextMuted
                Prefs.setAutopilotVoiceMuted(this@FloatingOrbService, nextMuted)
                refreshUi()
            }
        }
        val pauseBtn = TextView(this).apply {
            background = ctrlBtnBg
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding((9 * density).toInt(), (4 * density).toInt(), (9 * density).toInt(), (4 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (5 * density).toInt() }
            text = "⏸"
            setOnClickListener {
                if (NovaState.autopilotActive || NovaAccessibility.agentRunning) {
                    NovaAccessibility.instance?.togglePauseAgent()
                } else if (NovaState.liveControlActive) {
                    val nextPaused = !NovaState.liveControlPaused
                    NovaState.setLiveControl(true, nextPaused)
                    val act = if (nextPaused) ListenService.ACTION_PAUSE_LIVE_CONTROL else ListenService.ACTION_START_LIVE_CONTROL
                    runCatching { ContextCompat.startForegroundService(this@FloatingOrbService, Intent(this@FloatingOrbService, ListenService::class.java).setAction(act)) }
                }
                refreshUi()
            }
        }
        val stopBtn = TextView(this).apply {
            background = stopPillBg
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding((9 * density).toInt(), (4 * density).toInt(), (9 * density).toInt(), (4 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (5 * density).toInt() }
            text = "✕"
            setOnClickListener {
                stopAllAutopilotImmediately()
            }
        }

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg
            elevation = 14 * density
            setPadding((12 * density).toInt(), (7 * density).toInt(), (10 * density).toInt(), (7 * density).toInt())
            addView(dot)
            addView(statusTv)
            addView(muteBtn)
            addView(pauseBtn)
            addView(stopBtn)
            visibility = View.GONE
        }

        val statusBarH = resources.getIdentifier("status_bar_height", "dimen", "android")
            .takeIf { it > 0 }?.let { resources.getDimensionPixelSize(it) } ?: (28 * density).toInt()
        val maxPillW = (screenWidth * 0.92f).toInt().coerceAtMost((390 * density).toInt())
        val params = WindowManager.LayoutParams(
            maxPillW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = statusBarH + (6 * density).toInt()
        }

        runCatching {
            windowManager.addView(pill, params)
            autopilotPillView = pill
            autopilotDotView = dot
            autopilotStatusTv = statusTv
            autopilotMuteBtn = muteBtn
            autopilotPauseBtn = pauseBtn
            autopilotStopBtn = stopBtn
        }
    }

    private fun setupOrbAndBubble(
        windowManager: WindowManager,
        overlayType: Int,
        screenWidth: Int,
        screenHeight: Int,
        density: Float
    ) {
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
            typeface = Typeface.DEFAULT_BOLD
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
            typeface = Typeface.DEFAULT_BOLD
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
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (6 * density).toInt() }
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
            typeface = Typeface.DEFAULT_BOLD
            setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
            text = "Stop"
            setOnClickListener { stopAllAutopilotImmediately() }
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

        val maxCardWidth = (screenWidth * 0.72f).toInt().coerceAtMost((280 * density).toInt())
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
            layoutParams = LinearLayout.LayoutParams(
                maxCardWidth.coerceAtLeast((180 * density).toInt()),
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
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
            typeface = Typeface.DEFAULT_BOLD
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

        val defaultY = (screenHeight * 0.62f).toInt()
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
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    params.x = (startX - dx).coerceIn(0, screenWidth - 80)
                    params.y = (startY + dy).coerceIn(60, screenHeight - 120)
                    if (!dockedAtTopForBubble) idleOrbY = params.y
                    runCatching { windowManager.updateViewLayout(root, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        if (hasMic && !Prefs.privacyPaused(this)) {
                            val act = if (NovaState.liveControlActive) {
                                ListenService.ACTION_STOP_LIVE_CONTROL
                            } else {
                                ListenService.ACTION_START_LIVE_CONTROL
                            }
                            runCatching {
                                ContextCompat.startForegroundService(
                                    this,
                                    Intent(this, ListenService::class.java).setAction(act)
                                )
                            }
                        } else {
                            val launch = Intent(this, AssistActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { startActivity(launch) }
                        }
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
    }

    private fun setupModalCards(
        windowManager: WindowManager,
        overlayType: Int,
        screenWidth: Int,
        density: Float
    ) {
        val cardBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20 * density
            setColor(0xF5111815.toInt())
            setStroke((1.5f * density).toInt(), 0xFFF59E0B.toInt())
        }
        val summaryBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20 * density
            setColor(0xF5101814.toInt())
            setStroke((1.5f * density).toInt(), 0xFF1DB954.toInt())
        }
        val fieldBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12 * density
            setColor(0xFF1D2722.toInt())
            setStroke((1f * density).toInt(), 0xFF394B42.toInt())
        }
        val primaryBtnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12 * density
            setColor(0xFF1DB954.toInt())
        }
        val secondaryBtnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12 * density
            setColor(0xFF2B3731.toInt())
        }
        val micBtnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12 * density
            setColor(0xFFF59E0B.toInt())
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        // --- A. Interactive ask_user / OTP Card ---
        val inTitle = TextView(this).apply {
            text = "OTP / Input Required"
            setTextColor(0xFFFBBF24.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val inPrompt = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, (4 * density).toInt(), 0, (10 * density).toInt())
        }
        val inEt = EditText(this).apply {
            hint = "OTP ya jawab likhein..."
            setHintTextColor(0xFF94A3B8.toInt())
            setTextColor(Color.WHITE)
            background = fieldBg
            textSize = 14.5f
            setPadding((12 * density).toInt(), (9 * density).toInt(), (12 * density).toInt(), (9 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val inMic = TextView(this).apply {
            text = "🎤 Bolen"
            background = micBtnBg
            setTextColor(0xFF111827.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding((11 * density).toInt(), (9 * density).toInt(), (11 * density).toInt(), (9 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (8 * density).toInt() }
            setOnClickListener { startOverlayVoiceInput() }
        }
        val inputFieldRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(inEt)
            addView(inMic)
        }
        val inCancel = TextView(this).apply {
            text = "Cancel"
            background = secondaryBtnBg
            setTextColor(0xFFE2E8F0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding((14 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
            setOnClickListener {
                val cb = NovaState.onAutopilotUserCancel
                NovaState.clearInputPrompt()
                cb?.invoke()
                refreshUi()
            }
        }
        val inSubmit = TextView(this).apply {
            text = "Submit & Resume"
            background = primaryBtnBg
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding((14 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (8 * density).toInt() }
            setOnClickListener {
                val typed = inEt.text?.toString()?.trim().orEmpty()
                if (typed.isNotEmpty()) {
                    val cb = NovaState.onAutopilotUserInput
                    inEt.setText("")
                    NovaState.clearInputPrompt()
                    cb?.invoke(typed)
                    refreshUi()
                }
            }
        }
        val inActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, (10 * density).toInt(), 0, 0)
            addView(inCancel)
            addView(inSubmit)
        }
        val iCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            elevation = 16 * density
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            addView(inTitle)
            addView(inPrompt)
            addView(inputFieldRow)
            addView(inActions)
            visibility = View.GONE
        }

        // --- B. Rich Completion / Checkout Summary Card ---
        val sBadge = TextView(this).apply {
            text = "NOVA AUTOPILOT SUMMARY"
            setTextColor(0xFF34D399.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val sTitle = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
        }
        val sBody = TextView(this).apply {
            setTextColor(0xFFD1D5DB.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 10
            ellipsize = TextUtils.TruncateAt.END
        }
        val sDismiss = TextView(this).apply {
            text = "Dismiss"
            background = secondaryBtnBg
            setTextColor(0xFFE5E7EB.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding((12 * density).toInt(), (7 * density).toInt(), (12 * density).toInt(), (7 * density).toInt())
            setOnClickListener {
                NovaState.clearSummaryCard()
                NovaState.clearBubble()
                syncState(this@FloatingOrbService)
            }
        }
        val sOpenChat = TextView(this).apply {
            text = "Open chat"
            background = primaryBtnBg
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding((14 * density).toInt(), (7 * density).toInt(), (14 * density).toInt(), (7 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (8 * density).toInt() }
            setOnClickListener {
                val title = NovaState.summaryCardTitle
                val body = NovaState.summaryCardBody
                NovaState.clearSummaryCard()
                NovaState.clearBubble()
                NovaState.setOverlayGlow(false)
                val i = Intent(this@FloatingOrbService, MainActivity::class.java).apply {
                    putExtra("open_conversation", true)
                    putExtra("summary_title", title)
                    putExtra("summary_body", body)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                runCatching { startActivity(i) }
                syncState(this@FloatingOrbService)
            }
        }
        val sActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, (12 * density).toInt(), 0, 0)
            addView(sDismiss)
            addView(sOpenChat)
        }
        val sCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = summaryBg
            elevation = 16 * density
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            addView(sBadge)
            addView(sTitle)
            addView(sBody)
            addView(sActions)
            visibility = View.GONE
        }

        container.addView(iCard)
        container.addView(sCard)

        val cardW = (screenWidth * 0.88f).toInt().coerceAtMost((360 * density).toInt())
        val mParams = WindowManager.LayoutParams(
            cardW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (112 * density).toInt()
        }

        runCatching {
            windowManager.addView(container, mParams)
            modalContainer = container
            modalLp = mParams
            inputCard = iCard
            inputTitleTv = inTitle
            inputPromptTv = inPrompt
            inputEditText = inEt
            inputMicBtn = inMic
            inputSubmitBtn = inSubmit
            inputCancelBtn = inCancel
            summaryCard = sCard
            summaryTitleTv = sTitle
            summaryBodyTv = sBody
            summaryOpenChatBtn = sOpenChat
            summaryDismissBtn = sDismiss
        }
    }

    private fun startOverlayVoiceInput() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            inputPromptTv?.text = "${NovaState.autopilotWaitingInputPrompt}\n(Mic permission missing — please type below)"
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            inputPromptTv?.text = "${NovaState.autopilotWaitingInputPrompt}\n(Speech unavailable — please type below)"
            return
        }
        runCatching { overlaySr?.destroy() }
        val sr = SpeechRecognizer.createSpeechRecognizer(this)
        overlaySr = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                inputMicBtn?.text = "Listening..."
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                inputMicBtn?.text = "🎤 Bolen"
            }
            override fun onError(error: Int) {
                inputMicBtn?.text = "🎤 Bolen"
            }
            override fun onResults(results: Bundle?) {
                inputMicBtn?.text = "🎤 Bolen"
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (spoken.isNotBlank()) {
                    val clean = if (NovaState.autopilotWaitingInputType == "otp") {
                        spoken.filter { it.isDigit() }.ifEmpty { HinglishConverter.toHinglish(spoken) }
                    } else {
                        HinglishConverter.toHinglish(spoken)
                    }
                    inputEditText?.setText(clean)
                    val cb = NovaState.onAutopilotUserInput
                    if (cb != null && clean.isNotBlank()) {
                        NovaState.clearInputPrompt()
                        cb.invoke(clean)
                        refreshUi()
                    }
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (p.isNotBlank()) inputEditText?.setText(p)
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("hi-IN"))
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        runCatching { sr.startListening(intent) }
    }

    private fun stopAllAutopilotImmediately() {
        val cb = NovaState.onBubbleStop
        NovaAccessibility.instance?.stopAgent()
        NovaOrchestrator.cancelAutonomousRun()
        AiRouter.cancelActiveRequest()
        if (NovaState.liveControlActive) {
            NovaState.setLiveControl(false, false)
            Prefs.setLiveHandsFreeMode(this, false)
            runCatching { startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_STOP_LIVE_CONTROL)) }
        }
        NovaState.setTaskProgress(false, "", "Stopped by user")
        NovaState.updateAutopilotStatus(active = false)
        NovaState.clearInputPrompt()
        NovaState.setOverlayGlow(false)
        NovaState.clearBubble()
        highlightView?.clear()
        cursorView?.hide()
        cb?.invoke()
        syncState(this@FloatingOrbService)
    }

    private fun refreshUi() {
        mainHandler.post {
            val autopilotOn = NovaState.autopilotActive || NovaAccessibility.agentRunning
            val liveControlOn = NovaState.liveControlActive
            val activeGlow = Prefs.edgeGlowEnabled(this) && (
                NovaState.overlayGlowActive ||
                    NovaState.taskRunning ||
                    autopilotOn ||
                    liveControlOn ||
                    NovaState.mode == ListenMode.COMMAND_LISTENING ||
                    NovaState.mode == ListenMode.PROCESSING ||
                    NovaState.mode == ListenMode.SPEAKING
                )
            glowView?.setGlowActive(activeGlow)

            // 1. Zero-Obstruction Stealth Mode: NEVER show top AUTOPILOT / LIVE CONTROL banner; show tiny 28dp corner Stop dot only when active
            autopilotPillView?.visibility = View.GONE
            cornerStopDot?.visibility = if (autopilotOn || liveControlOn || NovaState.taskRunning) View.VISIBLE else View.GONE

            // 2. Update Floating Orb + Commentary Bubble
            val effMode = when {
                autopilotOn || NovaState.taskRunning -> ListenMode.PROCESSING
                liveControlOn && !NovaState.liveControlPaused -> ListenMode.COMMAND_LISTENING
                else -> NovaState.mode
            }
            orbWave?.updateFromState(effMode)
            orbLabel?.text = when {
                NovaState.autopilotWaitingInputPrompt.isNotBlank() -> "Need Input"
                NovaState.onBubbleConfirm != null -> "Confirm?"
                NovaState.autopilotPaused -> "Paused"
                autopilotOn -> "Autopilot"
                liveControlOn && NovaState.liveControlPaused -> "Paused"
                liveControlOn -> "Live"
                NovaState.taskRunning -> "Multi-Task"
                NovaState.mode == ListenMode.COMMAND_LISTENING -> "Listening"
                NovaState.mode == ListenMode.SPEAKING -> "Speaking"
                else -> "Nova"
            }

            // Stealth Mode: hide floating live bubble & orb during routine automation; show ONLY for explicit confirmation/hard-stop
            val showBubble = NovaState.onBubbleConfirm != null &&
                NovaState.liveBubbleTitle.isNotBlank() &&
                System.currentTimeMillis() < NovaState.liveBubbleExpiresAtMs
            orbPill?.visibility = if (showBubble) View.VISIBLE else View.GONE
            val card = bubbleCard
            if (card != null) {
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

                    val running = autopilotOn || NovaState.taskRunning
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

                    val topSafeY = (resources.displayMetrics.heightPixels * 0.14f).toInt()
                    val params = lp
                    val rv = rootView
                    if (params != null && rv != null && params.y > resources.displayMetrics.heightPixels * 0.34f) {
                        dockedAtTopForBubble = true
                        params.y = topSafeY
                        runCatching { wm?.updateViewLayout(rv, params) }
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

            // 3. Update Interactive OTP Input Card & Summary Card
            val promptTxt = NovaState.autopilotWaitingInputPrompt
            val showInput = promptTxt.isNotBlank()
            val showSummary = !showInput && NovaState.summaryCardVisible &&
                System.currentTimeMillis() < NovaState.summaryCardExpiresAtMs

            val mCont = modalContainer
            val mLp = modalLp
            if (mCont != null && mLp != null) {
                if (showInput) {
                    mCont.visibility = View.VISIBLE
                    inputCard?.visibility = View.VISIBLE
                    summaryCard?.visibility = View.GONE
                    inputTitleTv?.text = when (NovaState.autopilotWaitingInputType) {
                        "otp" -> "OTP Required — Autopilot Paused"
                        "confirm" -> "Confirmation Required"
                        else -> "User Input Required"
                    }
                    inputPromptTv?.text = promptTxt
                    if (lastInputPromptRendered != promptTxt) {
                        lastInputPromptRendered = promptTxt
                        inputEditText?.setText("")
                        inputEditText?.inputType = if (NovaState.autopilotWaitingInputType == "otp") {
                            InputType.TYPE_CLASS_NUMBER
                        } else {
                            InputType.TYPE_CLASS_TEXT
                        }
                        inputEditText?.hint = if (NovaState.autopilotWaitingInputType == "otp") {
                            "OTP type ya mic se bolein..."
                        } else {
                            "Apna jawab likhein..."
                        }
                    }
                    val wantFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    if ((mLp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0) {
                        mLp.flags = wantFlags
                        runCatching { wm?.updateViewLayout(mCont, mLp) }
                    }
                    inputEditText?.requestFocus()
                } else if (showSummary) {
                    lastInputPromptRendered = ""
                    mCont.visibility = View.VISIBLE
                    inputCard?.visibility = View.GONE
                    summaryCard?.visibility = View.VISIBLE
                    summaryTitleTv?.text = NovaState.summaryCardTitle.ifBlank { "Task Complete" }
                    summaryBodyTv?.text = NovaState.summaryCardBody
                    val wantFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    if (mLp.flags != wantFlags) {
                        mLp.flags = wantFlags
                        runCatching { wm?.updateViewLayout(mCont, mLp) }
                    }
                } else {
                    lastInputPromptRendered = ""
                    mCont.visibility = View.GONE
                    inputCard?.visibility = View.GONE
                    summaryCard?.visibility = View.GONE
                    val wantFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    if (mLp.flags != wantFlags) {
                        mLp.flags = wantFlags
                        runCatching { wm?.updateViewLayout(mCont, mLp) }
                    }
                }
            }

            // 4. Schedule auto-expiry timers cleanly
            mainHandler.removeCallbacks(expireRunnable)
            val nextExpiry = listOfNotNull(
                if (showBubble && NovaState.liveBubbleExpiresAtMs != Long.MAX_VALUE) NovaState.liveBubbleExpiresAtMs else null,
                if (showSummary && NovaState.summaryCardExpiresAtMs != Long.MAX_VALUE) NovaState.summaryCardExpiresAtMs else null
            ).minOrNull()
            if (nextExpiry != null) {
                val remaining = (nextExpiry - System.currentTimeMillis()).coerceIn(400L, 120_000L)
                mainHandler.postDelayed(expireRunnable, remaining + 120L)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        refreshUi()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isShowing = false
        if (activeInstance === this) activeInstance = null
        mainHandler.removeCallbacks(expireRunnable)
        NovaState.removeListener(stateListener)
        runCatching { overlaySr?.destroy() }
        overlaySr = null
        runCatching { rootView?.let { wm?.removeView(it) } }
        runCatching { autopilotPillView?.let { wm?.removeView(it) } }
        runCatching { cornerStopDot?.let { wm?.removeView(it) } }
        cornerStopDot = null
        runCatching { modalContainer?.let { wm?.removeView(it) } }
        runCatching { cursorView?.let { wm?.removeView(it) } }
        runCatching { highlightView?.let { wm?.removeView(it) } }
        runCatching { glowView?.let { wm?.removeView(it) } }
        rootView = null
        autopilotPillView = null
        modalContainer = null
        cursorView = null
        highlightView = null
        glowView = null
        orbWave = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
