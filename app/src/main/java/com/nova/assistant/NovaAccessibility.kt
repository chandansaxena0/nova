package com.nova.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Nova v18.0 Ultra Autopilot Accessibility Operator:
 * - Indexed Screen Graph ([n1], [n2], ...) + Android 11+ takeScreenshot() Vision Fallback
 * - 45-step Observe -> Think -> Act -> Verify state machine with dynamic settle waiting
 * - Sponsored Ad & Popup Immunity + No-Results pivoting + Stuck recovery
 * - Target Highlight Box (#F59E0B), Top AUTOPILOT Control Pill (Pause/Resume/Mute/Stop), Summary Card
 * - Human-in-the-loop ask_user OTP Pause/Resume & Hard Security Stop on UPI PIN / Payment / Passwords
 */
class NovaAccessibility : AccessibilityService() {

    companion object {
        const val MAX_AGENT_STEPS = 45

        @Volatile
        var instance: NovaAccessibility? = null

        @Volatile
        var agentRunning: Boolean = false

        @Volatile
        private var lastVisionForceStep: Boolean = false

        private val liveCorrectionQueue = java.util.concurrent.ConcurrentLinkedQueue<String>()

        private val payApps = listOf("paytm", "phonepe", "paisa", "bhim", "bank", "upi", "razorpay")

        private val adActionLabels = setOf(
            "skip ad", "skip ads", "skip video", "skip", "close ad", "dismiss ad", "no thanks",
            "not now", "maybe later", "skip for now", "continue to app", "yay!", "yay", "close"
        )

        /** Identifies UI elements that dismiss ads, promotional interstitials, or cookie popups. */
        fun isAdOrDismissLabel(label: String, viewId: String = ""): Boolean {
            val l = label.trim().lowercase(Locale.ROOT)
            val id = viewId.trim().lowercase(Locale.ROOT)
            if (id.contains("ad_skip") || id.contains("skip_ad") || id.contains("ad_close") ||
                id.contains("close_ad") || id.contains("interstitial_close") || id.contains("dismiss_ad") ||
                id.contains("skip_button")
            ) return true
            if (l in adActionLabels) return true
            if (l.startsWith("skip ad") || l.startsWith("close ad")) return true
            return false
        }
    }

    private class Snap(
        val pkg: String,
        val text: String,
        val nodes: List<AccessibilityNodeInfo>,
        val fingerprint: Int
    )

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var agentStop = false
    @Volatile private var agentPaused = false
    @Volatile private var pendingConfirmSignal: Boolean? = null
    @Volatile private var pendingUserInputValue: String? = null
    @Volatile private var pendingUserInputCancelled: Boolean = false
    private var lastVisionShotMs: Long = 0L

    private var agentTts: TextToSpeech? = null
    @Volatile private var agentTtsReady: Boolean = false
    private var lastSpokenText: String = ""
    private var lastSpokenAtMs: Long = 0L

    private var volDownLongPressFired = false
    private val volDownLongPressRunnable = Runnable {
        volDownLongPressFired = true
        if (!Prefs.privacyPaused(this@NovaAccessibility)) {
            runCatching {
                ContextCompat.startForegroundService(
                    this@NovaAccessibility,
                    Intent(this@NovaAccessibility, ListenService::class.java)
                        .setAction(ListenService.ACTION_INTERRUPT_AND_LISTEN)
                )
            }.onFailure {
                runCatching {
                    startActivity(Intent(this@NovaAccessibility, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        initAgentTts()
    }

    private fun initAgentTts() {
        if (agentTts != null) return
        runCatching {
            agentTts = TextToSpeech(applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    agentTtsReady = true
                    agentTts?.language = if (Prefs.replyLanguage(applicationContext) == "english") {
                        Locale("en", "IN")
                    } else {
                        Locale("hi", "IN")
                    }
                    agentTts?.setSpeechRate(Prefs.ttsSpeed(applicationContext))
                }
            }
        }
    }

    private fun speakProgressNonBlocking(ctx: Context, rawText: String, force: Boolean = false) {
        val text = MarkdownFormatter.stripForSpeech(rawText).trim()
        if (text.isBlank()) return
        if (!force && (NovaState.autopilotVoiceMuted || Prefs.autopilotVoiceMuted(ctx))) return
        val am = runCatching { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }.getOrNull()
        val fgPkg = runCatching { rootInActiveWindow?.packageName?.toString().orEmpty() }.getOrDefault("")
        if (!force && NeuralTtsEngine.shouldAutoMuteForMedia(am?.isMusicActive == true, fgPkg, Prefs.autoMuteTtsOnMedia(ctx))) {
            NovaState.autopilotVoiceMuted = true
            return
        }
        val now = System.currentTimeMillis()
        if (!force && text.equals(lastSpokenText, ignoreCase = true) && now - lastSpokenAtMs < 6000L) return
        if (!force && now - lastSpokenAtMs < 2400L) return
        lastSpokenText = text
        lastSpokenAtMs = now

        NeuralTtsEngine.speakOrFallback(
            context = ctx,
            rawText = text,
            fallbackToSystemTts = { clean ->
                if (ListenService.running) {
                    runCatching {
                        ctx.startService(
                            Intent(ctx, ListenService::class.java)
                                .setAction(ListenService.ACTION_SPEAK_ALERT)
                                .putExtra("message", clean)
                        )
                    }
                } else {
                    main.post {
                        if (!agentTtsReady) initAgentTts()
                        if (agentTtsReady) {
                            runCatching {
                                agentTts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "autopilot-${System.currentTimeMillis()}")
                            }
                        }
                    }
                }
            },
            onComplete = {}
        )
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        runCatching { agentTts?.stop(); agentTts?.shutdown() }
        agentTts = null
        agentTtsReady = false
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        // Instant Zero-Clutter Emergency Stop on Hardware Volume-Down press while Autopilot/Live Control runs
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
            (agentRunning || NovaState.autopilotActive || NovaState.liveControlActive)
        ) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                stopAgent()
                if (NovaState.liveControlActive) {
                    NovaState.setLiveControl(false, false)
                    Prefs.setLiveHandsFreeMode(this, false)
                    runCatching { startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_STOP_LIVE_CONTROL)) }
                }
                NovaOrchestrator.cancelAutonomousRun()
                AiRouter.cancelActiveRequest()
                NeuralTtsEngine.stop()
                FloatingOrbService.hideCursor()
                FloatingOrbService.syncState(this)
            }
            return true
        }
        if (!Prefs.volumeTriggerEnabled(this) || Prefs.privacyPaused(this)) {
            return super.onKeyEvent(event)
        }
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) {
                        volDownLongPressFired = false
                        main.removeCallbacks(volDownLongPressRunnable)
                        main.postDelayed(volDownLongPressRunnable, 580L)
                    }
                    return volDownLongPressFired
                }
                KeyEvent.ACTION_UP -> {
                    main.removeCallbacks(volDownLongPressRunnable)
                    val consumed = volDownLongPressFired
                    volDownLongPressFired = false
                    return consumed
                }
            }
        }
        return super.onKeyEvent(event)
    }

    private fun say(msg: String) {
        main.post { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
    }

    fun playFirstYoutubeVideo() {
        pollClick(14000, 2200, { root ->
            val pkg = root.packageName?.toString() ?: ""
            if (pkg != "com.google.android.youtube") return@pollClick null
            findNode(root) { n ->
                val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                d.contains("play video") || (d.contains("minute") && d.contains("views") && n.isClickable)
            }
        }) { ok ->
            if (!ok) say("YouTube results khul gaye hain, pasand ka video tap kar lo.")
        }
    }

    fun sendWhatsApp() {
        pollClick(12000, 2200, { root ->
            val pkg = root.packageName?.toString() ?: ""
            if (!pkg.startsWith("com.whatsapp")) null
            else {
                root.findAccessibilityNodeInfosByViewId("$pkg:id/send")?.firstOrNull()
                    ?: findNode(root) { it.contentDescription?.toString()?.equals("send", true) == true }
            }
        }) { ok ->
            if (!ok) say("Message type ho gaya hai, Send button tap kar do.")
        }
    }

    private fun pollClick(
        timeoutMs: Long,
        startDelay: Long,
        finder: (AccessibilityNodeInfo) -> AccessibilityNodeInfo?,
        onResult: (Boolean) -> Unit = {}
    ) {
        val t0 = System.currentTimeMillis()
        val r = object : Runnable {
            override fun run() {
                val root = rootInActiveWindow
                val hit = if (root != null) finder(root) else null
                if (hit != null) {
                    onResult(click(hit))
                    return
                }
                if (System.currentTimeMillis() - t0 > timeoutMs) {
                    onResult(false)
                    return
                }
                main.postDelayed(this, 650)
            }
        }
        main.postDelayed(r, startDelay)
    }

    /** Returns a privacy-filtered readable snapshot of visible UI elements (skips password fields). */
    fun captureReadableScreen(): String? =
        UiScreenMapper.captureLiveScreen(this)?.graph?.promptText ?: snapshot()?.text

    fun pauseAgent() {
        if (!agentRunning) return
        agentPaused = true
        NovaState.updateAutopilotStatus(active = true, paused = true, actionLabel = "Paused")
        FloatingOrbService.syncState(this)
    }

    fun resumeAgent() {
        if (!agentRunning) return
        agentPaused = false
        NovaState.updateAutopilotStatus(active = true, paused = false, actionLabel = "Resuming...")
        FloatingOrbService.syncState(this)
    }

    fun togglePauseAgent() {
        if (agentPaused) resumeAgent() else pauseAgent()
    }

    /** Injects a live mid-task spoken correction directly into the running Autopilot loop without restarting. */
    fun injectLiveUserCorrection(rawCorrection: String) {
        if (!agentRunning) return
        val repaired = VoiceIntentRepair.repair(rawCorrection).repaired
        if (repaired.isBlank()) return
        liveCorrectionQueue.add(repaired)
        FloatingOrbService.postBubble(applicationContext, "Voice Course-Correction", repaired.take(80), 6500L)
        NovaState.recordAgentStep("Autopilot", "voice_correction", "ok", repaired.take(80))
    }

    /** Sub-second (<350ms) local screen action executor driven by [FastScreenCommander] + white [VirtualCursorOverlay]. */
    fun executeFastAction(action: FastScreenCommander.FastAction, live: UiScreenMapper.LiveCapture?): String? {
        val ctx = applicationContext
        val dm = resources.displayMetrics
        val sw = dm.widthPixels.toFloat()
        val sh = dm.heightPixels.toFloat()
        when (action) {
            is FastScreenCommander.FastAction.Scroll -> {
                val (x1, y1, x2, y2) = when (action.direction.lowercase(Locale.ROOT)) {
                    "up" -> listOf(sw * 0.5f, sh * 0.30f, sw * 0.5f, sh * 0.74f)
                    "left" -> listOf(sw * 0.80f, sh * 0.50f, sw * 0.20f, sh * 0.50f)
                    "right" -> listOf(sw * 0.20f, sh * 0.50f, sw * 0.80f, sh * 0.50f)
                    else -> listOf(sw * 0.5f, sh * 0.74f, sw * 0.5f, sh * 0.30f)
                }
                FloatingOrbService.glideCursorSwipe(ctx, x1, y1, x2, y2) {
                    val accOk = when (action.direction.lowercase(Locale.ROOT)) {
                        "up" -> live?.nodeLookup?.values?.firstOrNull { it.isScrollable }
                            ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true
                        "down" -> live?.nodeLookup?.values?.firstOrNull { it.isScrollable }
                            ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
                        else -> false
                    }
                    if (!accOk) swipeDirection(action.direction)
                }
                return "Scrolling ${action.direction}."
            }
            is FastScreenCommander.FastAction.GlobalNav -> {
                val ok = when (action.actionName) {
                    "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                    "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                    else -> performGlobalAction(GLOBAL_ACTION_BACK)
                }
                return if (ok) "Done: ${action.actionName}." else null
            }
            FastScreenCommander.FastAction.OpenCamera -> {
                val camIntent = Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return if (runCatching { ctx.startActivity(camIntent) }.isSuccess) "Camera khol diya." else null
            }
            is FastScreenCommander.FastAction.ClickPhoto -> {
                val idxNode = action.nodeId?.let { live?.graph?.findNode(it) }
                val accNode = idxNode?.let { live?.nodeLookup?.get(it.id) }
                val tx = idxNode?.cx?.toFloat() ?: (sw * 0.50f)
                val ty = idxNode?.cy?.toFloat() ?: (sh * 0.84f)
                FloatingOrbService.glideCursorClick(ctx, tx, ty) {
                    if (accNode != null) click(accNode) else tap(tx, ty)
                }
                return "Photo click kar raha hoon."
            }
            is FastScreenCommander.FastAction.OpenCameraPhoto -> {
                val idxNode = action.nodeId?.let { live?.graph?.findNode(it) }
                val accNode = idxNode?.let { live?.nodeLookup?.get(it.id) }
                val tx = idxNode?.cx?.toFloat() ?: (sw * 0.18f)
                val ty = idxNode?.cy?.toFloat() ?: (sh * 0.84f)
                FloatingOrbService.glideCursorClick(ctx, tx, ty) {
                    if (accNode != null) click(accNode) else tap(tx, ty)
                }
                return "Photo khol raha hoon."
            }
            is FastScreenCommander.FastAction.TapProfileTab -> {
                val idxNode = live?.graph?.findNode(action.nodeId) ?: return null
                val accNode = live.nodeLookup[idxNode.id]
                FloatingOrbService.glideCursorClick(ctx, idxNode.cx.toFloat(), idxNode.cy.toFloat()) {
                    if (accNode != null) click(accNode) else tap(idxNode.cx.toFloat(), idxNode.cy.toFloat())
                }
                return "Profile khol raha hoon."
            }
            is FastScreenCommander.FastAction.TapVisibleTarget -> {
                val idxNode = live?.graph?.findNode(action.nodeId) ?: return null
                val accNode = live.nodeLookup[idxNode.id]
                FloatingOrbService.glideCursorClick(ctx, idxNode.cx.toFloat(), idxNode.cy.toFloat()) {
                    if (accNode != null) click(accNode) else tap(idxNode.cx.toFloat(), idxNode.cy.toFloat())
                }
                return "Opening ${action.label}."
            }
            is FastScreenCommander.FastAction.AutoPickDualApp -> {
                val idxNode = live?.graph?.findNode(action.nodeId) ?: return null
                val accNode = live.nodeLookup[idxNode.id]
                FloatingOrbService.glideCursorClick(ctx, idxNode.cx.toFloat(), idxNode.cy.toFloat()) {
                    if (accNode != null) click(accNode) else tap(idxNode.cx.toFloat(), idxNode.cy.toFloat())
                }
                return "${action.appLabel} select kar diya."
            }
        }
    }

    fun submitUserInput(value: String) {
        pendingUserInputValue = value.trim()
        pendingUserInputCancelled = false
        NovaState.clearInputPrompt()
        FloatingOrbService.syncState(this)
    }

    fun cancelUserInput() {
        pendingUserInputValue = null
        pendingUserInputCancelled = true
        NovaState.clearInputPrompt()
        FloatingOrbService.syncState(this)
    }

    fun stopAgent() {
        agentStop = true
        agentPaused = false
        pendingConfirmSignal = false
        pendingUserInputCancelled = true
        agentRunning = false
        NovaState.updateAutopilotStatus(active = false)
        NovaState.clearInputPrompt()
        NovaState.setOverlayGlow(false)
        FloatingOrbService.syncState(this)
    }

    fun startAgent(
        goal: String,
        key: String,
        model: String,
        provider: String = Prefs.aiProvider(this),
        customBaseUrl: String = Prefs.customAiBaseUrl(this),
        initialAppHint: String = "",
        extraContext: String = "",
        subGoals: List<String> = emptyList(),
        initialSpeech: String = "",
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        if (agentRunning) {
            say("Pehla kaam abhi chal raha hai.")
            FloatingOrbService.postBubble(this, "Pehla kaam chal raha hai...", goal.take(70), 4000L)
            onComplete?.invoke(false, "Pehla kaam abhi chal raha hai.")
            return
        }
        if (SensitiveActionGuard.isHardBlockedGoal(goal)) {
            val msg = "Paise transfer, UPI PIN, password, CVV ya factory reset jaise kaam safety ke liye Nova nahi karta."
            say(msg)
            FloatingOrbService.postBubble(this, "Security Hard-Stop", msg, 6000L)
            onComplete?.invoke(false, msg)
            return
        }

        agentRunning = true
        agentStop = false
        agentPaused = false
        pendingConfirmSignal = null
        pendingUserInputValue = null
        pendingUserInputCancelled = false

        val appCtx = applicationContext
        NovaState.clearSummaryCard()
        NovaState.clearInputPrompt()
        NovaState.autopilotVoiceMuted = Prefs.autopilotVoiceMuted(appCtx)
        NovaState.updateAutopilotStatus(
            active = true,
            paused = false,
            step = 0,
            maxSteps = MAX_AGENT_STEPS,
            actionLabel = "Planning...",
            goalSummary = goal.take(80)
        )
        FloatingOrbService.setGlow(appCtx, true)
        val openingMsg = initialSpeech.ifBlank { "Nova Autopilot shuru ho gaya..." }
        FloatingOrbService.postBubble(appCtx, openingMsg, goal.take(90), 12_000L)
        if (initialSpeech.isBlank()) {
            speakProgressNonBlocking(appCtx, openingMsg)
        }

        thread {
            val history = ArrayList<String>()
            val recordedSteps = ArrayList<RecordedPlaybookStep>()
            var lastActivePkg = ""
            var outcome = "Kaam poora nahi hua."
            var summaryTitle = ""
            var summaryBody = ""
            var succeeded = false
            var stoppedByHardSafety = false
            var delegatedToWeb = false
            val autoSend = Prefs.autoSendCrossApp(appCtx)
            val appIndex = AppIndex(appCtx).apply { refresh(true) }
            val resolvedContacts = runCatching { Contacts.lookupContactContext(appCtx, goal) }.getOrDefault("")
            val myName = Prefs.userName(appCtx)
            val contextBlock = buildString {
                if (myName.isNotBlank()) append("User Profile Name: ").append(myName).append('\n')
                if (resolvedContacts.isNotBlank()) append("Resolved Contacts:\n").append(resolvedContacts).append('\n')
                if (extraContext.isNotBlank()) append(extraContext.trim()).append('\n')
            }.trim()

            val goalMentionsAd = goal.lowercase(Locale.ROOT).let {
                it.contains("sponsored") || it.contains("advertisement")
            }
            val goalAllowsPermissions = goal.lowercase(Locale.ROOT).let {
                it.contains("install") || it.contains("login") || it.contains("setup") || it.contains("play store")
            }
            val isMusicGoal = goal.lowercase(Locale.ROOT).let {
                it.contains("playlist") || it.contains("spotify") || it.contains("song") || it.contains("gaane") || it.contains("music")
            }

            try {
                // --- 0. LEARNED PLAYBOOK CACHE (0-Token Replay + Self-Healing Fallback) ---
                var replayedCleanly = false
                val cachedMatch = PlaybookCacheStore.findMatchingPlaybook(appCtx, goal)
                if (cachedMatch != null && cachedMatch.entry.steps.isNotEmpty()) {
                    val pb = cachedMatch.entry
                    NovaState.recordAgentStep("Playbook", "0-token replay (${String.format(Locale.US, "%.2f", cachedMatch.similarity)})", "running", pb.targetPackage)
                    if (pb.targetPackage.isNotBlank()) {
                        val launchIntent = packageManager.getLaunchIntentForPackage(pb.targetPackage)
                        if (launchIntent != null) {
                            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { startActivity(launchIntent) }
                            lastActivePkg = pb.targetPackage
                            Thread.sleep(1150)
                        }
                    } else if (initialAppHint.isNotBlank()) {
                        val launched = launchInitialTarget(appCtx, appIndex, initialAppHint, goal)
                        if (launched != null) {
                            lastActivePkg = launched.pkg
                            Thread.sleep(1150)
                        }
                    }

                    var pbBroken = false
                    for ((idx, pbStep) in pb.steps.withIndex()) {
                        while (agentPaused && !agentStop) Thread.sleep(200)
                        if (agentStop) {
                            pbBroken = true
                            break
                        }
                        var livePb = UiScreenMapper.captureLiveScreen(this)
                        if (livePb == null) {
                            Thread.sleep(450)
                            livePb = UiScreenMapper.captureLiveScreen(this)
                        }
                        if (livePb == null) {
                            pbBroken = true
                            break
                        }
                        val safety = SensitiveActionGuard.evaluateAutopilotScreen(
                            livePb.graph.packageName,
                            livePb.graph.screenTitle,
                            livePb.graph.promptText
                        )
                        if (safety.risk != SensitiveActionGuard.AutopilotScreenRisk.SAFE) {
                            pbBroken = true
                            break
                        }

                        var matchedNode = PlaybookCacheStore.verifyStepTargetMatches(pbStep, livePb.graph)
                        if (matchedNode == null) {
                            // Brief settle retry once in case app animation was finishing
                            Thread.sleep(550)
                            val retryLive = UiScreenMapper.captureLiveScreen(this)
                            if (retryLive != null) {
                                livePb = retryLive
                                matchedNode = PlaybookCacheStore.verifyStepTargetMatches(pbStep, retryLive.graph)
                            }
                        }
                        if (matchedNode == null) {
                            // Self-Healing Fallback: hand off smoothly mid-run to AI Autopilot
                            history.add("Playbook step #${idx + 1} (${pbStep.action}:${pbStep.nodeLabel}) UI changed — handing off to live AI Autopilot for self-healing")
                            NovaState.recordAgentStep("Playbook", "self-heal fallback", "info", "Step ${idx + 1} UI mismatch")
                            pbBroken = true
                            break
                        }

                        val act = pbStep.action.lowercase(Locale.ROOT)
                        when (act) {
                            "tap_node" -> {
                                val accNode = livePb.nodeLookup[matchedNode.id]
                                FloatingOrbService.glideCursorClick(appCtx, matchedNode.cx.toFloat(), matchedNode.cy.toFloat())
                                Thread.sleep(240)
                                val ok = if (accNode != null) click(accNode) else tap(matchedNode.cx.toFloat(), matchedNode.cy.toFloat())
                                if (ok) AppHealthTracker.recordStepSuccess(appCtx, livePb.graph.packageName)
                                else {
                                    AppHealthTracker.recordStepFailure(appCtx, livePb.graph.packageName)
                                    pbBroken = true
                                    break
                                }
                                history.add("playbook step ${idx + 1}: tap '${matchedNode.label}'")
                                waitForScreenSettle(livePb.graph.fingerprint, minMs = 400L, maxMs = 1100L)
                            }
                            "type_text" -> {
                                val accNode = livePb.nodeLookup[matchedNode.id]
                                if (accNode == null || accNode.isPassword) {
                                    pbBroken = true
                                    break
                                }
                                FloatingOrbService.glideCursorClick(appCtx, matchedNode.cx.toFloat(), matchedNode.cy.toFloat())
                                Thread.sleep(220)
                                val ok = typeIntoTarget(accNode, pbStep.text, pbStep.submit)
                                if (!ok) {
                                    AppHealthTracker.recordStepFailure(appCtx, livePb.graph.packageName)
                                    pbBroken = true
                                    break
                                }
                                AppHealthTracker.recordStepSuccess(appCtx, livePb.graph.packageName)
                                history.add("playbook step ${idx + 1}: type '${pbStep.text}'")
                                waitForScreenSettle(livePb.graph.fingerprint, minMs = 400L, maxMs = 1100L)
                            }
                            "scroll" -> {
                                val dir = pbStep.direction.ifBlank { "down" }
                                val dm = resources.displayMetrics
                                val sw = dm.widthPixels.toFloat()
                                val sh = dm.heightPixels.toFloat()
                                FloatingOrbService.glideCursorSwipe(appCtx, sw * 0.5f, sh * 0.72f, sw * 0.5f, sh * 0.30f)
                                Thread.sleep(200)
                                swipeDirection(dir)
                                history.add("playbook step ${idx + 1}: scroll $dir")
                                waitForScreenSettle(livePb.graph.fingerprint, minMs = 400L, maxMs = 950L)
                            }
                            "enter" -> {
                                val n = livePb.nodeLookup.values.firstOrNull { it.isEditable && it.isFocused }
                                    ?: livePb.nodeLookup.values.firstOrNull { it.isEditable }
                                if (Build.VERSION.SDK_INT >= 30 && n != null) {
                                    n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                                }
                                waitForScreenSettle(livePb.graph.fingerprint, minMs = 400L, maxMs = 1000L)
                            }
                            "back" -> {
                                performGlobalAction(GLOBAL_ACTION_BACK)
                                waitForScreenSettle(livePb.graph.fingerprint, minMs = 380L, maxMs = 900L)
                            }
                            "home" -> {
                                performGlobalAction(GLOBAL_ACTION_HOME)
                                waitForScreenSettle(livePb.graph.fingerprint, minMs = 380L, maxMs = 900L)
                            }
                            else -> {
                                pbBroken = true
                                break
                            }
                        }
                    }

                    if (!pbBroken && !agentStop) {
                        replayedCleanly = true
                        succeeded = true
                        PlaybookCacheStore.recordReplaySuccess(appCtx, pb.id)
                        summaryTitle = "Playbook Complete (0 Tokens)"
                        summaryBody = "Saved playbook instant replay complete: ${pb.rawGoal}"
                        outcome = summaryBody
                        NovaState.recordAgentStep("Playbook", "0-token replay done", "done", pb.rawGoal)
                        speakProgressNonBlocking(appCtx, "Ho gaya.")
                    }
                }

                delegatedToWeb = replayedCleanly
                if (!delegatedToWeb && initialAppHint.isNotBlank() && history.isEmpty()) {
                    val launched = launchInitialTarget(appCtx, appIndex, initialAppHint, goal)
                    if (launched != null) {
                        lastActivePkg = launched.pkg
                        history.add("step 0: opened initial app ${launched.label}")
                        Thread.sleep(1350)
                    } else {
                        val fallbackUrl = guessWebUrlForService(initialAppHint) ?: NovaOrchestrator.extractWebsiteTarget(goal).ifBlank { null }
                        if (fallbackUrl != null) {
                            WebAgentActivity.launchAutonomous(appCtx, fallbackUrl, "$goal\n$extraContext".trim())
                            succeeded = true
                            outcome = "$initialAppHint app phone me nahi mila, Web Agent me $fallbackUrl khol diya hai."
                            summaryTitle = "Web Agent Active"
                            summaryBody = outcome
                            delegatedToWeb = true
                        }
                    }
                }

                var prevFingerprint = 0
                var sameScreenStreak = 0
                var transientUserPromptNote = ""
                var wasMusicPlaying = false

                loop@ for (step in 1..MAX_AGENT_STEPS) {
                    if (delegatedToWeb) break@loop
                    while (agentPaused && !agentStop) {
                        Thread.sleep(220)
                    }
                    if (agentStop) {
                        outcome = "Autopilot user ne rok diya."
                        break@loop
                    }

                    // Auto-mute Autopilot TTS if music started playing on a music task
                    if (isMusicGoal && !wasMusicPlaying) {
                        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        if (am.isMusicActive) {
                            wasMusicPlaying = true
                            NovaState.autopilotVoiceMuted = true
                        }
                    }

                    // --- 1. OBSERVE ---
                    val initialLive = UiScreenMapper.captureLiveScreen(this)
                    if (initialLive == null) {
                        Thread.sleep(600)
                        continue@loop
                    }
                    // Give freshly launched native apps (e.g. Play Store/Spotify) one brief settle window
                    // before firing Vision Fallback on an in-flight render frame.
                    val live = if (step <= 2 && sameScreenStreak == 0 && (initialLive.graph.interactiveCount < 4 || initialLive.graph.isLoading)) {
                        Thread.sleep(550)
                        UiScreenMapper.captureLiveScreen(this) ?: initialLive
                    } else {
                        initialLive
                    }
                    val graph = live.graph

                    // Strict Hard Security Stop Check (UPI PIN, Payment Confirmation, CVV, Netbanking, Passwords, Factory Reset)
                    val safety = SensitiveActionGuard.evaluateAutopilotScreen(
                        packageName = graph.packageName,
                        screenTitle = graph.screenTitle,
                        screenText = graph.promptText
                    )
                    if (safety.risk != SensitiveActionGuard.AutopilotScreenRisk.SAFE) {
                        stoppedByHardSafety = true
                        succeeded = (safety.risk == SensitiveActionGuard.AutopilotScreenRisk.CHECKOUT_PAYMENT_STOP)
                        outcome = safety.userSummaryMessage
                        summaryTitle = if (succeeded) "Ready for Your Payment" else "Security Hard-Stop"
                        summaryBody = buildCheckoutSummaryText(graph, safety.userSummaryMessage)
                        NovaState.recordAgentStep("Autopilot", "step $step: security_stop", "stopped", safety.reason)
                        speakProgressNonBlocking(appCtx, safety.userSummaryMessage, force = true)
                        break@loop
                    }
                    if (graph.packageName.isNotBlank()) lastActivePkg = graph.packageName

                    // Drain any live mid-task voice corrections spoken by the user
                    while (true) {
                        val corr = liveCorrectionQueue.poll() ?: break
                        val msg = "LIVE USER VOICE COURSE-CORRECTION (OBEY IMMEDIATELY): \"$corr\""
                        history.add(msg)
                        transientUserPromptNote = "$transientUserPromptNote\n$msg".trim()
                    }

                    // Dual-App Chooser Auto-Pick (e.g. "Instagram" vs "Instagram 1")
                    val dualPrimary = FastScreenCommander.detectDualAppPrimaryNode(graph)
                    if (dualPrimary != null) {
                        val accDual = live.nodeLookup[dualPrimary.id]
                        if (accDual != null) {
                            FloatingOrbService.postBubble(appCtx, "Primary ${dualPrimary.label} select kar raha hoon", "Dual App Chooser", 5000L)
                            FloatingOrbService.glideCursorClick(appCtx, dualPrimary.cx.toFloat(), dualPrimary.cy.toFloat())
                            Thread.sleep(240)
                            click(accDual)
                            history.add("step $step: dual_app_auto_pick '${dualPrimary.label}'")
                            waitForScreenSettle(graph.fingerprint, minMs = 450L, maxMs = 1100L)
                            continue@loop
                        }
                    }

                    // Sponsored Ad, Promo Popup & Food Cart Replace Auto-Dismiss
                    val dismissCandidate = findAutoDismissCandidate(graph, live.nodeLookup, goalAllowsPermissions)
                    if (dismissCandidate != null) {
                        val (targetNode, targetRect, badgeLabel) = dismissCandidate
                        FloatingOrbService.postBubble(appCtx, badgeLabel, "Kaam par wapas aa raha hoon...", 6000L)
                        NovaState.updateAutopilotStatus(true, false, step, MAX_AGENT_STEPS, badgeLabel, goal.take(80))
                        if (targetRect != null) {
                            FloatingOrbService.glideCursorClick(appCtx, targetRect.exactCenterX(), targetRect.exactCenterY())
                            FloatingOrbService.flashTargetRect(appCtx, targetRect, "Skip", 260L)
                            Thread.sleep(260)
                        }
                        click(targetNode)
                        NovaState.recordAgentStep("Autopilot", "step $step: auto_dismiss", "ok", badgeLabel)
                        history.add("step $step: auto_dismiss '$badgeLabel'")
                        waitForScreenSettle(graph.fingerprint, minMs = 450L, maxMs = 1100L)
                        continue@loop
                    }

                    // Play Store 90s Smart Install Waiter: polls until "Open"/"Play" appears without wasting 45-step budget
                    if (UiScreenMapper.isPlayStoreInstallPending(graph)) {
                        val waitStartMs = System.currentTimeMillis()
                        FloatingOrbService.postBubble(appCtx, "App download/install ho raha hai...", "Open button aate hi aage badhunga", 8000L)
                        while (!agentStop && System.currentTimeMillis() - waitStartMs < 90_000L) {
                            while (agentPaused && !agentStop) Thread.sleep(220)
                            if (agentStop) break
                            val elapsedSec = ((System.currentTimeMillis() - waitStartMs) / 1000L).toInt()
                            NovaState.updateAutopilotStatus(true, false, step, MAX_AGENT_STEPS, "Installing... ${elapsedSec}s", goal.take(80))
                            var slept = 0L
                            while (slept < 3000L && !agentStop && !agentPaused) {
                                Thread.sleep(250)
                                slept += 250L
                            }
                            val latest = UiScreenMapper.captureLiveScreen(this)
                            if (latest != null && (UiScreenMapper.isPlayStoreReadyToOpen(latest.graph) || !UiScreenMapper.isPlayStoreInstallPending(latest.graph))) {
                                break
                            }
                        }
                        if (!agentStop) {
                            history.add("step $step: play_store_install_wait completed")
                            continue@loop
                        }
                    }

                    // Detect same screen streak & recovery (Step 3: dismiss keyboard/scroll + trigger Vision fallback)
                    if (prevFingerprint != 0 && prevFingerprint == graph.fingerprint &&
                        history.lastOrNull()?.contains("wait") != true
                    ) {
                        sameScreenStreak++
                        if (sameScreenStreak == 3) {
                            if (graph.keyboardVisible) {
                                FloatingOrbService.postBubble(appCtx, "Keyboard band karke screen check kar raha hoon...", "Stuck recovery", 5000L)
                                performGlobalAction(GLOBAL_ACTION_BACK)
                                history.add("step $step: auto_recovery dismiss keyboard (screen unchanged 3 steps)")
                            } else {
                                FloatingOrbService.postBubble(appCtx, "Niche scroll karke dekh raha hoon...", "Screen same thi", 5000L)
                                swipeDirection("down")
                                history.add("step $step: auto_recovery scroll down (screen unchanged 3 steps)")
                            }
                            lastVisionForceStep = true
                            waitForScreenSettle(graph.fingerprint, minMs = 500L, maxMs = 1200L)
                            continue@loop
                        } else if (sameScreenStreak >= 4) {
                            FloatingOrbService.postBubble(appCtx, "Ek step back karke try kar raha hoon", "Stuck recovery", 5000L)
                            performGlobalAction(GLOBAL_ACTION_BACK)
                            sameScreenStreak = 0
                            history.add("step $step: auto_recovery back (stuck)")
                            waitForScreenSettle(graph.fingerprint, minMs = 500L, maxMs = 1200L)
                            continue@loop
                        }
                    } else {
                        sameScreenStreak = 0
                    }
                    prevFingerprint = graph.fingerprint

                    if (graph.noResultsDetected) {
                        val note = "OBSERVATION: Screen shows 'No results found' or item unavailable — pivot to an alternative item/query!"
                        if (history.lastOrNull() != note) history.add(note)
                    }

                    // --- 2. THINK (Indexed Tree or Android 11+ Vision Fallback) ---
                    NovaState.updateAutopilotStatus(true, false, step, MAX_AGENT_STEPS, "Thinking...", goal.take(80))
                    val forceVision = lastVisionForceStep || AppHealthTracker.shouldPreferVisionForPackage(appCtx, graph.packageName)
                    lastVisionForceStep = false
                    val useVisionFallback = Build.VERSION.SDK_INT >= 30 &&
                        (forceVision || graph.interactiveCount < 4 || sameScreenStreak >= 2) &&
                        (System.currentTimeMillis() - lastVisionShotMs >= 1300L)

                    val effectiveContext = buildString {
                        if (contextBlock.isNotBlank()) append(contextBlock).append('\n')
                        if (transientUserPromptNote.isNotBlank()) append(transientUserPromptNote).append('\n')
                    }.trim()
                    transientUserPromptNote = ""

                    var answer: JSONObject? = null
                    if (useVisionFallback) {
                        val b64 = captureScreenBase64Jpeg(graph.screenWidth, graph.screenHeight)
                        if (b64 != null) {
                            FloatingOrbService.postBubble(appCtx, "Screen visually check kar raha hoon...", "Vision Fallback", 6000L)
                            answer = GeminiClient.agentStepWithVision(
                                context = appCtx,
                                goal = goal,
                                history = history,
                                sparseScreen = graph.promptText,
                                base64Jpeg = b64,
                                resolvedContext = effectiveContext,
                                stepNum = step,
                                maxSteps = MAX_AGENT_STEPS,
                                subGoals = subGoals
                            )
                        }
                    }
                    if (answer == null) {
                        answer = thinkNextStepAcrossProviders(
                            appCtx = appCtx,
                            primaryProvider = provider,
                            primaryKey = key,
                            primaryModel = model,
                            primaryCustomUrl = customBaseUrl,
                            goal = goal,
                            history = history,
                            screen = graph.promptText,
                            resolvedContext = effectiveContext,
                            autoSend = autoSend,
                            step = step,
                            subGoals = subGoals
                        )
                    }
                    if (answer == null) {
                        Thread.sleep(600)
                        continue@loop
                    }

                    val rawAction = answer.optString("action").lowercase(Locale.ROOT).trim()
                    val action = normalizeActionName(rawAction)
                    val nodeId = answer.optString("nodeId").trim().ifBlank {
                        val legacyIdx = answer.optInt("index", -1)
                        if (legacyIdx >= 0) "n${legacyIdx + 1}" else ""
                    }
                    val narration = HinglishConverter.toHinglish(
                        answer.optString("narration").ifBlank { answer.optString("bubble") }.ifBlank { answer.optString("reason") }.trim()
                    )
                    val text = HinglishConverter.toHinglish(answer.optString("text"))
                    val appArg = answer.optString("app").trim().ifBlank { text }
                    val direction = answer.optString("direction").lowercase(Locale.ROOT).ifBlank {
                        if (rawAction == "scroll_up") "up" else "down"
                    }
                    val submit = answer.optBoolean("submit", false)
                    val waitMs = answer.optLong("ms", answer.optLong("waitMs", 1500L)).coerceIn(450L, 5000L)
                    val url = answer.optString("url").trim()

                    // Vision normalized coordinates (0..1000) or direct pixel coordinates
                    val normX = answer.optDouble("normX", -1.0)
                    val normY = answer.optDouble("normY", -1.0)
                    val (tapX, tapY) = if (normX in 0.0..1000.0 && normY in 0.0..1000.0) {
                        UiScreenMapper.normalizedToScreenPx(normX, normY, graph.screenWidth, graph.screenHeight)
                    } else {
                        answer.optDouble("x", 0.0).toFloat() to answer.optDouble("y", 0.0).toFloat()
                    }

                    val actionBadge = friendlyActionLabel(action, nodeId)
                    NovaState.updateAutopilotStatus(true, false, step, MAX_AGENT_STEPS, actionBadge, goal.take(80))
                    if (narration.isNotBlank()) {
                        FloatingOrbService.postBubble(appCtx, narration, actionBadge, 9_000L)
                        if (action != "done" && action != "ask_user") {
                            speakProgressNonBlocking(appCtx, narration)
                        }
                    }
                    NovaState.recordAgentStep("Autopilot", "step $step: $action", "running", narration.ifEmpty { nodeId })
                    history.add("step $step: $action node=$nodeId text=${text.take(36)} ($narration)")

                    // --- 3. ACT & 4. VERIFY ---
                    when (action) {
                        "tap_node" -> {
                            val indexed = graph.findNode(nodeId)
                            if (indexed != null && indexed.adMarker && !goalMentionsAd) {
                                history.add("Blocked tap on Sponsored/Ad card [$nodeId] — scrolling past to real result")
                                FloatingOrbService.postBubble(appCtx, "Sponsored ad skip kar raha hoon", "Asli result par ja raha hoon", 5000L)
                                swipeDirection("down")
                                waitForScreenSettle(graph.fingerprint, minMs = 450L, maxMs = 1200L)
                                continue@loop
                            }
                            val targetNode = indexed?.let { live.nodeLookup[it.id] }
                            val rect = indexed?.let { live.rectLookup[it.id] }
                            if (rect != null) {
                                FloatingOrbService.glideCursorClick(appCtx, rect.exactCenterX(), rect.exactCenterY())
                                FloatingOrbService.flashTargetRect(appCtx, rect, "Tap", 300L)
                                Thread.sleep(280)
                            } else if (tapX > 0f && tapY > 0f) {
                                FloatingOrbService.glideCursorClick(appCtx, tapX, tapY)
                                Thread.sleep(250)
                            }
                            val tapped = when {
                                targetNode != null -> click(targetNode)
                                indexed != null -> tap(indexed.cx.toFloat(), indexed.cy.toFloat())
                                tapX > 0f && tapY > 0f -> tap(tapX, tapY)
                                else -> false
                            }
                            if (!tapped && indexed != null) {
                                tap(indexed.cx.toFloat(), indexed.cy.toFloat())
                            }
                            if (tapped || indexed != null) {
                                AppHealthTracker.recordStepSuccess(appCtx, graph.packageName)
                                if (indexed != null && recordedSteps.size < 18) {
                                    recordedSteps.add(
                                        RecordedPlaybookStep(
                                            action = "tap_node",
                                            nodeLabel = indexed.label,
                                            viewId = indexed.viewId,
                                            normX = indexed.cx.toDouble() / graph.screenWidth.coerceAtLeast(1),
                                            normY = indexed.cy.toDouble() / graph.screenHeight.coerceAtLeast(1)
                                        )
                                    )
                                }
                            } else {
                                AppHealthTracker.recordStepFailure(appCtx, graph.packageName)
                            }
                            waitForScreenSettle(graph.fingerprint, minMs = 450L, maxMs = 1400L)
                        }

                        "tap_xy" -> {
                            if (tapX > 0f && tapY > 0f) {
                                FloatingOrbService.glideCursorClick(appCtx, tapX, tapY)
                                FloatingOrbService.flashTargetPoint(appCtx, tapX, tapY, "Tap", 300L)
                                Thread.sleep(280)
                                tap(tapX, tapY)
                            }
                            waitForScreenSettle(graph.fingerprint, minMs = 450L, maxMs = 1400L)
                        }

                        "long_press" -> {
                            val indexed = graph.findNode(nodeId)
                            val targetNode = indexed?.let { live.nodeLookup[it.id] }
                            val rect = indexed?.let { live.rectLookup[it.id] }
                            if (rect != null) {
                                FloatingOrbService.flashTargetRect(appCtx, rect, "Hold", 300L)
                                Thread.sleep(280)
                            }
                            if (targetNode != null) longPressNode(targetNode)
                            else if (tapX > 0f && tapY > 0f) longPressXY(tapX, tapY)
                            waitForScreenSettle(graph.fingerprint, minMs = 500L, maxMs = 1300L)
                        }

                        "type_text" -> {
                            val indexed = if (nodeId.isNotBlank()) graph.findNode(nodeId) else null
                            var target = indexed?.let { live.nodeLookup[it.id] }
                            var rect = indexed?.let { live.rectLookup[it.id] }
                            if (target == null) {
                                val fallbackEdit = graph.nodes.firstOrNull { it.editable && it.focused }
                                    ?: graph.nodes.firstOrNull { it.editable }
                                target = fallbackEdit?.let { live.nodeLookup[it.id] }
                                rect = fallbackEdit?.let { live.rectLookup[it.id] }
                            }
                            if (target != null && !target.isPassword) {
                                if (rect != null) {
                                    FloatingOrbService.glideCursorClick(appCtx, rect.exactCenterX(), rect.exactCenterY())
                                    FloatingOrbService.flashTargetRect(appCtx, rect, "Type", 280L)
                                    Thread.sleep(260)
                                }
                                val typedOk = typeIntoTarget(target, text, submit)
                                if (typedOk) {
                                    AppHealthTracker.recordStepSuccess(appCtx, graph.packageName)
                                    if (recordedSteps.size < 18) {
                                        recordedSteps.add(
                                            RecordedPlaybookStep(
                                                action = "type_text",
                                                nodeLabel = indexed?.label.orEmpty(),
                                                viewId = indexed?.viewId.orEmpty(),
                                                text = text,
                                                submit = submit
                                            )
                                        )
                                    }
                                } else {
                                    AppHealthTracker.recordStepFailure(appCtx, graph.packageName)
                                }
                            } else {
                                AppHealthTracker.recordStepFailure(appCtx, graph.packageName)
                            }
                            waitForScreenSettle(graph.fingerprint, minMs = 450L, maxMs = 1300L)
                        }

                        "scroll" -> {
                            val dm = resources.displayMetrics
                            val sw = dm.widthPixels.toFloat()
                            val sh = dm.heightPixels.toFloat()
                            when (direction) {
                                "up" -> FloatingOrbService.glideCursorSwipe(appCtx, sw * 0.5f, sh * 0.30f, sw * 0.5f, sh * 0.72f)
                                "left" -> FloatingOrbService.glideCursorSwipe(appCtx, sw * 0.78f, sh * 0.5f, sw * 0.22f, sh * 0.5f)
                                "right" -> FloatingOrbService.glideCursorSwipe(appCtx, sw * 0.22f, sh * 0.5f, sw * 0.78f, sh * 0.5f)
                                else -> FloatingOrbService.glideCursorSwipe(appCtx, sw * 0.5f, sh * 0.72f, sw * 0.5f, sh * 0.30f)
                            }
                            Thread.sleep(220)
                            val ok = when (direction) {
                                "up" -> live.nodeLookup.values.firstOrNull { it.isScrollable }
                                    ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true
                                "down" -> live.nodeLookup.values.firstOrNull { it.isScrollable }
                                    ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
                                else -> false
                            }
                            if (!ok) swipeDirection(direction)
                            if (recordedSteps.size < 18) {
                                recordedSteps.add(RecordedPlaybookStep(action = "scroll", direction = direction))
                            }
                            waitForScreenSettle(graph.fingerprint, minMs = 450L, maxMs = 1100L)
                        }

                        "enter" -> {
                            val n = live.nodeLookup.values.firstOrNull { it.isEditable && it.isFocused }
                                ?: live.nodeLookup.values.firstOrNull { it.isEditable }
                            if (Build.VERSION.SDK_INT >= 30 && n != null) {
                                n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                            }
                            waitForScreenSettle(graph.fingerprint, minMs = 450L, maxMs = 1200L)
                        }

                        "back" -> {
                            performGlobalAction(GLOBAL_ACTION_BACK)
                            waitForScreenSettle(graph.fingerprint, minMs = 450L, maxMs = 1100L)
                        }

                        "home" -> {
                            performGlobalAction(GLOBAL_ACTION_HOME)
                            waitForScreenSettle(graph.fingerprint, minMs = 450L, maxMs = 1100L)
                        }

                        "open_app" -> {
                            val hit = openAppByName(appIndex, appArg)
                            if (hit != null) {
                                FloatingOrbService.postBubble(appCtx, "${hit.label} open ho gaya!", "", 7000L)
                                Thread.sleep(1100)
                            } else {
                                val fallbackUrl = guessWebUrlForService(appArg)
                                if (fallbackUrl != null) {
                                    WebAgentActivity.launchAutonomous(appCtx, fallbackUrl, goal)
                                    succeeded = true
                                    outcome = "$appArg app phone me nahi tha, Web Agent me $fallbackUrl khol diya hai."
                                    summaryTitle = "Web Agent Active"
                                    summaryBody = outcome
                                    break@loop
                                }
                            }
                        }

                        "open_url" -> {
                            val dest = url.ifBlank { text }.ifBlank { "https://www.google.com" }
                            val normalizedUrl = if (dest.startsWith("http")) dest else "https://$dest"
                            WebAgentActivity.launchAutonomous(appCtx, normalizedUrl, goal)
                            succeeded = true
                            outcome = "Website $normalizedUrl Nova Web Agent me khol diya hai."
                            summaryTitle = "Web Agent Active"
                            summaryBody = outcome
                            break@loop
                        }

                        "share_last_image" -> {
                            val shared = shareLatestSavedImage(appIndex, text)
                            history.add("share_last_image result=$shared target=$text")
                            Thread.sleep(1300)
                        }

                        "skip_ad" -> {
                            val indexed = if (nodeId.isNotBlank()) graph.findNode(nodeId) else null
                            val node = indexed?.let { live.nodeLookup[it.id] }
                                ?: findAutoDismissCandidate(graph, live.nodeLookup, goalAllowsPermissions)?.first
                            if (node != null) click(node)
                            else if (tapX > 0f && tapY > 0f) tap(tapX, tapY)
                            else performGlobalAction(GLOBAL_ACTION_BACK)
                            Thread.sleep(750)
                        }

                        "wait" -> {
                            val waitMsg = narration.ifBlank { "Thoda time lag raha hai, check kar raha hoon..." }
                            FloatingOrbService.postBubble(appCtx, waitMsg, "Loading...", waitMs + 2500L)
                            Thread.sleep(waitMs)
                        }

                        "ask_user" -> {
                            val prompt = HinglishConverter.toHinglish(
                                answer.optString("prompt").ifBlank { narration }.ifBlank { "Aage badhne ke liye input ya OTP bata dijiye..." }
                            )
                            val inputType = answer.optString("inputType", "otp").lowercase(Locale.ROOT)
                            pendingUserInputValue = null
                            pendingUserInputCancelled = false

                            NovaState.updateAutopilotStatus(true, true, step, MAX_AGENT_STEPS, "Waiting Input", goal.take(80))
                            NovaState.postInputPrompt(
                                prompt = prompt,
                                inputType = inputType,
                                onInput = { v -> submitUserInput(v) },
                                onCancel = { cancelUserInput() }
                            )
                            // Also allow voice/chat response in Nova
                            ActionExecutor.pending = ActionExecutor.PendingConfirmation(
                                prompt = prompt,
                                onConfirm = {
                                    submitUserInput("yes")
                                    "Confirmed! Resume kar raha hoon."
                                },
                                onChoice = { spoken ->
                                    submitUserInput(spoken)
                                    "Input mil gaya, resume kar raha hoon."
                                },
                                onCancel = {
                                    cancelUserInput()
                                    "Cancel kar diya."
                                }
                            )
                            FloatingOrbService.syncState(appCtx)
                            speakProgressNonBlocking(appCtx, prompt, force = true)

                            val deadline = System.currentTimeMillis() + 90_000L
                            while (pendingUserInputValue == null && !pendingUserInputCancelled && !agentStop && System.currentTimeMillis() < deadline) {
                                Thread.sleep(250)
                            }
                            ActionExecutor.pending = null
                            NovaState.clearInputPrompt()
                            NovaState.updateAutopilotStatus(true, false, step, MAX_AGENT_STEPS, "Resuming...", goal.take(80))

                            val provided = pendingUserInputValue
                            if (agentStop || pendingUserInputCancelled || provided.isNullOrBlank()) {
                                outcome = if (pendingUserInputCancelled) {
                                    "User ne input cancel kar diya — screen par pause kar diya hai."
                                } else {
                                    "Input timeout (90s) — screen yahin chhod di hai."
                                }
                                break@loop
                            }

                            val mask = SensitiveActionGuard.shouldMaskInputInLogs(inputType, prompt, provided)
                            history.add("step $step: ask_user resolved=${if (mask) "[USER_OTP_PROVIDED]" else provided}")
                            // If a target nodeId or editable field is visible for OTP/text, enter it immediately or pass to next Think step
                            val otpTarget = graph.findNode(nodeId)?.let { live.nodeLookup[it.id] }
                                ?: graph.nodes.firstOrNull { it.editable && it.focused }?.let { live.nodeLookup[it.id] }
                                ?: if (inputType == "otp") graph.nodes.firstOrNull { it.editable }?.let { live.nodeLookup[it.id] } else null
                            if (otpTarget != null && !otpTarget.isPassword) {
                                typeIntoTarget(otpTarget, provided, submit = false)
                                transientUserPromptNote = "User provided input ($inputType) and it was typed into the field; verify and tap Continue/Verify if needed."
                            } else {
                                transientUserPromptNote = "EPHEMERAL USER INPUT ($inputType): \"$provided\" — use this immediately on the current screen."
                            }
                            FloatingOrbService.postBubble(appCtx, "Input mil gaya! Aage badh raha hoon...", "", 6000L)
                            waitForScreenSettle(graph.fingerprint, minMs = 450L, maxMs = 1200L)
                        }

                        "ask_confirm" -> {
                            val indexed = graph.findNode(nodeId)
                            val sendNode = indexed?.let { live.nodeLookup[it.id] }
                            val sendRect = indexed?.let { live.rectLookup[it.id] }
                            val cx = sendRect?.exactCenterX() ?: tapX
                            val cy = sendRect?.exactCenterY() ?: tapY
                            val confirmPrompt = narration.ifEmpty { "Sab ready hai! Final Send kar doon?" }
                            pendingConfirmSignal = null

                            ActionExecutor.pending = ActionExecutor.PendingConfirmation(
                                prompt = confirmPrompt,
                                onConfirm = {
                                    pendingConfirmSignal = true
                                    "Confirmed! Bhej raha hoon..."
                                },
                                onCancel = {
                                    pendingConfirmSignal = false
                                    "Cancel kar diya."
                                }
                            )
                            FloatingOrbService.postConfirm(
                                context = appCtx,
                                title = confirmPrompt,
                                detail = goal.take(120),
                                confirmLabel = "Confirm Send",
                                cancelLabel = "Cancel",
                                onConfirm = { pendingConfirmSignal = true },
                                onCancel = { pendingConfirmSignal = false }
                            )
                            speakProgressNonBlocking(appCtx, confirmPrompt, force = true)

                            val deadline = System.currentTimeMillis() + 65_000L
                            while (pendingConfirmSignal == null && !agentStop && System.currentTimeMillis() < deadline) {
                                Thread.sleep(250)
                            }
                            ActionExecutor.pending = null

                            if (agentStop || pendingConfirmSignal != true) {
                                outcome = if (pendingConfirmSignal == false) {
                                    "Aapke kehne par Send cancel kar diya — draft screen par ready hai."
                                } else {
                                    "Confirmation timeout — draft screen par ready chhod diya hai."
                                }
                                break@loop
                            }

                            var clicked = false
                            if (sendNode != null) clicked = click(sendNode)
                            if (!clicked && cx > 0f && cy > 0f) clicked = tap(cx, cy)
                            history.add("step $step: confirmed_send clicked=$clicked")
                            FloatingOrbService.postBubble(appCtx, "Send kar raha hoon...", "Verify ho raha hai", 8000L)
                            Thread.sleep(1600)
                        }

                        "done" -> {
                            succeeded = true
                            summaryTitle = HinglishConverter.toHinglish(
                                answer.optString("summaryTitle").trim()
                            ).ifBlank { "Kaam Poora Ho Gaya" }
                            summaryBody = HinglishConverter.toHinglish(
                                answer.optString("summaryBody").ifBlank { answer.optString("proof") }.ifBlank { narration }.trim()
                            )
                            val spoken = HinglishConverter.toHinglish(
                                answer.optString("spokenReply").ifBlank { narration }.ifBlank { summaryBody }.trim()
                            ).ifBlank { "Kaam poora ho gaya." }
                            outcome = if (summaryBody.isNotBlank() && summaryBody != spoken) "$spoken — $summaryBody" else spoken
                            speakProgressNonBlocking(appCtx, spoken)
                            break@loop
                        }

                        "fail" -> {
                            succeeded = false
                            outcome = narration.ifBlank { "Screen par aage nahi badh paya." }
                            break@loop
                        }
                    }
                }
            } catch (e: Exception) {
                outcome = e.message?.takeIf { it.isNotBlank() } ?: "Autopilot mein network ya AI error aaya."
            } finally {
                agentRunning = false
                agentPaused = false
                NovaState.updateAutopilotStatus(active = false)
                NovaState.clearInputPrompt()
                NovaState.setOverlayGlow(false)
                FloatingOrbService.hideCursor()

                val finalTitle = summaryTitle.ifBlank { if (succeeded) "Kaam poora ho gaya" else "Autopilot Update" }
                val finalBody = summaryBody.ifBlank { outcome }
                if (succeeded && !stoppedByHardSafety && recordedSteps.isNotEmpty() && !delegatedToWeb) {
                    PlaybookCacheStore.savePlaybook(appCtx, goal, lastActivePkg, recordedSteps)
                }
                if (stoppedByHardSafety) {
                    NovaState.postSummaryCard(finalTitle, finalBody, isHardStop = true)
                }
                FloatingOrbService.postBubble(appCtx, finalTitle, outcome, 11_000L)
                FloatingOrbService.syncState(appCtx)
                NovaState.recordAgentStep(
                    "Autopilot",
                    if (succeeded) "Completed" else "Stopped",
                    if (succeeded) "done" else "info",
                    outcome
                )
                if (onComplete != null) {
                    main.post { onComplete.invoke(succeeded, outcome) }
                } else if (summaryTitle.isBlank()) {
                    say(outcome)
                }
            }
        }
    }

    private fun thinkNextStepAcrossProviders(
        appCtx: Context,
        primaryProvider: String,
        primaryKey: String,
        primaryModel: String,
        primaryCustomUrl: String,
        goal: String,
        history: List<String>,
        screen: String,
        resolvedContext: String,
        autoSend: Boolean,
        step: Int,
        subGoals: List<String>
    ): JSONObject? {
        val routed = AiRouter.resolveProviderChain(appCtx, AiTaskType.REASONING)
        val chain = (listOf(primaryProvider) + routed).distinct()
        var lastErr: Exception? = null

        for (p in chain) {
            if (agentStop || AiRouter.isCancelled()) return null
            val key = if (p == primaryProvider && primaryKey.isNotBlank()) primaryKey else Prefs.aiKey(appCtx, p)
            if (key.isBlank()) continue
            val rawModel = if (p == primaryProvider && primaryModel.isNotBlank()) primaryModel else Prefs.aiModel(appCtx, p)
            val model = AiRouter.resolveModelForTask(p, rawModel, AiTaskType.REASONING)
            val customUrl = if (p == OpenAiCompat.CUSTOM) primaryCustomUrl else Prefs.customAiBaseUrl(appCtx)
            val t0 = System.currentTimeMillis()
            try {
                val res = GeminiClient.agentStep(
                    key = key,
                    model = model,
                    goal = goal,
                    history = history,
                    screen = screen,
                    provider = p,
                    customBaseUrl = customUrl,
                    resolvedContext = resolvedContext,
                    autoSend = autoSend,
                    stepNum = step,
                    maxSteps = MAX_AGENT_STEPS,
                    subGoals = subGoals
                )
                if (res != null) {
                    AiRouter.recordSuccess(appCtx, p, model, System.currentTimeMillis() - t0, screen.length + goal.length, res.toString().length)
                    if (p == OpenAiCompat.GEMINI) {
                        GeminiClient.syncResolvedGeminiModel(appCtx, key)
                    }
                    return res
                }
            } catch (e: Exception) {
                lastErr = e
                AiRouter.recordError(p, e.message ?: "autopilot think error")
            }
        }

        if (lastErr != null) {
            val friendly = if (primaryProvider == OpenAiCompat.GEMINI) {
                GeminiClient.friendlyError(lastErr.message)
            } else {
                OpenAiCompat.friendly(primaryProvider, lastErr.message)
            }
            throw RuntimeException(friendly)
        }
        return null
    }

    private fun normalizeActionName(raw: String): String = when (raw) {
        "click" -> "tap_node"
        "type" -> "type_text"
        "scroll_down", "scroll_up" -> "scroll"
        else -> raw
    }

    private fun friendlyActionLabel(action: String, nodeId: String): String = when (action) {
        "tap_node" -> if (nodeId.isNotBlank()) "Tap $nodeId..." else "Tap Node..."
        "tap_xy" -> "Tap Screen..."
        "type_text" -> "Type Text..."
        "scroll" -> "Scrolling..."
        "open_app" -> "Opening App..."
        "wait" -> "Checking..."
        "ask_user" -> "Need Input..."
        "ask_confirm" -> "Confirm?"
        "done" -> "Done"
        else -> action.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
    }

    /**
     * Polls every ~220ms between [minMs] and [maxMs] until UI tree changes and finishes loading.
     * Narrates calmly if screen stays loading past [maxMs].
     */
    private fun waitForScreenSettle(prevFingerprint: Int, minMs: Long = 450L, maxMs: Long = 1400L) {
        Thread.sleep(minMs.coerceAtLeast(300L))
        val deadline = System.currentTimeMillis() + (maxMs - minMs).coerceAtLeast(200L)
        while (!agentStop && System.currentTimeMillis() < deadline) {
            val snap = UiScreenMapper.captureLiveScreen(this)
            if (snap != null && snap.graph.fingerprint != prevFingerprint && !snap.graph.isLoading) {
                return
            }
            Thread.sleep(220)
        }
        val latest = UiScreenMapper.captureLiveScreen(this)
        if (latest?.graph?.isLoading == true) {
            FloatingOrbService.postBubble(applicationContext, "Ek second, check kar raha hoon...", "Loading...", 5000L)
            speakProgressNonBlocking(applicationContext, "Ek second, check kar raha hoon")
        }
    }

    private fun findAutoDismissCandidate(
        graph: IndexedScreenGraph,
        nodeLookup: Map<String, AccessibilityNodeInfo>,
        allowPermissions: Boolean
    ): Triple<AccessibilityNodeInfo, Rect?, String>? {
        // 1. Video Skip Ads / Promo Popups
        for (n in graph.nodes) {
            if (!n.clickable) continue
            if (UiScreenMapper.isVideoSkipAdLabel(n.label, n.viewId)) {
                val acc = nodeLookup[n.id] ?: continue
                return Triple(acc, Rect(n.bounds.left, n.bounds.top, n.bounds.right, n.bounds.bottom), "Ad skip kar diya ✨")
            }
        }
        val screenLower = graph.promptText.lowercase(Locale.ROOT)
        val hasPromoContext = screenLower.contains("sponsored") || screenLower.contains("advertisement") ||
            screenLower.contains("yay!") || screenLower.contains("not now") ||
            screenLower.contains("maybe later") || screenLower.contains("no thanks")
        if (hasPromoContext) {
            for (n in graph.nodes) {
                if (!n.clickable) continue
                if (UiScreenMapper.shouldAutoDismissOverlay(n.label, n.viewId)) {
                    val acc = nodeLookup[n.id] ?: continue
                    return Triple(acc, Rect(n.bounds.left, n.bounds.top, n.bounds.right, n.bounds.bottom), "Popup dismiss kiya ✨")
                }
            }
        }
        // 2. Food Delivery "Replace cart item? -> Yes" confirmation when switching restaurants
        val replaceCartNodeId = UiScreenMapper.findReplaceCartConfirmNodeId(graph)
        if (replaceCartNodeId != null) {
            val acc = nodeLookup[replaceCartNodeId]
            val idxNode = graph.findNode(replaceCartNodeId)
            if (acc != null && idxNode != null) {
                return Triple(
                    acc,
                    Rect(idxNode.bounds.left, idxNode.bounds.top, idxNode.bounds.right, idxNode.bounds.bottom),
                    "Cart replace confirm kar diya"
                )
            }
        }
        // 3. System Permission / Autofill allow when user asked to install/login
        if (allowPermissions) {
            for (n in graph.nodes) {
                if (!n.clickable) continue
                if (UiScreenMapper.isSystemPermissionAllow(graph.packageName, n.label)) {
                    val acc = nodeLookup[n.id] ?: continue
                    return Triple(acc, Rect(n.bounds.left, n.bounds.top, n.bounds.right, n.bounds.bottom), "Permission allow kar raha hoon")
                }
            }
        }
        return null
    }

    private fun buildCheckoutSummaryText(graph: IndexedScreenGraph, guardMsg: String): String {
        val highlights = graph.nodes
            .map { it.label.trim() }
            .filter { it.length in 3..64 }
            .filter { lbl ->
                val l = lbl.lowercase(Locale.ROOT)
                l.contains("₹") || Regex("\\brs\\.?\\s*\\d").containsMatchIn(l) || l.contains("total") ||
                    l.contains("item") || l.contains("save") || l.contains("deliver") ||
                    l.contains("address") || l.contains("cart") || Regex("\\d+%\\s*off").containsMatchIn(l)
            }
            .distinct()
            .take(5)
        return if (highlights.isEmpty()) guardMsg
        else "$guardMsg\n\nVisible Details:\n• ${highlights.joinToString("\n• ")}"
    }

    private fun launchInitialTarget(ctx: Context, index: AppIndex, appHint: String, goal: String): AppInfo? {
        val hintLower = appHint.trim().lowercase(Locale.ROOT)
        // If user specifically mentions a domain (e.g. Naukri.com) and we are opening Chrome, open the URL directly in Chrome!
        if (hintLower.contains("chrome") || hintLower.contains("browser")) {
            val siteUrl = NovaOrchestrator.extractWebsiteTarget(goal)
            val chrome = index.byPackage("com.android.chrome") ?: index.bestMatch("chrome")?.first
            if (siteUrl.isNotBlank()) {
                val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(siteUrl)).apply {
                    if (chrome != null) setPackage(chrome.pkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { ctx.startActivity(viewIntent) }.isSuccess) {
                    return chrome ?: AppInfo("Chrome", "com.android.chrome")
                }
            }
        }
        return openAppByName(index, appHint)
    }

    /**
     * Android 11+ Vision Fallback screenshot capture via AccessibilityService.takeScreenshot().
     * Downscales cleanly to <= 1080px and returns JPEG Base64.
     */
    private fun captureScreenBase64Jpeg(screenWidth: Int, screenHeight: Int): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        lastVisionShotMs = System.currentTimeMillis()
        val latch = CountDownLatch(1)
        var encoded: String? = null
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        runCatching {
                            val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            screenshot.hardwareBuffer.close()
                            if (hw != null) {
                                val swBmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                                hw.recycle()
                                if (swBmp != null) {
                                    val maxDim = maxOf(swBmp.width, swBmp.height).coerceAtLeast(1)
                                    val scale = if (maxDim > 1080) 1080f / maxDim.toFloat() else 1f
                                    val outBmp = if (scale < 0.99f) {
                                        Bitmap.createScaledBitmap(
                                            swBmp,
                                            (swBmp.width * scale).toInt().coerceAtLeast(1),
                                            (swBmp.height * scale).toInt().coerceAtLeast(1),
                                            true
                                        ).also { swBmp.recycle() }
                                    } else swBmp
                                    val baos = ByteArrayOutputStream()
                                    outBmp.compress(Bitmap.CompressFormat.JPEG, 72, baos)
                                    outBmp.recycle()
                                    encoded = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                                }
                            }
                        }
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                }
            )
            latch.await(2500, TimeUnit.MILLISECONDS)
        }
        return encoded
    }

    private fun snapshot(): Snap? {
        val root = rootInActiveWindow ?: return null
        val nodes = ArrayList<AccessibilityNodeInfo>()
        val sb = StringBuilder()
        val dm = resources.displayMetrics
        val pkg = root.packageName?.toString() ?: ""

        fun walk(n: AccessibilityNodeInfo) {
            if (nodes.size >= 125 || !n.isVisibleToUser) return
            val r = Rect()
            n.getBoundsInScreen(r)
            val text = n.text?.toString()?.replace('\n', ' ')?.take(70)
            val desc = n.contentDescription?.toString()?.replace('\n', ' ')?.take(70)
            val hint = if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString()?.take(45) else null
            val id = n.viewIdResourceName?.substringAfter(":id/")
            val useful = n.isClickable || n.isEditable || n.isScrollable ||
                !text.isNullOrBlank() || !desc.isNullOrBlank() || !hint.isNullOrBlank()
            if (useful && !n.isPassword && (r.width() > 0 && r.height() > 0 || n.isEditable)) {
                sb.append('[').append(nodes.size).append("] ")
                    .append(n.className?.toString()?.substringAfterLast('.') ?: "View")
                if (r.width() > 0 && r.height() > 0) {
                    sb.append(" @(").append(r.centerX()).append(',').append(r.centerY()).append(')')
                }
                if (!text.isNullOrBlank()) sb.append(" text=\"").append(text).append('"')
                if (!desc.isNullOrBlank()) sb.append(" desc=\"").append(desc).append('"')
                if (!hint.isNullOrBlank()) sb.append(" hint=\"").append(hint).append('"')
                if (!id.isNullOrBlank()) sb.append(" id=").append(id)
                if (n.isClickable) sb.append(" clickable")
                if (n.isEditable) sb.append(" editable")
                if (n.isFocused) sb.append(" focused")
                if (n.isSelected) sb.append(" selected")
                if (n.isCheckable && n.isChecked) sb.append(" checked")
                if (n.isScrollable) sb.append(" scrollable")
                sb.append('\n')
                nodes.add(n)
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                walk(c)
            }
        }

        walk(root)
        val header = "screen=${dm.widthPixels}x${dm.heightPixels} app=$pkg\n$sb"
        return Snap(pkg, header, nodes, header.hashCode())
    }

    private fun typeIntoTarget(node: AccessibilityNodeInfo, text: String, submit: Boolean): Boolean {
        if (node.isPassword) return false
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        Thread.sleep(140)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        Thread.sleep(120)
        // Clear existing text if present before typing new value
        val prevText = node.text?.toString().orEmpty()
        if (prevText.isNotEmpty() && prevText != text) {
            val clearArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
            Thread.sleep(90)
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        Thread.sleep(180)
        node.refresh()
        val after = node.text?.toString().orEmpty()
        val typedMatched = text.isEmpty() || after.contains(text, ignoreCase = true) ||
            (after.isNotBlank() && after != prevText)
        var activeNode: AccessibilityNodeInfo = node
        if (!ok || !typedMatched) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) {
                tap(r.exactCenterX(), r.exactCenterY())
                Thread.sleep(360)
            }
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("nova_type", text))
            val focusedTarget = rootInActiveWindow?.let { root ->
                findNode(root) { it.isEditable && it.isFocused && !it.isPassword }
                    ?: findNode(root) { it.isEditable && !it.isPassword }
            } ?: node
            activeNode = focusedTarget
            focusedTarget.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            ok = focusedTarget.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            Thread.sleep(140)
            focusedTarget.refresh()
            val afterFocused = focusedTarget.text?.toString().orEmpty()
            if (!ok || (text.isNotEmpty() && !afterFocused.contains(text, ignoreCase = true))) {
                ok = focusedTarget.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                Thread.sleep(200)
            }
        }
        if (ok && submit) {
            Thread.sleep(260)
            var sent = false
            if (Build.VERSION.SDK_INT >= 30) {
                sent = activeNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                if (!sent) {
                    val liveFocused = rootInActiveWindow?.let { r -> findNode(r) { it.isEditable && it.isFocused && !it.isPassword } }
                    if (liveFocused != null && liveFocused != activeNode) {
                        sent = liveFocused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    }
                }
            }
            if (!sent) {
                val root = rootInActiveWindow
                if (root != null) {
                    val btn = findNode(root) { n ->
                        if (!n.isVisibleToUser || !n.isClickable || n.isPassword) return@findNode false
                        val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                        val t = n.text?.toString()?.lowercase().orEmpty()
                        d.contains("send") || d.contains("generate") || d.contains("submit") ||
                            t in setOf("send", "search", "go", "submit", "generate", "create") ||
                            d in setOf("search", "go", "create")
                    }
                    if (btn != null) sent = click(btn)
                }
            }
        }
        return ok
    }

    private fun longPressNode(node: AccessibilityNodeInfo): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true
        val r = Rect()
        node.getBoundsInScreen(r)
        return if (r.width() > 0 && r.height() > 0) longPressXY(r.exactCenterX(), r.exactCenterY()) else false
    }

    private fun longPressXY(x: Float, y: Float): Boolean {
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 680))
            .build()
        return dispatchGesture(g, null, null)
    }

    private fun swipeDirection(direction: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val (x1, y1, x2, y2) = when (direction.lowercase(Locale.ROOT)) {
            "up" -> listOf(w * 0.5f, h * 0.28f, w * 0.5f, h * 0.74f)
            "left" -> listOf(w * 0.80f, h * 0.5f, w * 0.20f, h * 0.5f)
            "right" -> listOf(w * 0.20f, h * 0.5f, w * 0.80f, h * 0.5f)
            else -> listOf(w * 0.5f, h * 0.74f, w * 0.5f, h * 0.28f)
        }
        val p = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 320))
            .build()
        return dispatchGesture(g, null, null)
    }

    private fun openAppByName(index: AppIndex, query: String): AppInfo? {
        val clean = query.trim().lowercase(Locale.ROOT)
        val resolved = when {
            clean.contains("play store") || clean.contains("playstore") -> index.byPackage("com.android.vending")
            clean.contains("gemini") -> index.byPackage("com.google.android.apps.bard")
                ?: index.bestMatch("gemini")?.takeIf { it.second >= 0.68 }?.first
            clean.contains("meta ai") -> index.byPackage("com.facebook.stella")
                ?: index.bestMatch("meta ai")?.takeIf { it.second >= 0.72 }?.first
                ?: index.byPackage("com.whatsapp")
            clean.contains("chatgpt") -> index.byPackage("com.openai.chatgpt")
                ?: index.bestMatch("chatgpt")?.takeIf { it.second >= 0.68 }?.first
            clean.contains("grok") -> index.byPackage("ai.x.grok")
                ?: index.bestMatch("grok")?.takeIf { it.second >= 0.68 }?.first
            clean.contains("outlook") -> index.byPackage("com.microsoft.office.outlook")
            clean.contains("gmail") -> index.byPackage("com.google.android.gm")
            clean.contains("whatsapp") -> index.byPackage("com.whatsapp") ?: index.byPackage("com.whatsapp.w4b")
            clean.contains("instagram") -> index.byPackage("com.instagram.android")
            clean.contains("telegram") -> index.byPackage("org.telegram.messenger")
            clean.contains("spotify") -> index.byPackage("com.spotify.music")
            clean.contains("youtube music") -> index.byPackage("com.google.android.apps.youtube.music")
            clean.contains("youtube") -> index.byPackage("com.google.android.youtube")
            clean.contains("swiggy") -> index.byPackage("in.swiggy.android")
            clean.contains("zomato") -> index.byPackage("com.application.zomato")
            clean.contains("naukri") -> index.byPackage("naukriApp.appModules.login")
            clean.contains("chrome") -> index.byPackage("com.android.chrome")
            clean.contains("phonepe") -> index.byPackage("com.phonepe.app")
            else -> null
        } ?: index.bestMatch(Normalizer.key(clean))?.takeIf { it.second >= 0.62 }?.first
            ?: return null
        val launch = packageManager.getLaunchIntentForPackage(resolved.pkg) ?: return null
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { startActivity(launch) }.isSuccess) resolved else null
    }

    private fun guessWebUrlForService(name: String): String? {
        val k = name.trim().lowercase(Locale.ROOT)
        return when {
            k.contains("naukri") -> "https://www.naukri.com"
            k.contains("swiggy") -> "https://www.swiggy.com"
            k.contains("zomato") -> "https://www.zomato.com"
            k.contains("chatgpt") -> "https://chatgpt.com"
            k.contains("meta ai") -> "https://www.meta.ai"
            k.contains("gemini") -> "https://gemini.google.com"
            k.contains("grok") -> "https://grok.com"
            k.contains("claude") -> "https://claude.ai"
            k.contains("perplexity") -> "https://www.perplexity.ai"
            k.contains("canva") -> "https://www.canva.com"
            k.contains(".") && !k.contains(" ") -> "https://$k"
            else -> null
        }
    }

    private fun shareLatestSavedImage(index: AppIndex, targetAppHint: String): Boolean {
        val uri = findLatestMediaImageUri() ?: return false
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val hintApp = if (targetAppHint.isNotBlank()) {
            index.bestMatch(targetAppHint)?.takeIf { it.second >= 0.55 }?.first
        } else null
        if (hintApp != null) {
            shareIntent.setPackage(hintApp.pkg)
            if (runCatching { startActivity(shareIntent) }.isSuccess) return true
        }
        val chooser = Intent.createChooser(shareIntent.setPackage(null), "Share Image via Nova").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { startActivity(chooser) }.isSuccess
    }

    private fun findLatestMediaImageUri(): android.net.Uri? {
        return try {
            val cols = arrayOf(android.provider.MediaStore.Images.Media._ID)
            contentResolver.query(
                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                cols,
                null,
                null,
                "${android.provider.MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { c ->
                if (c.moveToFirst()) {
                    val id = c.getLong(0)
                    android.content.ContentUris.withAppendedId(
                        android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun findNode(root: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (match(root)) return root
        for (i in 0 until root.childCount) {
            val c = root.getChild(i) ?: continue
            val f = findNode(c, match)
            if (f != null) return f
        }
        return null
    }

    private fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth < 6) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            n = n.parent
            depth++
        }
        val r = Rect()
        node.getBoundsInScreen(r)
        return if (r.width() > 0 && r.height() > 0) tap(r.exactCenterX(), r.exactCenterY()) else false
    }

    private fun tap(x: Float, y: Float): Boolean {
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 60))
            .build()
        return dispatchGesture(g, null, null)
    }

    // ---- Nova v8.0+ Hands-Free System & Screen Control ----
    fun performBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun performHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun performRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun performNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun performQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    fun performScreenshot(): Boolean =
        if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) else false

    fun performLockScreen(): Boolean =
        if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) else false

    fun scrollScreen(down: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val scrollable = findNode(root) { it.isScrollable }
        if (scrollable != null) {
            val act = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (scrollable.performAction(act)) return true
        }
        return swipeDirection(if (down) "down" else "up")
    }

    fun clickByText(query: String): Boolean {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (payApps.any { pkg.contains(it) }) return false
        val exact = findNode(root) { n ->
            val t = n.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val d = n.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            (t == q || d == q) && !n.isPassword
        }
        val fuzzy = exact ?: findNode(root) { n ->
            val t = n.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val d = n.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            (t.contains(q) || d.contains(q)) && !n.isPassword
        }
        return if (fuzzy != null) click(fuzzy) else false
    }

    fun typeIntoFocused(textToType: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (payApps.any { pkg.contains(it) }) return false
        val target = findNode(root) { it.isEditable && it.isFocused && !it.isPassword }
            ?: findNode(root) { it.isEditable && !it.isPassword }
            ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val b = Bundle()
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, textToType)
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
    }

    fun typeIntoField(fieldHint: String?, textToType: String, submit: Boolean = false): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (payApps.any { pkg.contains(it) }) return false

        val hintLow = fieldHint?.trim()?.lowercase(Locale.ROOT).orEmpty()
        var target: AccessibilityNodeInfo? = null
        if (hintLow.isNotEmpty()) {
            target = findNode(root) { n ->
                if (!n.isEditable || n.isPassword || !n.isVisibleToUser) return@findNode false
                val id = n.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
                val t = n.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
                val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
                val h = if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString()?.lowercase(Locale.ROOT).orEmpty() else ""
                id.contains(hintLow) || t.contains(hintLow) || d.contains(hintLow) || h.contains(hintLow)
            }
            if (target == null && (hintLow.contains("search") || hintLow.contains("find"))) {
                val searchBtn = findNode(root) { n ->
                    if (!n.isVisibleToUser || n.isPassword) return@findNode false
                    val id = n.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
                    val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    val t = n.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    (id.contains("search") || d.contains("search") || t.contains("search")) && (n.isClickable || n.isEditable)
                }
                if (searchBtn != null) {
                    click(searchBtn)
                    runCatching { Thread.sleep(450) }
                    val newRoot = rootInActiveWindow ?: root
                    target = findNode(newRoot) { it.isEditable && it.isFocused && !it.isPassword }
                        ?: findNode(newRoot) { it.isEditable && !it.isPassword }
                }
            }
        }
        if (target == null) {
            target = findNode(root) { it.isEditable && it.isFocused && !it.isPassword }
                ?: findNode(root) { it.isEditable && !it.isPassword }
        }
        if (target == null) return false

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        click(target)
        val b = Bundle()
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, textToType)
        var typed = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
        if (!typed) {
            runCatching {
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("nova_type", textToType))
                typed = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
        }
        if (typed && submit) {
            runCatching { Thread.sleep(220) }
            var submitted = false
            if (Build.VERSION.SDK_INT >= 30) {
                submitted = target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            if (!submitted) {
                val submitBtn = findNode(rootInActiveWindow ?: root) { n ->
                    if (!n.isVisibleToUser || !n.isClickable || n.isPassword) return@findNode false
                    val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    val t = n.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    d in setOf("search", "go", "submit", "send") || t in setOf("search", "go", "submit")
                }
                if (submitBtn != null) click(submitBtn)
            }
        }
        return typed
    }

    fun selectAllText(): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findNode(root) { it.isEditable && it.isFocused && !it.isPassword }
            ?: findNode(root) { it.isEditable && !it.isPassword }
            ?: return false
        val len = target.text?.length ?: return false
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
    }

    fun copySelectedText(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (payApps.any { pkg.contains(it) }) return false
        val target = findNode(root) { it.isFocused && !it.isPassword }
            ?: findNode(root) { it.isEditable && !it.isPassword }
            ?: return false
        if (target.performAction(AccessibilityNodeInfo.ACTION_COPY)) return true
        val txt = target.text?.toString()?.trim().orEmpty()
        if (txt.isNotEmpty()) {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("nova_copy", txt))
            return true
        }
        return false
    }

    fun pasteFromClipboard(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (payApps.any { pkg.contains(it) }) return false
        val target = findNode(root) { it.isEditable && it.isFocused && !it.isPassword }
            ?: findNode(root) { it.isEditable && !it.isPassword }
            ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    fun clickNextPage(): Boolean {
        val aliases = listOf("next", "continue", "agla", "more", "forward", ">")
        for (a in aliases) {
            if (clickByText(a)) return true
        }
        return scrollScreen(down = true)
    }

    fun describeInteractiveElements(): String {
        val snap = snapshot() ?: return "Screen par koi readable element nahi mila."
        val buttons = ArrayList<String>()
        val inputs = ArrayList<String>()
        for (n in snap.nodes) {
            val lbl = n.text?.toString()?.trim()?.take(35).orEmpty()
                .ifEmpty { n.contentDescription?.toString()?.trim()?.take(35).orEmpty() }
            if (n.isEditable) inputs.add(lbl.ifEmpty { "Text Box" })
            else if (n.isClickable && lbl.isNotEmpty()) buttons.add(lbl)
        }
        return buildString {
            append("Current app: ").append(snap.pkg.substringAfterLast('.')).append(". ")
            if (inputs.isNotEmpty()) append("Text fields: ").append(inputs.distinct().take(4).joinToString(", ")).append(". ")
            if (buttons.isNotEmpty()) append("Buttons: ").append(buttons.distinct().take(8).joinToString(", ")).append(".")
            else append("Visible screen items read ho gaye hain.")
        }
    }

    fun performPowerDialog(): Boolean = performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)

    fun toggleQuickSettingTile(
        aliases: List<String>,
        label: String,
        desiredOn: Boolean?,
        tryInternetSubmenu: Boolean = false
    ): String {
        return try {
            performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            Thread.sleep(620)

            var tile = findTileInCurrentWindow(aliases)
            if (tile == null) {
                swipeQuickSettingsNextPage()
                Thread.sleep(480)
                tile = findTileInCurrentWindow(aliases)
            }

            if (tile == null && tryInternetSubmenu) {
                val internetTile = findTileInCurrentWindow(listOf("internet"))
                if (internetTile != null) {
                    click(internetTile)
                    Thread.sleep(580)
                    val subTarget = findTileInCurrentWindow(aliases)
                    if (subTarget != null) {
                        val res = applyTileDesiredState(subTarget, label, desiredOn)
                        Thread.sleep(320)
                        closeShadeCleanly()
                        return res
                    }
                }
            }

            if (tile == null) {
                closeShadeCleanly()
                return "Quick Settings me $label tile nahi mila. Quick Settings edit karke $label tile upar pin kar lo."
            }

            val result = applyTileDesiredState(tile, label, desiredOn)
            Thread.sleep(360)
            closeShadeCleanly()
            result
        } catch (e: Exception) {
            runCatching { closeShadeCleanly() }
            "$label toggle nahi ho paya: ${e.message?.take(60)}"
        }
    }

    private fun applyTileDesiredState(tile: AccessibilityNodeInfo, label: String, desiredOn: Boolean?): String {
        val currentOn = detectTileOnState(tile)
        if (desiredOn != null && currentOn != null && currentOn == desiredOn) {
            return "$label pehle se ${if (desiredOn) "ON" else "OFF"} hai."
        }
        val clicked = click(tile)
        if (!clicked) return "$label par tap nahi ho paya."
        return when (desiredOn) {
            true -> "$label ON kar diya hai."
            false -> "$label OFF kar diya hai."
            null -> "$label toggle kar diya hai."
        }
    }

    private fun detectTileOnState(node: AccessibilityNodeInfo): Boolean? {
        if (node.isCheckable) return node.isChecked
        val stateDesc = if (Build.VERSION.SDK_INT >= 30) {
            node.stateDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
        } else ""
        val combined = buildString {
            append(stateDesc).append(' ')
            append(node.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()).append(' ')
            append(collectNodeTexts(node))
        }
        if (Regex("\\b(not activated|turned off|disabled|disconnected|unavailable|off)\\b").containsMatchIn(combined)) {
            return false
        }
        if (Regex("\\b(activated|turned on|enabled|connected|active|on)\\b").containsMatchIn(combined)) {
            return true
        }
        if (node.isSelected) return true
        return null
    }

    private fun collectNodeTexts(n: AccessibilityNodeInfo, depth: Int = 0): String {
        if (depth > 3) return ""
        val sb = StringBuilder()
        n.text?.toString()?.let { sb.append(it.lowercase(Locale.ROOT)).append(' ') }
        n.contentDescription?.toString()?.let { sb.append(it.lowercase(Locale.ROOT)).append(' ') }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            sb.append(collectNodeTexts(c, depth + 1))
        }
        return sb.toString()
    }

    private fun findTileInCurrentWindow(aliases: List<String>): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        val lowerAliases = aliases.map { it.lowercase(Locale.ROOT) }
        val exact = findNode(root) { n ->
            if (!n.isVisibleToUser || n.isPassword) return@findNode false
            val t = n.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val d = n.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            lowerAliases.any { a -> t == a || d == a || d.startsWith("$a,") || d.startsWith("$a ") || t.startsWith("$a ") }
        }
        if (exact != null) return exact
        return findNode(root) { n ->
            if (!n.isVisibleToUser || n.isPassword) return@findNode false
            val t = n.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val d = n.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            lowerAliases.any { a -> t.contains(a) || d.contains(a) }
        }
    }

    private fun swipeQuickSettingsNextPage() {
        val dm = resources.displayMetrics
        val y = dm.heightPixels * 0.28f
        val x1 = dm.widthPixels * 0.84f
        val x2 = dm.widthPixels * 0.16f
        val p = Path().apply { moveTo(x1, y); lineTo(x2, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 260))
            .build()
        dispatchGesture(g, null, null)
    }

    private fun closeShadeCleanly() {
        performGlobalAction(GLOBAL_ACTION_BACK)
        Thread.sleep(220)
        val pkg = rootInActiveWindow?.packageName?.toString().orEmpty()
        if (pkg.contains("systemui")) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }
}
