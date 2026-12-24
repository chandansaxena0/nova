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
 * Zero-Obstruction Stealth Automation Overlay (Nova v21.0 Apex):
 * 1) Ultra-thin 3dp outer EdgeGlowView (0% screen content obstructed).
 * 2) Sleek White Pointer Cursor (`VirtualCursorOverlay`) with 600ms idle fade-out.
 * 3) Zero top status banners and zero live speech bubble cards covering underlying apps.
 * 4) Tiny semi-transparent 28dp edge-tucked bottom-right Stop dot (`✕`) during active Autopilot / Live Control.
 * 5) Compact bottom dialog ONLY when mandatory human intervention is required (`OTP_INPUT` or `PAYMENT_HARD_STOP`).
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
                val hasHardStopSummary = NovaState.summaryCardVisible &&
                    NovaState.summaryCardIsHardStop &&
                    System.currentTimeMillis() < NovaState.summaryCardExpiresAtMs &&
                    StealthOverlayPolicy.shouldShowModal(StealthOverlayPolicy.OverlayModalKind.PAYMENT_HARD_STOP)
                val hasInputPrompt = NovaState.autopilotWaitingInputPrompt.isNotBlank() &&
                    StealthOverlayPolicy.shouldShowModal(StealthOverlayPolicy.OverlayModalKind.OTP_INPUT)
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
                    Prefs.floatingOrb(appCtx) || wantGlow || autopilotOn || liveControlOn || hasInputPrompt || hasHardStopSummary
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

        /**
         * Zero-Obstruction Stealth Policy:
         * Silent diagnostic telemetry log only — NEVER displays a floating bubble card over apps.
         */
        fun postBubble(
            context: Context,
            title: String,
            detail: String = "",
            @Suppress("UNUSED_PARAMETER") durationMs: Long = 10_000L
        ) {
            NovaState.clearBubble()
            if (title.isNotBlank()) {
                NovaState.recordAgentStep("Nova", title.take(60), "info", detail.take(120))
            }
            syncState(context)
        }

        fun postConfirm(
            context: Context,
            title: String,
            detail: String = "",
            @Suppress("UNUSED_PARAMETER") confirmLabel: String = "Confirm Send",
            @Suppress("UNUSED_PARAMETER") cancelLabel: String = "Cancel",
            onConfirm: () -> Unit,
            onCancel: () -> Unit
        ) {
            // Mandatory confirmation prompts reuse the clean bottom input/confirm dialog without blocking bubbles
            NovaState.clearBubble()
            NovaState.postInputPrompt(
                prompt = if (detail.isNotBlank()) "$title\n$detail" else title,
                inputType = "confirm",
                onInput = { reply ->
                    val low = reply.trim().lowercase()
                    if (low in setOf("no", "cancel", "nahi", "mat bhejo", "stop", "ruko")) {
                        onCancel()
                    } else {
                        onConfirm()
                    }
                },
                onCancel = onCancel
            )
            syncState(context)
        }

        fun flashTargetRect(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") rect: Rect, @Suppress("UNUSED_PARAMETER") badge: String = "", @Suppress("UNUSED_PARAMETER") durationMs: Long = 320L) {
            // Non-blocking stealth mode uses VirtualCursorOverlay pointer + ripple instead of persistent box flashes
        }

        fun flashTargetPoint(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") x: Float, @Suppress("UNUSED_PARAMETER") y: Float, @Suppress("UNUSED_PARAMETER") badge: String = "", @Suppress("UNUSED_PARAMETER") durationMs: Long = 320L) {
            // Handled cleanly by VirtualCursorOverlay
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
    private var cursorView: VirtualCursorOverlay? = null

    // Tiny edge-tucked 28dp Stop Dot (bottom-right) during active automation / live control
    private var stopDotView: TextView? = null

    // Subtle idle orb (visible ONLY when user toggles idle Floating Orb ON and automation isn't active)
    private var rootView: LinearLayout? = null
    private var orbPill: LinearLayout? = null
    private var orbWave: VoiceWaveformView? = null
    private var orbLabel: TextView? = null
    private var lp: WindowManager.LayoutParams? = null

    // Mandatory Human-Input Bottom Dialog ONLY for OTP Input or Payment/UPI Hard-Stop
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

    private val expireRunnable = Runnable {
        val now = System.currentTimeMillis()
        if (NovaState.summaryCardVisible && now >= NovaState.summaryCardExpiresAtMs) {
            NovaState.clearSummaryCard()
        }
        refreshUi()
        syncState(this@FloatingOrbService)
    }

    private val stateListener: () -> Unit = {
        refreshUi()
    }

    private fun safeAddView(windowManager: WindowManager, view: View, params: WindowManager.LayoutParams): Boolean {
        return runCatching {
            if (!view.isAttachedToWindow) {
                windowManager.addView(view, params)
            }
            true
        }.getOrDefault(false)
    }

    private fun safeUpdateLayout(windowManager: WindowManager?, view: View?, params: WindowManager.LayoutParams?) {
        if (windowManager == null || view == null || params == null) return
        if (!view.isAttachedToWindow) return
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun safeRemoveView(windowManager: WindowManager?, view: View?) {
        if (windowManager == null || view == null) return
        runCatching {
            if (view.isAttachedToWindow) {
                windowManager.removeViewImmediate(view)
            }
        }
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

        // 1. Ultra-thin 3dp outer Edge Glow Aura (0% content obscured)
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
        if (safeAddView(windowManager, glow, fullScreenParams)) {
            glowView = glow
        }

        // 2. Non-touchable White Pointer Cursor (auto-fades cleanly after 600ms idle)
        val cursor = VirtualCursorOverlay(this).apply { visibility = View.INVISIBLE }
        if (safeAddView(windowManager, cursor, fullScreenParams)) {
            cursorView = cursor
        }

        // 3. Tiny 28dp edge-tucked Stop Dot at bottom-right corner
        setupStopDot(windowManager, overlayType, density)

        // 4. Optional idle Floating Mini-Orb (never expands a text bubble)
        setupIdleOrb(windowManager, overlayType, dm.widthPixels, dm.heightPixels, density)

        // 5. Mandatory Human-Input Bottom Dialog (strictly OTP or UPI/Payment Hard-Stop)
        setupModalCards(windowManager, overlayType, dm.widthPixels, density)

        NovaState.addListener(stateListener)
        refreshUi()
    }

    private fun setupStopDot(windowManager: WindowManager, overlayType: Int, density: Float) {
        val sz = (StealthOverlayPolicy.STOP_DOT_SIZE_DP * density).toInt()
        val dotBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xB8141A17.toInt())
            setStroke((1.2f * density).toInt().coerceAtLeast(1), 0xCCB91C1C.toInt())
        }
        val dot = TextView(this).apply {
            text = "✕"
            gravity = Gravity.CENTER
            setTextColor(0xFFFEE2E2.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = dotBg
            elevation = 8 * density
            contentDescription = "Stop Nova automation"
            visibility = View.GONE
            setOnClickListener { stopAllAutopilotImmediately() }
        }
        val params = WindowManager.LayoutParams(
            sz,
            sz,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = (10 * density).toInt()
            y = (22 * density).toInt()
        }
        if (safeAddView(windowManager, dot, params)) {
            stopDotView = dot
        }
    }

    private fun setupIdleOrb(
        windowManager: WindowManager,
        overlayType: Int,
        screenWidth: Int,
        screenHeight: Int,
        density: Float
    ) {
        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24 * density
            setColor(0xD8121A17.toInt())
            setStroke((1.2f * density).toInt().coerceAtLeast(1), 0xAA2C3B31.toInt())
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        val wave = VoiceWaveformView(this).apply {
            displayMode = VoiceWaveformView.DisplayMode.MINI_ORB
            layoutParams = LinearLayout.LayoutParams((24 * density).toInt(), (20 * density).toInt())
        }
        val lbl = TextView(this).apply {
            text = "Nova"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding((5 * density).toInt(), 0, (3 * density).toInt(), 0)
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg
            elevation = 8 * density
            setPadding((10 * density).toInt(), (6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt())
            addView(wave)
            addView(lbl)
        }
        root.addView(pill)

        val defaultY = (screenHeight * 0.62f).toInt()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (12 * density).toInt()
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
                    safeUpdateLayout(windowManager, root, params)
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
        lp = params
        safeAddView(windowManager, root, params)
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
            setColor(0xF6111815.toInt())
            setStroke((1.2f * density).toInt().coerceAtLeast(1), 0xFFF59E0B.toInt())
        }
        val summaryBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20 * density
            setColor(0xF6101814.toInt())
            setStroke((1.2f * density).toInt().coerceAtLeast(1), 0xFFDC8B70.toInt())
        }
        val fieldBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12 * density
            setColor(0xFF1D2722.toInt())
            setStroke((1f * density).toInt().coerceAtLeast(1), 0xFF394B42.toInt())
        }
        val primaryBtnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12 * density
            setColor(0xFF2C3B31.toInt())
        }
        val secondaryBtnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12 * density
            setColor(0xFF26302B.toInt())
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

        // --- A. Compact Bottom OTP / Confirmation Dialog ---
        val inTitle = TextView(this).apply {
            text = "OTP Required"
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
                val typed = if (NovaState.autopilotWaitingInputType == "confirm") {
                    inEt.text?.toString()?.trim()?.ifEmpty { "confirm" }.orEmpty()
                } else {
                    inEt.text?.toString()?.trim().orEmpty()
                }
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

        // --- B. Compact Bottom UPI / Payment Hard-Stop Card ---
        val sBadge = TextView(this).apply {
            text = "SECURITY HARD-STOP · YOUR TURN"
            setTextColor(0xFFDC8B70.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val sTitle = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
        }
        val sBody = TextView(this).apply {
            setTextColor(0xFFD1D5DB.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
        }
        val sDismiss = TextView(this).apply {
            text = "Stay Here"
            background = secondaryBtnBg
            setTextColor(0xFFE5E7EB.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding((12 * density).toInt(), (7 * density).toInt(), (12 * density).toInt(), (7 * density).toInt())
            setOnClickListener {
                NovaState.clearSummaryCard()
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

        val cardW = (screenWidth * 0.92f).toInt().coerceAtMost((390 * density).toInt())
        val mParams = WindowManager.LayoutParams(
            cardW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (28 * density).toInt()
        }

        if (safeAddView(windowManager, container, mParams)) {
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
        NeuralTtsEngine.stop()
        if (NovaState.liveControlActive) {
            NovaState.setLiveControl(false, false)
            Prefs.setLiveHandsFreeMode(this, false)
            runCatching { startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_STOP_LIVE_CONTROL)) }
        }
        NovaState.setTaskProgress(false, "", "Stopped by user")
        NovaState.updateAutopilotStatus(active = false)
        NovaState.clearInputPrompt()
        NovaState.clearSummaryCard()
        NovaState.setOverlayGlow(false)
        NovaState.clearBubble()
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

            // 1. Edge-tucked 28dp Stop Dot ONLY when Autopilot / Live Control is running
            stopDotView?.visibility = if (autopilotOn || liveControlOn || NovaState.taskRunning) View.VISIBLE else View.GONE

            // 2. Idle Floating Orb ONLY when idle + user enabled Floating Orb (never obscures active app runs)
            val showIdleOrb = Prefs.floatingOrb(this) && !autopilotOn && !liveControlOn && !NovaState.taskRunning
            orbPill?.visibility = if (showIdleOrb) View.VISIBLE else View.GONE
            if (showIdleOrb) {
                orbWave?.updateFromState(NovaState.mode)
                orbLabel?.text = if (NovaState.mode == ListenMode.COMMAND_LISTENING) "Listening" else "Nova"
            }

            // 3. Mandatory Human-Input Bottom Dialog (strictly OTP_INPUT or PAYMENT_HARD_STOP)
            val promptTxt = NovaState.autopilotWaitingInputPrompt
            val showInput = promptTxt.isNotBlank() &&
                StealthOverlayPolicy.shouldShowModal(StealthOverlayPolicy.OverlayModalKind.OTP_INPUT)
            val showHardStop = !showInput &&
                NovaState.summaryCardVisible &&
                NovaState.summaryCardIsHardStop &&
                System.currentTimeMillis() < NovaState.summaryCardExpiresAtMs &&
                StealthOverlayPolicy.shouldShowModal(StealthOverlayPolicy.OverlayModalKind.PAYMENT_HARD_STOP)

            val mCont = modalContainer
            val mLp = modalLp
            if (mCont != null && mLp != null) {
                if (showInput) {
                    mCont.visibility = View.VISIBLE
                    inputCard?.visibility = View.VISIBLE
                    summaryCard?.visibility = View.GONE
                    val isConfirm = NovaState.autopilotWaitingInputType == "confirm"
                    inputTitleTv?.text = when (NovaState.autopilotWaitingInputType) {
                        "otp" -> "OTP Required — Autopilot Paused"
                        "confirm" -> "Confirmation Required"
                        else -> "Input Required — Autopilot Paused"
                    }
                    inputPromptTv?.text = promptTxt
                    inputSubmitBtn?.text = if (isConfirm) "Confirm" else "Submit & Resume"
                    if (lastInputPromptRendered != promptTxt) {
                        lastInputPromptRendered = promptTxt
                        inputEditText?.setText("")
                        inputEditText?.visibility = if (isConfirm) View.GONE else View.VISIBLE
                        inputMicBtn?.visibility = if (isConfirm) View.GONE else View.VISIBLE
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
                    val wantFlags = if (isConfirm) {
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    } else {
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    }
                    if (mLp.flags != wantFlags) {
                        mLp.flags = wantFlags
                        safeUpdateLayout(wm, mCont, mLp)
                    }
                    if (!isConfirm) inputEditText?.requestFocus()
                } else if (showHardStop) {
                    lastInputPromptRendered = ""
                    mCont.visibility = View.VISIBLE
                    inputCard?.visibility = View.GONE
                    summaryCard?.visibility = View.VISIBLE
                    summaryTitleTv?.text = NovaState.summaryCardTitle.ifBlank { "Ready for Your Payment" }
                    summaryBodyTv?.text = NovaState.summaryCardBody
                    val wantFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    if (mLp.flags != wantFlags) {
                        mLp.flags = wantFlags
                        safeUpdateLayout(wm, mCont, mLp)
                    }
                } else {
                    lastInputPromptRendered = ""
                    mCont.visibility = View.GONE
                    inputCard?.visibility = View.GONE
                    summaryCard?.visibility = View.GONE
                    val wantFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    if (mLp.flags != wantFlags) {
                        mLp.flags = wantFlags
                        safeUpdateLayout(wm, mCont, mLp)
                    }
                }
            }

            // 4. Schedule auto-expiry timers cleanly
            mainHandler.removeCallbacks(expireRunnable)
            val nextExpiry = if (showHardStop && NovaState.summaryCardExpiresAtMs != Long.MAX_VALUE) {
                NovaState.summaryCardExpiresAtMs
            } else null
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
        safeRemoveView(wm, rootView)
        safeRemoveView(wm, stopDotView)
        safeRemoveView(wm, modalContainer)
        safeRemoveView(wm, cursorView)
        safeRemoveView(wm, glowView)
        rootView = null
        stopDotView = null
        modalContainer = null
        cursorView = null
        glowView = null
        orbWave = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
