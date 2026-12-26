package com.nova.assistant

import android.Manifest
import android.animation.ValueAnimator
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
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlin.math.abs

/**
 * Nova v23.0 Tactile Companion Character & 1-Line Kinetic Subtitle Overlay (Zero AI Slop):
 * 1) Tiny Tappable Companion Character (`NovaCompanionView` — Kibo / Mochi / Sora) with 1-tap ON/OFF,
 *    squash-bounce feedback, velocity-tilt drag, and elastic spring snap to left/right edges.
 * 2) Strictly 1-Line-at-a-Time Kinetic Subtitles (`SingleLineCaptionPillView`) — old line rolls out
 *    cleanly before the next single line enters; NEVER stacks 4–5 lines.
 * 3) Permanently removes the long top AUTOPILOT/status banner and bulky routine live bubble.
 * 4) Preserves ultra-subtle 2.5dp warm vermilion edge contour, 600ms white pointer cursor,
 *    and safety-critical OTP / Payment Confirmation cards.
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
                val hasConfirm = NovaState.onBubbleConfirm != null &&
                    NovaState.liveBubbleTitle.isNotBlank() &&
                    System.currentTimeMillis() < NovaState.liveBubbleExpiresAtMs
                val hasCaption = Prefs.singleLineSubtitlesEnabled(appCtx) &&
                    NovaState.liveBubbleTitle.isNotBlank() &&
                    System.currentTimeMillis() < NovaState.liveBubbleExpiresAtMs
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
                    Prefs.floatingOrb(appCtx) || wantGlow || hasConfirm || hasCaption || autopilotOn || liveControlOn || hasInputPrompt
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
            val rawCombined = title.trim().ifEmpty { detail.trim() }
            val clean = SingleLineSubtitleSplitter.sanitizeSubtitleLine(rawCombined)
            if (clean != null && Prefs.singleLineSubtitlesEnabled(context)) {
                NovaState.postBubble(clean, "", durationMs)
                mainHandler.post {
                    activeInstance?.captionPill?.showOneLineSequence(clean)
                }
            } else if (rawCombined.isEmpty()) {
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
            NovaState.postConfirmBubble(title, detail, confirmLabel, cancelLabel, onConfirm, onCancel)
            if (Prefs.edgeGlowEnabled(context)) {
                NovaState.setOverlayGlow(true)
            }
            syncState(context)
        }

        fun flashTargetRect(context: Context, rect: Rect, badge: String = "", durationMs: Long = 320L) {
            // Kept as clean no-op in Stealth Mode to prevent yellow box clutter
        }

        fun flashTargetPoint(context: Context, x: Float, y: Float, badge: String = "", durationMs: Long = 320L) {
            // Kept as clean no-op in Stealth Mode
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
            mainHandler.post {
                activeInstance?.cursorView?.hide()
            }
        }

        fun showVoiceGrid(context: Context, items: List<Pair<Int, Rect>>) {
            mainHandler.post {
                activeInstance?.voiceGridView?.setItems(items)
            }
        }

        fun hideVoiceGrid() {
            mainHandler.post {
                activeInstance?.voiceGridView?.clearItems()
            }
        }
    }

    private var wm: WindowManager? = null
    private var glowView: EdgeGlowView? = null
    private var cursorView: VirtualCursorOverlay? = null
    private var voiceGridView: VoiceGridOverlayView? = null

    // Companion Character + 1-Line Kinetic Subtitle Dock
    private var dockRow: LinearLayout? = null
    private var companionView: NovaCompanionView? = null
    private var captionPill: SingleLineCaptionPillView? = null
    private var dockLp: WindowManager.LayoutParams? = null
    private var dockOnRight: Boolean = true
    private var snapAnimator: ValueAnimator? = null

    // Safety-Critical Modals ONLY (OTP Input & Explicit Payment/Confirm Hard-Stop)
    private var modalContainer: LinearLayout? = null
    private var modalLp: WindowManager.LayoutParams? = null
    private var confirmCard: LinearLayout? = null
    private var confirmTitleTv: TextView? = null
    private var confirmDetailTv: TextView? = null
    private var btnConfirm: TextView? = null
    private var btnCancel: TextView? = null

    private var inputCard: LinearLayout? = null
    private var inputTitleTv: TextView? = null
    private var inputPromptTv: TextView? = null
    private var inputEditText: EditText? = null
    private var inputMicBtn: TextView? = null

    private var overlaySr: SpeechRecognizer? = null
    private var lastInputPromptRendered: String = ""
    private var lastSubtitleFed: String = ""
    private var lastSummaryFed: String = ""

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

        // 1. Ultra-subtle 2.5dp Warm Craft Edge Contour + Auto-Fade White Pointer Cursor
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
        val glow = EdgeGlowView(this).apply { visibility = View.INVISIBLE }
        runCatching {
            windowManager.addView(glow, fullScreenParams)
            glowView = glow
        }
        val cursor = VirtualCursorOverlay(this).apply { visibility = View.INVISIBLE }
        runCatching {
            windowManager.addView(cursor, fullScreenParams)
            cursorView = cursor
        }
        val grid = VoiceGridOverlayView(this).apply { visibility = View.GONE }
        runCatching {
            windowManager.addView(grid, fullScreenParams)
            voiceGridView = grid
        }

        // 2. Tiny Tappable Companion Character + Strictly 1-Line Kinetic Subtitle Pill
        setupCompanionDock(windowManager, overlayType, dm.widthPixels, dm.heightPixels, density)

        // 3. Safety-Critical Modals ONLY (OTP Input & Explicit Payment/Confirm Hard-Stop)
        setupSafetyModals(windowManager, overlayType, dm.widthPixels, density)

        NovaState.addListener(stateListener)
        refreshUi()
    }

    private fun setupCompanionDock(
        windowManager: WindowManager,
        overlayType: Int,
        screenWidth: Int,
        screenHeight: Int,
        density: Float
    ) {
        val charSize = (58 * density).toInt()
        val companion = NovaCompanionView(this).apply {
            setCharacterStyle(Prefs.companionCharacter(this@FloatingOrbService))
            setDockOnRight(true)
            layoutParams = LinearLayout.LayoutParams(charSize, charSize)
        }

        val caption = SingleLineCaptionPillView(this).apply {
            onStopClick = { stopAllAutopilotImmediately(true) }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (6 * density).toInt()
            }
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            addView(caption)
            addView(companion)
        }

        val defaultY = (screenHeight * 0.66f).toInt()
        val edgeMargin = (10 * density).toInt()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenWidth - charSize - edgeMargin).coerceAtLeast(edgeMargin)
            y = defaultY
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var lastRawX = 0f
        var moved = false

        companion.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    startX = params.x
                    startY = params.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    lastRawX = ev.rawX
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    val vx = ev.rawX - lastRawX
                    lastRawX = ev.rawX
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true

                    val rowW = row.width.coerceAtLeast(charSize)
                    params.x = (startX + dx).coerceIn(edgeMargin, (screenWidth - rowW - edgeMargin).coerceAtLeast(edgeMargin))
                    params.y = (startY + dy).coerceIn((56 * density).toInt(), (screenHeight - charSize - (56 * density).toInt()).coerceAtLeast(100))
                    companion.rotation = (vx * 0.75f).coerceIn(-14f, 14f)
                    runCatching { windowManager.updateViewLayout(row, params) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    companion.animate().rotation(0f).setDuration(220L).start()
                    if (!moved && ev.actionMasked == MotionEvent.ACTION_UP) {
                        companion.triggerTapSquash()
                        if (Prefs.tactileHaptics(this)) {
                            val flag = if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
                            v.performHapticFeedback(flag)
                        }
                        handleCompanionTap()
                    } else {
                        snapDockToNearestEdge(windowManager, row, params, screenWidth, edgeMargin, charSize, density)
                    }
                    true
                }
                else -> false
            }
        }

        dockRow = row
        companionView = companion
        captionPill = caption
        dockLp = params
        runCatching { windowManager.addView(row, params) }
    }

    private fun snapDockToNearestEdge(
        windowManager: WindowManager,
        row: LinearLayout,
        params: WindowManager.LayoutParams,
        screenWidth: Int,
        edgeMargin: Int,
        charSize: Int,
        density: Float
    ) {
        val currentW = row.width.coerceAtLeast(charSize)
        val centerX = params.x + currentW / 2
        val snapRight = centerX >= screenWidth / 2
        updateDockSideOrder(snapRight, density)

        val targetX = if (snapRight) {
            (screenWidth - currentW - edgeMargin).coerceAtLeast(edgeMargin)
        } else {
            edgeMargin
        }

        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 340L
            interpolator = OvershootInterpolator(1.1f)
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                runCatching { windowManager.updateViewLayout(row, params) }
            }
            start()
        }
    }

    private fun updateDockSideOrder(onRight: Boolean, density: Float) {
        if (dockOnRight == onRight) return
        dockOnRight = onRight
        companionView?.setDockOnRight(onRight)
        val row = dockRow ?: return
        val cap = captionPill ?: return
        val comp = companionView ?: return
        row.removeAllViews()
        val lpCap = (cap.layoutParams as? LinearLayout.LayoutParams) ?: LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        if (onRight) {
            lpCap.marginStart = 0
            lpCap.marginEnd = (6 * density).toInt()
            cap.layoutParams = lpCap
            row.addView(cap)
            row.addView(comp)
        } else {
            lpCap.marginStart = (6 * density).toInt()
            lpCap.marginEnd = 0
            cap.layoutParams = lpCap
            row.addView(comp)
            row.addView(cap)
        }
    }

    private fun handleCompanionTap() {
        val autopilotOn = NovaState.autopilotActive || NovaAccessibility.agentRunning || NovaState.taskRunning
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (autopilotOn) {
            stopAllAutopilotImmediately(stopLiveControl = false)
            captionPill?.showImmediateSingleLine("Ruk gaya — bolo kya karna hai?", 1900L)
            if (hasMic && !Prefs.privacyPaused(this)) {
                runCatching {
                    ContextCompat.startForegroundService(
                        this,
                        Intent(this, ListenService::class.java).setAction(ListenService.ACTION_INTERRUPT_AND_LISTEN)
                    )
                }
            }
            return
        }

        if (hasMic && !Prefs.privacyPaused(this)) {
            if (NovaState.liveControlActive || NovaState.mode == ListenMode.COMMAND_LISTENING) {
                runCatching {
                    ContextCompat.startForegroundService(
                        this,
                        Intent(this, ListenService::class.java).setAction(ListenService.ACTION_STOP_LIVE_CONTROL)
                    )
                }
                captionPill?.hideImmediately()
            } else {
                captionPill?.showImmediateSingleLine("Haan bolo, sun raha hoon...", 2400L)
                runCatching {
                    ContextCompat.startForegroundService(
                        this,
                        Intent(this, ListenService::class.java).setAction(ListenService.ACTION_START_LIVE_CONTROL)
                    )
                }
            }
        } else {
            val launch = Intent(this, AssistActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(launch) }
        }
    }

    private fun setupSafetyModals(
        windowManager: WindowManager,
        overlayType: Int,
        screenWidth: Int,
        density: Float
    ) {
        val cardBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 22 * density
            setColor(0xF5151513.toInt())
            setStroke((1.5f * density).toInt(), 0xFFE85D35.toInt())
        }
        val fieldBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12 * density
            setColor(0xFF1F1E1C.toInt())
            setStroke((1f * density).toInt(), 0xFF3A3834.toInt())
        }
        val primaryBtnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f * density
            setColor(0xFFD94E28.toInt())
        }
        val secondaryBtnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f * density
            setColor(0xFF2B2A27.toInt())
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        // --- A. Explicit Safety Confirmation Card (Payment / Send Hard-Stop ONLY) ---
        val cTitle = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val cDetail = TextView(this).apply {
            setTextColor(0xFFD6D1C7.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, (5 * density).toInt(), 0, (10 * density).toInt())
        }
        val cCancel = TextView(this).apply {
            text = "Cancel"
            background = secondaryBtnBg
            setTextColor(0xFFEAE6DF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding((14 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
            setOnClickListener {
                val cb = NovaState.onBubbleCancel
                NovaState.clearBubble()
                cb?.invoke()
                refreshUi()
            }
        }
        val cConfirm = TextView(this).apply {
            text = "Confirm"
            background = primaryBtnBg
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding((15 * density).toInt(), (8 * density).toInt(), (15 * density).toInt(), (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (8 * density).toInt() }
            setOnClickListener {
                val cb = NovaState.onBubbleConfirm
                NovaState.clearBubble()
                cb?.invoke()
                refreshUi()
            }
        }
        val cActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(cCancel)
            addView(cConfirm)
        }
        val cCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            elevation = 16 * density
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            addView(cTitle)
            addView(cDetail)
            addView(cActions)
            visibility = View.GONE
        }

        // --- B. Interactive OTP / User Input Pause-Resume Card ---
        val inTitle = TextView(this).apply {
            text = "OTP / Input Required"
            setTextColor(0xFFE85D35.toInt())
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
            setHintTextColor(0xFF9C9890.toInt())
            setTextColor(Color.WHITE)
            background = fieldBg
            textSize = 14.5f
            setPadding((12 * density).toInt(), (9 * density).toInt(), (12 * density).toInt(), (9 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val inMic = TextView(this).apply {
            text = "Voice"
            background = secondaryBtnBg
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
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
            setTextColor(0xFFEAE6DF.toInt())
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

        container.addView(cCard)
        container.addView(iCard)

        val cardW = (screenWidth * 0.88f).toInt().coerceAtMost((350 * density).toInt())
        val mParams = WindowManager.LayoutParams(
            cardW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (104 * density).toInt()
        }

        runCatching {
            windowManager.addView(container, mParams)
            modalContainer = container
            modalLp = mParams
            confirmCard = cCard
            confirmTitleTv = cTitle
            confirmDetailTv = cDetail
            btnConfirm = cConfirm
            btnCancel = cCancel
            inputCard = iCard
            inputTitleTv = inTitle
            inputPromptTv = inPrompt
            inputEditText = inEt
            inputMicBtn = inMic
        }
    }

    private fun startOverlayVoiceInput() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            inputPromptTv?.text = "${NovaState.autopilotWaitingInputPrompt}\n(Mic permission missing — type below)"
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            inputPromptTv?.text = "${NovaState.autopilotWaitingInputPrompt}\n(Speech unavailable — type below)"
            return
        }
        runCatching { overlaySr?.destroy() }
        val sr = SpeechRecognizer.createSpeechRecognizer(this)
        overlaySr = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { inputMicBtn?.text = "Listening..." }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { inputMicBtn?.text = "Voice" }
            override fun onError(error: Int) { inputMicBtn?.text = "Voice" }
            override fun onResults(results: Bundle?) {
                inputMicBtn?.text = "Voice"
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

    private fun stopAllAutopilotImmediately(stopLiveControl: Boolean = true) {
        val cb = NovaState.onBubbleStop
        NovaAccessibility.instance?.stopAgent()
        NovaOrchestrator.cancelAutonomousRun()
        AiRouter.cancelActiveRequest()
        if (stopLiveControl && NovaState.liveControlActive) {
            NovaState.setLiveControl(false, false)
            Prefs.setLiveHandsFreeMode(this, false)
            runCatching { startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_STOP_LIVE_CONTROL)) }
        }
        NovaState.setTaskProgress(false, "", "Stopped by user")
        NovaState.updateAutopilotStatus(active = false)
        NovaState.clearInputPrompt()
        NovaState.setOverlayGlow(false)
        NovaState.clearBubble()
        cursorView?.hide()
        captionPill?.hideImmediately()
        cb?.invoke()
        syncState(this@FloatingOrbService)
    }

    private fun refreshUi() {
        mainHandler.post {
            val autopilotOn = NovaState.autopilotActive || NovaAccessibility.agentRunning
            val liveControlOn = NovaState.liveControlActive
            val isListening = NovaState.mode == ListenMode.COMMAND_LISTENING || (liveControlOn && !NovaState.liveControlPaused)
            val isSpeaking = NovaState.mode == ListenMode.SPEAKING
            val isActing = autopilotOn || NovaState.taskRunning || NovaState.mode == ListenMode.PROCESSING

            // 1. Subtle 2.5dp warm vermilion edge contour only when active
            val activeGlow = Prefs.edgeGlowEnabled(this) && (NovaState.overlayGlowActive || isListening || isSpeaking || isActing)
            glowView?.setGlowActive(activeGlow)

            // 2. Companion Character mode & style
            companionView?.setCharacterStyle(Prefs.companionCharacter(this))
            val cMode = when {
                isListening -> NovaCompanionView.CompanionMode.LISTENING
                isActing -> NovaCompanionView.CompanionMode.ACTING
                isSpeaking -> NovaCompanionView.CompanionMode.SPEAKING
                else -> NovaCompanionView.CompanionMode.IDLE
            }
            companionView?.setCompanionMode(cMode)

            // 3. Strictly 1-Line-at-a-Time Kinetic Subtitle Feed (ZERO debug noise like "Thinking" or "Autopilot Update")
            val subtitlesOn = Prefs.singleLineSubtitlesEnabled(this)
            captionPill?.setPillState(
                when {
                    isListening -> SingleLineCaptionPillView.PillState.LISTENING
                    isActing -> SingleLineCaptionPillView.PillState.ACTING
                    isSpeaking -> SingleLineCaptionPillView.PillState.SPEAKING
                    else -> SingleLineCaptionPillView.PillState.IDLE
                }
            )
            if (subtitlesOn) {
                val activeStepLine = if (NovaState.taskRunning || autopilotOn) {
                    SingleLineSubtitleSplitter.sanitizeSubtitleLine(
                        NovaState.autopilotActionLabel.ifBlank { NovaState.taskProgressSummary }
                    ).orEmpty()
                } else ""
                val bubbleLine = if (NovaState.onBubbleConfirm == null && System.currentTimeMillis() < NovaState.liveBubbleExpiresAtMs) {
                    SingleLineSubtitleSplitter.sanitizeSubtitleLine(NovaState.liveBubbleTitle).orEmpty()
                } else ""
                val summaryLine = if (NovaState.summaryCardVisible && System.currentTimeMillis() < NovaState.summaryCardExpiresAtMs) {
                    val rawSummary = NovaState.summaryCardTitle.trim().ifEmpty { NovaState.summaryCardBody.trim() }
                    SingleLineSubtitleSplitter.sanitizeSubtitleLine(rawSummary).orEmpty()
                } else ""
                val speakingLine = if (isSpeaking && NovaState.lastReply.isNotBlank()) {
                    SingleLineSubtitleSplitter.sanitizeSubtitleLine(NovaState.lastReply).orEmpty()
                } else ""
                val heardLine = if (isActing && NovaState.lastHeard.isNotBlank()) {
                    SingleLineSubtitleSplitter.sanitizeSubtitleLine(NovaState.lastHeard).orEmpty()
                } else ""

                val priorityLine = when {
                    bubbleLine.isNotEmpty() -> bubbleLine
                    speakingLine.isNotEmpty() -> speakingLine
                    activeStepLine.isNotEmpty() -> activeStepLine
                    heardLine.isNotEmpty() -> heardLine
                    else -> ""
                }

                when {
                    priorityLine.isNotEmpty() && priorityLine != lastSubtitleFed -> {
                        lastSubtitleFed = priorityLine
                        captionPill?.showOneLineSequence(priorityLine)
                    }
                    summaryLine.isNotEmpty() && summaryLine != lastSummaryFed -> {
                        lastSummaryFed = summaryLine
                        captionPill?.showOneLineSequence(summaryLine)
                        NovaState.clearSummaryCard()
                    }
                    isListening && lastSubtitleFed.isEmpty() && !autopilotOn -> {
                        captionPill?.showImmediateSingleLine("Haan bolo, sun raha hoon...", 2400L)
                    }
                    !isListening && !isSpeaking && !isActing && bubbleLine.isEmpty() && summaryLine.isEmpty() -> {
                        lastSubtitleFed = ""
                        captionPill?.hideImmediately()
                    }
                }
            } else {
                captionPill?.hideImmediately()
            }

            // 4. Safety-Critical Modals ONLY (OTP Input or Explicit Payment/Confirm Hard-Stop)
            val promptTxt = NovaState.autopilotWaitingInputPrompt
            val showInput = promptTxt.isNotBlank()
            val showConfirm = !showInput && NovaState.onBubbleConfirm != null &&
                NovaState.liveBubbleTitle.isNotBlank() &&
                System.currentTimeMillis() < NovaState.liveBubbleExpiresAtMs

            val mCont = modalContainer
            val mLp = modalLp
            if (mCont != null && mLp != null) {
                if (showInput) {
                    mCont.visibility = View.VISIBLE
                    inputCard?.visibility = View.VISIBLE
                    confirmCard?.visibility = View.GONE
                    inputTitleTv?.text = when (NovaState.autopilotWaitingInputType) {
                        "otp" -> "OTP Required — Autopilot Paused"
                        "password" -> "Password Required — Autopilot Paused"
                        "confirm" -> "Confirmation Required"
                        else -> "User Input Required"
                    }
                    inputPromptTv?.text = promptTxt
                    if (lastInputPromptRendered != promptTxt) {
                        lastInputPromptRendered = promptTxt
                        inputEditText?.setText("")
                        inputEditText?.inputType = when (NovaState.autopilotWaitingInputType) {
                            "otp" -> InputType.TYPE_CLASS_NUMBER
                            "password" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                            else -> InputType.TYPE_CLASS_TEXT
                        }
                    }
                    val wantFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    if ((mLp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0) {
                        mLp.flags = wantFlags
                        runCatching { wm?.updateViewLayout(mCont, mLp) }
                    }
                    inputEditText?.requestFocus()
                } else if (showConfirm) {
                    lastInputPromptRendered = ""
                    mCont.visibility = View.VISIBLE
                    inputCard?.visibility = View.GONE
                    confirmCard?.visibility = View.VISIBLE
                    confirmTitleTv?.text = NovaState.liveBubbleTitle
                    confirmDetailTv?.text = NovaState.liveBubbleDetail
                    confirmDetailTv?.visibility = if (NovaState.liveBubbleDetail.isNotBlank()) View.VISIBLE else View.GONE
                    btnConfirm?.text = NovaState.liveBubbleConfirmLabel.ifEmpty { "Confirm" }
                    btnCancel?.text = NovaState.liveBubbleCancelLabel.ifEmpty { "Cancel" }
                    val wantFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    if (mLp.flags != wantFlags) {
                        mLp.flags = wantFlags
                        runCatching { wm?.updateViewLayout(mCont, mLp) }
                    }
                } else {
                    lastInputPromptRendered = ""
                    mCont.visibility = View.GONE
                    inputCard?.visibility = View.GONE
                    confirmCard?.visibility = View.GONE
                    val wantFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    if (mLp.flags != wantFlags) {
                        mLp.flags = wantFlags
                        runCatching { wm?.updateViewLayout(mCont, mLp) }
                    }
                }
            }

            // 5. Auto-expiry timer
            mainHandler.removeCallbacks(expireRunnable)
            if (showConfirm && NovaState.liveBubbleExpiresAtMs != Long.MAX_VALUE) {
                val remaining = (NovaState.liveBubbleExpiresAtMs - System.currentTimeMillis()).coerceIn(400L, 120_000L)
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
        snapAnimator?.cancel()
        NovaState.removeListener(stateListener)
        runCatching { overlaySr?.destroy() }
        overlaySr = null
        runCatching { dockRow?.let { wm?.removeView(it) } }
        runCatching { modalContainer?.let { wm?.removeView(it) } }
        runCatching { cursorView?.let { wm?.removeView(it) } }
        runCatching { glowView?.let { wm?.removeView(it) } }
        runCatching { voiceGridView?.let { wm?.removeView(it) } }
        dockRow = null
        companionView = null
        captionPill = null
        modalContainer = null
        cursorView = null
        glowView = null
        voiceGridView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private class VoiceGridOverlayView(context: Context) : View(context) {
        private var items: List<Pair<Int, Rect>> = emptyList()
        private val density = context.resources.displayMetrics.density
        private val monoFont = runCatching {
            androidx.core.content.res.ResourcesCompat.getFont(context, R.font.jetbrains_mono)
        }.getOrNull() ?: Typeface.MONOSPACE

        private val cellBg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE812141A.toInt()
            style = android.graphics.Paint.Style.FILL
        }
        private val cellStroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF32384A.toInt()
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        private val accentDot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF0442E.toInt()
            style = android.graphics.Paint.Style.FILL
        }
        private val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF4F5F7.toInt()
            textSize = 11.5f * density
            typeface = Typeface.create(monoFont, Typeface.BOLD)
            textAlign = android.graphics.Paint.Align.CENTER
        }
        private val cellRect = android.graphics.RectF()

        fun setItems(newItems: List<Pair<Int, Rect>>) {
            items = newItems.take(20)
            visibility = if (items.isEmpty()) GONE else VISIBLE
            invalidate()
        }

        fun clearItems() {
            items = emptyList()
            visibility = GONE
            invalidate()
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val halfW = 15f * density
            val halfH = 12.5f * density
            val radius = 7f * density
            for ((num, rect) in items) {
                val cx = rect.exactCenterX().coerceIn(halfW + 6f, width - halfW - 6f)
                val cy = rect.exactCenterY().coerceIn(halfH + 6f, height - halfH - 6f)
                cellRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                canvas.drawRoundRect(cellRect, radius, radius, cellBg)
                canvas.drawRoundRect(cellRect, radius, radius, cellStroke)
                canvas.drawCircle(cellRect.left + 4.5f * density, cellRect.top + 4.5f * density, 2f * density, accentDot)
                val yOff = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                canvas.drawText(num.toString(), cx + 1.5f * density, yOff, textPaint)
            }
        }
    }
}
