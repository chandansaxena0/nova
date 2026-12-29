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
import android.os.SystemClock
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

        /**
         * Pure-JVM loop guard: detects when Autopilot tries to tap the same search button/coordinates
         * (or any search icon) while an EditText is already focused & ready for text input.
         * Returns the focused [IndexedUiNode] to type into, or null if not a repeated search tap.
         */
        fun detectRepeatedSearchLoop(
            action: String,
            targetNodeId: String,
            tapX: Float,
            tapY: Float,
            prevAction: String,
            prevNodeId: String,
            prevTapX: Float,
            prevTapY: Float,
            graph: IndexedScreenGraph
        ): IndexedUiNode? {
            if (action != "tap_node" && action != "tap_xy") return null
            val focusedEdit = graph.nodes.firstOrNull { it.editable && it.focused }
                ?: if (graph.keyboardVisible) {
                    graph.nodes.firstOrNull {
                        it.editable && (it.label.contains("search", ignoreCase = true) ||
                            UiScreenMapper.shortViewId(it.viewId).contains("search", ignoreCase = true))
                    } ?: graph.nodes.singleOrNull { it.editable }
                } else null
            if (focusedEdit == null) return null

            val targetNode = if (targetNodeId.isNotBlank()) graph.findNode(targetNodeId) else null
            // Allow tapping an editable node directly if not repeating the exact same tap twice
            val prevWasTap = prevAction == "tap_node" || prevAction == "tap_xy"
            if (!prevWasTap) return null

            val sameNode = targetNodeId.isNotBlank() && prevNodeId.equals(targetNodeId, ignoreCase = true)
            val effX = if (targetNode != null) targetNode.cx.toFloat() else tapX
            val effY = if (targetNode != null) targetNode.cy.toFloat() else tapY
            val dx = effX - prevTapX
            val dy = effY - prevTapY
            val nearSameCoords = effX > 0f && prevTapX > 0f && (dx * dx + dy * dy) <= 60f * 60f
            val tappingSearchButton = targetNode != null && !targetNode.editable && (
                targetNode.label.contains("search", ignoreCase = true) ||
                    UiScreenMapper.shortViewId(targetNode.viewId).contains("search", ignoreCase = true)
                )

            return if (sameNode || nearSameCoords || tappingSearchButton) focusedEdit else null
        }

        /**
         * Pure-JVM heuristic extractor for the search query when a search EditText is already focused
         * and the planner stalled tapping the search icon.
         */
        fun extractSearchQueryForFocusedInput(goal: String): String? {
            val clean = HinglishConverter.toHinglish(goal).trim()
            if (clean.isBlank()) return null

            val explicitSearch = Regex(
                """\bsearch\s+(?:for\s+)?["']?([A-Za-z0-9@._ -]{2,40}?)["']?(?:\s+(?:on|in|par|pe|karo|karke|aur|and|then)|$)""",
                RegexOption.IGNORE_CASE
            ).find(clean)?.groupValues?.get(1)?.trim()
            if (!explicitSearch.isNullOrBlank() && explicitSearch.lowercase(Locale.ROOT) !in setOf("youtube", "instagram", "spotify")) {
                return explicitSearch
            }

            val creatorVideoPattern = Regex(
                """\b(?:aur|and|on|par|pe)\s+(?:comment\s+.+?\s+on\s+|like\s+.+?\s+on\s+)?([A-Za-z0-9@._ -]{2,32}?)\s+(?:ke|ki|ka|'s)?\s*(?:latest\s+)?(?:video|videos|channel|reel|reels|song|songs|profile)\b""",
                RegexOption.IGNORE_CASE
            ).find(clean)?.groupValues?.get(1)?.trim()
            if (!creatorVideoPattern.isNullOrBlank()) {
                val stripped = creatorVideoPattern
                    .replace(Regex("""^(?:the|a|an|ek|is|us|hi|on|for)\s+""", RegexOption.IGNORE_CASE), "")
                    .trim()
                if (stripped.length >= 2 && stripped.lowercase(Locale.ROOT) !in setOf("youtube", "instagram", "spotify", "latest")) {
                    return stripped
                }
            }

            val handle = Regex("""@([A-Za-z0-9_.]{2,30})""").find(clean)?.value
            if (!handle.isNullOrBlank()) return handle

            return null
        }

        /**
         * Pure-JVM 1-second YouTube Fast-Path query extractor.
         * Extracts the search/video query from commands like "YouTube par MrBeast search karo",
         * "Open YouTube and comment hi on MrBeast latest video", or "YouTube pe Techno Gamerz chalao".
         */
        fun extractYouTubeFastPathQuery(goal: String): String? {
            val clean = HinglishConverter.toHinglish(goal).trim()
            val low = clean.lowercase(Locale.ROOT)
            if (!low.contains("youtube") && !low.contains("yt ")) return null
            if (low.contains("youtube music")) return null
            if (low.contains("is video par") || low.contains("this video") || low.contains("current video") ||
                low.contains("my subscriptions") || low.contains("feed") && !low.contains("search")
            ) {
                return null
            }

            // 1) "search <query>" or "<query> search karo"
            extractSearchQueryForFocusedInput(clean)?.let { q ->
                if (q.isNotBlank()) return q
            }

            // 2) "YouTube par/pe <query> chalao/play/lagao/kholo/dekho"
            val ytMedia = Regex(
                """(?:youtube|yt)\s+(?:par|pe|per|mein|me|on)?\s*(?:open\s+karke\s+|khol\s+kar\s+|kholo\s+aur\s+)?(.+?)(?:\s+(?:chalao|play|bajao|lagao|search|dikhao|video|videos|song|songs|ke|ki|ka|latest|par|comment|like)|$)""",
                RegexOption.IGNORE_CASE
            ).find(clean)?.groupValues?.get(1)?.trim()
            if (!ytMedia.isNullOrBlank()) {
                val stripped = ytMedia
                    .replace(Regex("""^(?:aur|and|open|kholo|khol|karo|comment\s+\S+\s+on|like\s+on)\s+""", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("""\s+(?:ka|ki|ke|latest|video|videos|song|songs|karo|kardo)$""", RegexOption.IGNORE_CASE), "")
                    .trim()
                if (stripped.length >= 2 && stripped.lowercase(Locale.ROOT) !in setOf("youtube", "yt", "home", "shorts", "history", "subscriptions", "trending")) {
                    return stripped
                }
            }
            return null
        }

        fun hasValidYouTubeClipboardUrl(raw: String): Boolean {
            val low = raw.trim().lowercase(Locale.ROOT)
            return low.contains("youtube.com/watch") ||
                low.contains("youtube.com/shorts/") ||
                low.contains("youtu.be/") ||
                low.contains("youtube.com/live/")
        }

        fun isCaptchaText(screenText: String): Boolean {
            val low = screenText.lowercase(Locale.ROOT)
            return low.contains("captcha") ||
                low.contains("verify you are human") ||
                low.contains("i'm not a robot") ||
                low.contains("im not a robot") ||
                low.contains("cloudflare") ||
                low.contains("turnstile") ||
                low.contains("hcaptcha") ||
                low.contains("recaptcha")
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
    @Volatile private var lastAutoSkipAdAtMs: Long = 0L
    @Volatile private var autoScrollActive: Boolean = false
    @Volatile private var voiceGridNodes: List<Pair<Int, Rect>> = emptyList()
    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            if (!autoScrollActive || agentStop) return
            scrollScreen(down = true)
            main.postDelayed(this, 2200L)
        }
    }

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
        val now = System.currentTimeMillis()
        if (!force && text.equals(lastSpokenText, ignoreCase = true) && now - lastSpokenAtMs < 6000L) return
        if (!force && now - lastSpokenAtMs < 2400L) return
        lastSpokenText = text
        lastSpokenAtMs = now

        if (ListenService.running) {
            runCatching {
                ctx.startService(
                    Intent(ctx, ListenService::class.java)
                        .setAction(ListenService.ACTION_SPEAK_ALERT)
                        .putExtra("message", text)
                )
            }
            return
        }
        main.post {
            if (!agentTtsReady) initAgentTts()
            if (agentTtsReady) {
                runCatching {
                    agentTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "autopilot-${System.currentTimeMillis()}")
                }
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        stopAutoScroll()
        runCatching { agentTts?.stop(); agentTts?.shutdown() }
        agentTts = null
        agentTtsReady = false
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!Prefs.youtubeAutoSkipAd(this) || Prefs.privacyPaused(this)) return
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != "com.google.android.youtube") return
        val now = SystemClock.uptimeMillis()
        if (now - lastAutoSkipAdAtMs < 650L) return
        val root = rootInActiveWindow ?: return
        val skipNode = findNode(root) { n ->
            if (!n.isVisibleToUser || !n.isClickable || n.isPassword) return@findNode false
            val lbl = n.text?.toString()?.trim().orEmpty()
                .ifEmpty { n.contentDescription?.toString()?.trim().orEmpty() }
            val vid = n.viewIdResourceName.orEmpty()
            UiScreenMapper.isVideoSkipAdLabel(lbl, vid)
        }
        if (skipNode != null) {
            lastAutoSkipAdAtMs = now
            click(skipNode)
        }
    }
    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && (agentRunning || NovaState.autopilotActive)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                main.removeCallbacks(volDownLongPressRunnable)
                stopAgent()
                NovaOrchestrator.cancelAutonomousRun()
                AiRouter.cancelActiveRequest()
                FloatingOrbService.hideCursor()
                if (!Prefs.privacyPaused(this)) {
                    runCatching {
                        ContextCompat.startForegroundService(
                            this,
                            Intent(this, ListenService::class.java)
                                .setAction(ListenService.ACTION_INTERRUPT_AND_LISTEN)
                        )
                    }
                }
                return true
            }
            if (event.action == KeyEvent.ACTION_UP) {
                return true
            }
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

    /** Waits for Spotify / YouTube Music / JioSaavn / Gaana / Wynk search results and taps the first playable track. */
    fun playFirstMusicResult(targetPkg: String, songQuery: String) {
        val tokens = songQuery.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.length >= 3 }
        val screenH = resources.displayMetrics.heightPixels
        pollClick(14000, 2300, { root ->
            val pkg = root.packageName?.toString() ?: ""
            if (pkg != targetPkg) return@pollClick null
            // Priority 1: explicit Play button in results area (below top 18% search bar)
            findNode(root) { n ->
                if (!n.isVisibleToUser || !n.isClickable || n.isEditable) return@findNode false
                val r = Rect(); n.getBoundsInScreen(r)
                if (r.top < (screenH * 0.16f).toInt() || r.bottom > (screenH * 0.88f).toInt()) return@findNode false
                val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
                val t = n.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
                d == "play" || d.startsWith("play ") || t == "play"
            } ?: findNode(root) { n ->
                // Priority 2: clickable result row matching song query words (ignoring search EditText)
                if (!n.isVisibleToUser || !n.isClickable || n.isEditable) return@findNode false
                val r = Rect(); n.getBoundsInScreen(r)
                if (r.top < (screenH * 0.18f).toInt() || r.bottom > (screenH * 0.85f).toInt() || r.height() < 70) return@findNode false
                val combined = ((n.text?.toString().orEmpty()) + " " + (n.contentDescription?.toString().orEmpty())).lowercase(Locale.ROOT)
                if (combined.isBlank() || combined.contains("search")) return@findNode false
                tokens.isNotEmpty() && tokens.any { combined.contains(it) }
            }
        }) { ok ->
            if (!ok) {
                runCatching {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PLAY))
                    am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MEDIA_PLAY))
                }
            }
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

    /** Returns the package name of the currently active foreground window, or empty string if unavailable. */
    fun currentForegroundPackage(): String =
        runCatching { rootInActiveWindow?.packageName?.toString().orEmpty() }.getOrDefault("")

    /** Returns a privacy-filtered readable snapshot of visible UI elements (skips password fields). */
    fun captureReadableScreen(): String? =
        UiScreenMapper.captureLiveScreen(this)?.graph?.promptText ?: snapshot()?.text

    /** Captures the live indexed Accessibility screen graph + node lookup for ScreenAnalyzer & Vision. */
    fun captureLiveScreen(): UiScreenMapper.LiveCapture? =
        UiScreenMapper.captureLiveScreen(this)

    /**
     * Waits ~1.2s for camera autofocus settle and automatically taps the shutter button
     * across Vivo Camera, Google Camera, and AOSP Camera UIs.
     */
    fun captureCameraShutter(settleDelayMs: Long = 1200L, onCaptured: (Boolean) -> Unit = {}) {
        thread {
            Thread.sleep(settleDelayMs.coerceIn(700L, 2500L))
            var clicked = false
            for (attempt in 0 until 4) {
                val root = rootInActiveWindow
                if (root != null) {
                    val shutter = findNode(root) { n ->
                        if (!n.isVisibleToUser) return@findNode false
                        val id = n.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
                        val lbl = n.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
                        val txt = n.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
                        val matchesId = id.contains("shutter_button") || id.contains("photo_shutter") ||
                            id.contains("camera_shutter") || id.endsWith("shutter") || id.contains("btn_shutter")
                        val matchesText = lbl in setOf("capture", "take photo", "shutter", "take picture") ||
                            txt in setOf("capture", "take photo", "shutter")
                        matchesId || matchesText
                    }
                    if (shutter != null) {
                        val r = Rect()
                        shutter.getBoundsInScreen(r)
                        clicked = click(shutter)
                        if (!clicked && r.width() > 0 && r.height() > 0) {
                            clicked = tap(r.exactCenterX(), r.exactCenterY())
                        }
                        if (clicked) break
                    }
                }
                Thread.sleep(320)
            }
            main.post { onCaptured(clicked) }
        }
    }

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
        stopAutoScroll()
        FloatingOrbService.hideVoiceGrid()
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
        val openingMsg = initialSpeech.ifBlank { "Kaam shuru kar raha hoon" }
        FloatingOrbService.postBubble(appCtx, openingMsg, "", 8_000L)
        if (initialSpeech.isBlank()) {
            speakProgressNonBlocking(appCtx, openingMsg)
        }

        thread {
            val history = ArrayList<String>()
            var outcome = "Kaam poora nahi hua."
            var summaryTitle = ""
            var summaryBody = ""
            var succeeded = false
            val autoSend = Prefs.autoSendCrossApp(appCtx)
            val appIndex = AppIndex(appCtx).apply { refresh(true) }
            val resolvedContacts = runCatching { Contacts.lookupContactContext(appCtx, goal) }.getOrDefault("")
            val activePlanSteps = if (subGoals.isNotEmpty()) subGoals else buildFreeUpfrontPlan(goal)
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
                var delegatedToWeb = false
                if (initialAppHint.isNotBlank()) {
                    val launched = launchInitialTarget(appCtx, appIndex, initialAppHint, goal)
                    if (launched != null) {
                        FloatingOrbService.postBubble(appCtx, "${launched.label} khol diya", "", 5000L)
                        history.add("step 0: opened initial app ${launched.label}")
                        Thread.sleep(320)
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
                var prevTapAction = ""
                var prevTapNodeId = ""
                var prevTapX = -1f
                var prevTapY = -1f
                var autoTypedFocusedQuery = false
                var allowInteractivePasswordSession = extraContext.contains("ALLOW_INTERACTIVE_PASSWORD=true")

                loop@ for (step in 1..MAX_AGENT_STEPS) {
                    if (delegatedToWeb) break@loop
                    while (agentPaused && !agentStop) {
                        Thread.sleep(180)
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
                        Thread.sleep(280)
                        continue@loop
                    }
                    val live = if (step <= 2 && sameScreenStreak == 0 && (initialLive.graph.interactiveCount < 4 || initialLive.graph.isLoading)) {
                        Thread.sleep(220)
                        UiScreenMapper.captureLiveScreen(this) ?: initialLive
                    } else {
                        initialLive
                    }
                    val graph = live.graph

                    // Strict Hard Security Stop Check (UPI PIN, Payment Confirmation, CVV, Netbanking, Factory Reset)
                    val safety = SensitiveActionGuard.evaluateAutopilotScreen(
                        packageName = graph.packageName,
                        screenTitle = graph.screenTitle,
                        screenText = graph.promptText,
                        allowInteractiveLoginPassword = allowInteractivePasswordSession
                    )
                    if (safety.risk != SensitiveActionGuard.AutopilotScreenRisk.SAFE) {
                        succeeded = (safety.risk == SensitiveActionGuard.AutopilotScreenRisk.CHECKOUT_PAYMENT_STOP)
                        outcome = safety.userSummaryMessage
                        summaryTitle = if (succeeded) "Ready for Your Payment" else "Security Hard-Stop"
                        summaryBody = buildCheckoutSummaryText(graph, safety.userSummaryMessage)
                        NovaState.recordAgentStep("Autopilot", "step $step: security_stop", "stopped", safety.reason)
                        speakProgressNonBlocking(appCtx, safety.userSummaryMessage, force = true)
                        break@loop
                    }

                    if (goal.contains("CAPTCHA", ignoreCase = true) && isCaptchaText(graph.promptText)) {
                        succeeded = false
                        outcome = "Screen par CAPTCHA verification aa gaya hai. Please screen par verify karo."
                        summaryTitle = "CAPTCHA Alert"
                        summaryBody = outcome
                        NovaState.recordAgentStep("Autopilot", "step $step: captcha_pause", "paused", outcome)
                        speakProgressNonBlocking(appCtx, outcome, force = true)
                        break@loop
                    }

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
                                FloatingOrbService.postBubble(appCtx, "Keyboard band karke dekh raha hoon...", "", 4000L)
                                performGlobalAction(GLOBAL_ACTION_BACK)
                                history.add("step $step: auto_recovery dismiss keyboard (screen unchanged 3 steps)")
                            } else {
                                FloatingOrbService.postBubble(appCtx, "Niche scroll karke dekh raha hoon...", "", 4000L)
                                swipeDirection("down")
                                history.add("step $step: auto_recovery scroll down (screen unchanged 3 steps)")
                            }
                            lastVisionForceStep = true
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                            continue@loop
                        } else if (sameScreenStreak >= 4) {
                            FloatingOrbService.postBubble(appCtx, "Ek step back karke try kar raha hoon", "", 4000L)
                            performGlobalAction(GLOBAL_ACTION_BACK)
                            sameScreenStreak = 0
                            history.add("step $step: auto_recovery back (stuck)")
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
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
                    val forceVision = lastVisionForceStep
                    lastVisionForceStep = false
                    val useVisionFallback = Build.VERSION.SDK_INT >= 30 &&
                        (forceVision || graph.interactiveCount < 6 || sameScreenStreak >= 1) &&
                        (System.currentTimeMillis() - lastVisionShotMs >= 800L)

                    val liveStateNote = readLiveStateTracker(appCtx, graph.packageName)
                    val effectiveContext = buildString {
                        if (contextBlock.isNotBlank()) append(contextBlock).append('\n')
                        if (liveStateNote.isNotBlank()) append(liveStateNote).append('\n')
                        if (transientUserPromptNote.isNotBlank()) append(transientUserPromptNote).append('\n')
                    }.trim()
                    transientUserPromptNote = ""

                    var answer: JSONObject? = null
                    if (useVisionFallback) {
                        val b64 = captureScreenBase64Jpeg(graph.screenWidth, graph.screenHeight, graph.nodes)
                        if (b64 != null) {
                            FloatingOrbService.postBubble(appCtx, "Set-of-Mark vision check...", "", 5000L)
                            answer = GeminiClient.agentStepWithVision(
                                context = appCtx,
                                goal = goal,
                                history = history,
                                sparseScreen = graph.promptText,
                                base64Jpeg = b64,
                                resolvedContext = effectiveContext,
                                stepNum = step,
                                maxSteps = MAX_AGENT_STEPS,
                                subGoals = activePlanSteps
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
                            subGoals = activePlanSteps
                        )
                    }
                    if (answer == null) {
                        Thread.sleep(320)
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
                    val waitMs = answer.optLong("ms", answer.optLong("waitMs", 650L)).coerceIn(220L, 4000L)
                    val url = answer.optString("url").trim()

                    // Vision normalized coordinates (0..1000) or direct pixel coordinates
                    val normX = answer.optDouble("normX", -1.0)
                    val normY = answer.optDouble("normY", -1.0)
                    val (tapX, tapY) = if (normX in 0.0..1000.0 && normY in 0.0..1000.0) {
                        UiScreenMapper.normalizedToScreenPx(normX, normY, graph.screenWidth, graph.screenHeight)
                    } else {
                        answer.optDouble("x", 0.0).toFloat() to answer.optDouble("y", 0.0).toFloat()
                    }

                    // --- Loop Guard: prevent repeated Search icon taps while an EditText is already focused ---
                    val loopFocusedEdit = detectRepeatedSearchLoop(
                        action = action,
                        targetNodeId = nodeId,
                        tapX = tapX,
                        tapY = tapY,
                        prevAction = prevTapAction,
                        prevNodeId = prevTapNodeId,
                        prevTapX = prevTapX,
                        prevTapY = prevTapY,
                        graph = graph
                    )
                    if (loopFocusedEdit != null) {
                        val autoQuery = if (!autoTypedFocusedQuery) {
                            text.trim().ifBlank { extractSearchQueryForFocusedInput(goal) }
                        } else null
                        val editAcc = live.nodeLookup[loopFocusedEdit.id]
                        if (!autoQuery.isNullOrBlank() && editAcc != null && (!editAcc.isPassword || allowInteractivePasswordSession)) {
                            autoTypedFocusedQuery = true
                            FloatingOrbService.hideCursor()
                            val statusLine = "$autoQuery search kar raha hoon"
                            FloatingOrbService.postBubble(appCtx, statusLine, "", 6000L)
                            NovaState.recordAgentStep("Autopilot", "step $step: loop_guard_type", "running", autoQuery)
                            history.add("step $step: loop_guard auto type_text node=${loopFocusedEdit.id} text=$autoQuery submit=true")
                            typeIntoTarget(editAcc, autoQuery, submit = true, allowPassword = allowInteractivePasswordSession)
                            prevTapAction = "type_text"
                            prevTapNodeId = loopFocusedEdit.id
                            prevTapX = -1f
                            prevTapY = -1f
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                            continue@loop
                        } else {
                            val hint = "Search input [${loopFocusedEdit.id}] \"${loopFocusedEdit.label}\" is ALREADY focused — use type_text and submit, do NOT tap Search icon again"
                            history.add("step $step: blocked_duplicate_search_tap ($hint)")
                            transientUserPromptNote = hint
                            prevTapAction = "blocked_tap"
                            prevTapNodeId = ""
                            prevTapX = -1f
                            prevTapY = -1f
                            continue@loop
                        }
                    }

                    val actionBadge = friendlyActionLabel(action, nodeId)
                    NovaState.updateAutopilotStatus(true, false, step, MAX_AGENT_STEPS, actionBadge, goal.take(80))
                    if (narration.isNotBlank()) {
                        FloatingOrbService.postBubble(appCtx, narration, "", 7_000L)
                    }
                    NovaState.recordAgentStep("Autopilot", "step $step: $action", "running", narration.ifEmpty { nodeId })
                    history.add("step $step: $action node=$nodeId text=${text.take(36)} ($narration)")

                    if (action != "tap_node" && action != "tap_xy") {
                        prevTapAction = action
                        prevTapNodeId = nodeId
                        prevTapX = -1f
                        prevTapY = -1f
                    }

                    // --- 3. ACT & 4. VERIFY ---
                    when (action) {
                        "tap_node" -> {
                            val indexed = graph.findNode(nodeId)
                            if (indexed != null && indexed.adMarker && !goalMentionsAd) {
                                history.add("Blocked tap on Sponsored/Ad card [$nodeId] — scrolling past to real result")
                                FloatingOrbService.postBubble(appCtx, "Sponsored ad skip kar raha hoon", "", 4000L)
                                swipeDirection("down")
                                waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                                continue@loop
                            }
                            val targetNode = indexed?.let { live.nodeLookup[it.id] }
                            val rect = indexed?.let { live.rectLookup[it.id] }
                            // Momo-Style Hard Payment Safety Guard: ALWAYS stop before finalizing any payment/order/UPI PIN
                            val paymentProbe = listOfNotNull(
                                indexed?.label,
                                targetNode?.text?.toString(),
                                targetNode?.contentDescription?.toString()
                            ).joinToString(" ").lowercase(Locale.ROOT)
                            val isPaymentTrigger = listOf(
                                "pay now", "proceed to pay", "confirm payment", "make payment",
                                "complete payment", "enter upi pin", "place order", "pay ₹", "pay rs"
                            ).any { paymentProbe.contains(it) }
                            if (isPaymentTrigger) {
                                FloatingOrbService.postBubble(appCtx, "Payment screen — maine yahan rok diya hai, aap confirm karo.", "", 8000L)
                                succeeded = true
                                outcome = "Payment screen aa gayi hai, safety ke liye maine yahan rok diya hai. Aage aap khud confirm kar lo."
                                summaryTitle = "Payment Safety Pause"
                                summaryBody = outcome
                                break@loop
                            }
                            prevTapAction = action
                            prevTapNodeId = nodeId
                            prevTapX = rect?.exactCenterX() ?: indexed?.cx?.toFloat() ?: tapX
                            prevTapY = rect?.exactCenterY() ?: indexed?.cy?.toFloat() ?: tapY
                            if (rect != null) {
                                FloatingOrbService.glideCursorClick(appCtx, rect.exactCenterX(), rect.exactCenterY())
                                Thread.sleep(140)
                            } else if (tapX > 0f && tapY > 0f) {
                                FloatingOrbService.glideCursorClick(appCtx, tapX, tapY)
                                Thread.sleep(140)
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
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                        }

                        "tap_xy" -> {
                            prevTapAction = action
                            prevTapNodeId = ""
                            prevTapX = tapX
                            prevTapY = tapY
                            if (tapX > 0f && tapY > 0f) {
                                FloatingOrbService.glideCursorClick(appCtx, tapX, tapY)
                                Thread.sleep(140)
                                tap(tapX, tapY)
                            }
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                        }

                        "long_press" -> {
                            val indexed = graph.findNode(nodeId)
                            val targetNode = indexed?.let { live.nodeLookup[it.id] }
                            val rect = indexed?.let { live.rectLookup[it.id] }
                            if (rect != null) {
                                FloatingOrbService.flashTargetRect(appCtx, rect, "Hold", 220L)
                                Thread.sleep(160)
                            }
                            if (targetNode != null) longPressNode(targetNode)
                            else if (tapX > 0f && tapY > 0f) longPressXY(tapX, tapY)
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                        }

                        "type_text" -> {
                            FloatingOrbService.hideCursor()
                            val indexed = if (nodeId.isNotBlank()) graph.findNode(nodeId) else null
                            var target = indexed?.let { live.nodeLookup[it.id] }
                            if (target == null) {
                                val fallbackEdit = graph.nodes.firstOrNull { it.editable && it.focused }
                                    ?: graph.nodes.firstOrNull { it.editable }
                                target = fallbackEdit?.let { live.nodeLookup[it.id] }
                            }
                            if (target != null && (!target.isPassword || allowInteractivePasswordSession)) {
                                autoTypedFocusedQuery = true
                                typeIntoTarget(target, text, submit, allowPassword = allowInteractivePasswordSession)
                            }
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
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
                            Thread.sleep(120)
                            val ok = when (direction) {
                                "up" -> live.nodeLookup.values.firstOrNull { it.isScrollable }
                                    ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true
                                "down" -> live.nodeLookup.values.firstOrNull { it.isScrollable }
                                    ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
                                else -> false
                            }
                            if (!ok) swipeDirection(direction)
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                        }

                        "enter" -> {
                            val n = live.nodeLookup.values.firstOrNull { it.isEditable && it.isFocused }
                                ?: live.nodeLookup.values.firstOrNull { it.isEditable }
                            if (Build.VERSION.SDK_INT >= 30 && n != null) {
                                n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                            }
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                        }

                        "back" -> {
                            performGlobalAction(GLOBAL_ACTION_BACK)
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                        }

                        "home" -> {
                            performGlobalAction(GLOBAL_ACTION_HOME)
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                        }

                        "open_app" -> {
                            val hit = openAppByName(appIndex, appArg)
                            if (hit != null) {
                                FloatingOrbService.postBubble(appCtx, "${hit.label} open ho gaya!", "", 5000L)
                                Thread.sleep(1100)
                                waitForScreenSettle(graph.fingerprint, minMs = 260L, maxMs = 600L)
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

                        "paste_clipboard" -> {
                            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            val clipText = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                            val indexed = if (nodeId.isNotBlank()) graph.findNode(nodeId) else null
                            val target = indexed?.let { live.nodeLookup[it.id] }
                                ?: rootInActiveWindow?.let { r ->
                                    findNode(r) { it.isEditable && it.isFocused } ?: findNode(r) { it.isEditable }
                                }
                            if (target != null && clipText.isNotBlank()) {
                                typeIntoTarget(target, clipText, submit = submit)
                                FloatingOrbService.postBubble(appCtx, "Clipboard paste kar diya!", "", 4000L)
                            }
                            waitForScreenSettle(graph.fingerprint, minMs = 220L, maxMs = 450L)
                        }

                        "share_last_image" -> {
                            val shared = shareLatestSavedImage(appIndex, text)
                            history.add("share_last_image result=$shared target=$text")
                            Thread.sleep(380)
                        }

                        "skip_ad" -> {
                            val indexed = if (nodeId.isNotBlank()) graph.findNode(nodeId) else null
                            val node = indexed?.let { live.nodeLookup[it.id] }
                                ?: findAutoDismissCandidate(graph, live.nodeLookup, goalAllowsPermissions)?.first
                            if (node != null) click(node)
                            else if (tapX > 0f && tapY > 0f) tap(tapX, tapY)
                            else performGlobalAction(GLOBAL_ACTION_BACK)
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                        }

                        "wait" -> {
                            val waitMsg = narration.ifBlank { "Thoda wait kar raha hoon..." }
                            FloatingOrbService.postBubble(appCtx, waitMsg, "", waitMs + 1500L)
                            Thread.sleep(waitMs)
                        }

                        "ask_user" -> {
                            val prompt = HinglishConverter.toHinglish(
                                answer.optString("prompt").ifBlank { narration }.ifBlank { "Aage badhne ke liye input batao" }
                            )
                            val inputType = answer.optString("inputType", "otp").lowercase(Locale.ROOT)
                            if (inputType == "password") {
                                allowInteractivePasswordSession = true
                            }
                            pendingUserInputValue = null
                            pendingUserInputCancelled = false

                            NovaState.updateAutopilotStatus(true, true, step, MAX_AGENT_STEPS, "Waiting Input", goal.take(80))
                            NovaState.postInputPrompt(
                                prompt = prompt,
                                inputType = inputType,
                                onInput = { v -> submitUserInput(v) },
                                onCancel = { cancelUserInput() }
                            )
                            ActionExecutor.pending = ActionExecutor.PendingConfirmation(
                                prompt = prompt,
                                onConfirm = {
                                    submitUserInput("yes")
                                    "Theek hai, aage badh raha hoon."
                                },
                                onChoice = { spoken ->
                                    submitUserInput(spoken)
                                    "Mil gaya, resume kar raha hoon."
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
                                Thread.sleep(220)
                            }
                            ActionExecutor.pending = null
                            NovaState.clearInputPrompt()
                            NovaState.updateAutopilotStatus(true, false, step, MAX_AGENT_STEPS, "Resuming...", goal.take(80))

                            val provided = pendingUserInputValue
                            if (agentStop || pendingUserInputCancelled || provided.isNullOrBlank()) {
                                outcome = if (pendingUserInputCancelled) {
                                    "User ne cancel kar diya, screen yahin roki hai."
                                } else {
                                    "Input nahi mila, screen yahin roki hai."
                                }
                                break@loop
                            }

                            val mask = SensitiveActionGuard.shouldMaskInputInLogs(inputType, prompt, provided)
                            history.add("step $step: ask_user resolved=${if (mask) "[USER_INPUT_PROVIDED]" else provided}")
                            val allowPwdTarget = (inputType == "password") || allowInteractivePasswordSession
                            val otpTarget = graph.findNode(nodeId)?.let { live.nodeLookup[it.id] }
                                ?: graph.nodes.firstOrNull { it.editable && it.focused }?.let { live.nodeLookup[it.id] }
                                ?: if (inputType == "otp" || inputType == "password") graph.nodes.firstOrNull { it.editable }?.let { live.nodeLookup[it.id] } else null
                            if (otpTarget != null && (!otpTarget.isPassword || allowPwdTarget)) {
                                typeIntoTarget(otpTarget, provided, submit = (inputType == "password"), allowPassword = allowPwdTarget)
                                transientUserPromptNote = "User provided input ($inputType) and it was typed into the field; verify and tap Connect/Continue/Verify if needed."
                            } else {
                                transientUserPromptNote = "EPHEMERAL USER INPUT ($inputType): \"$provided\" — enter this now on the current screen."
                            }
                            FloatingOrbService.postBubble(appCtx, "Mil gaya, aage badh raha hoon", "", 5000L)
                            waitForScreenSettle(graph.fingerprint, minMs = 180L, maxMs = 350L)
                        }

                        "ask_confirm" -> {
                            val indexed = graph.findNode(nodeId)
                            val sendNode = indexed?.let { live.nodeLookup[it.id] }
                            val sendRect = indexed?.let { live.rectLookup[it.id] }
                            val cx = sendRect?.exactCenterX() ?: tapX
                            val cy = sendRect?.exactCenterY() ?: tapY
                            val confirmPrompt = narration.ifEmpty { "Sab ready hai! Final bhej doon?" }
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
                                Thread.sleep(220)
                            }
                            ActionExecutor.pending = null

                            if (agentStop || pendingConfirmSignal != true) {
                                outcome = if (pendingConfirmSignal == false) {
                                    "Aapke kehne par cancel kar diya."
                                } else {
                                    "Confirmation nahi mila, screen par pause kar diya hai."
                                }
                                break@loop
                            }

                            var clicked = false
                            if (sendNode != null) clicked = click(sendNode)
                            if (!clicked && cx > 0f && cy > 0f) clicked = tap(cx, cy)
                            history.add("step $step: confirmed_send clicked=$clicked")
                            FloatingOrbService.postBubble(appCtx, "Bhej raha hoon...", "", 6000L)
                            waitForScreenSettle(graph.fingerprint, minMs = 220L, maxMs = 450L)
                        }

                        "done" -> {
                            succeeded = true
                            summaryTitle = HinglishConverter.toHinglish(
                                answer.optString("summaryTitle").trim()
                            ).ifBlank { "Done" }
                            summaryBody = HinglishConverter.toHinglish(
                                answer.optString("summaryBody").ifBlank { answer.optString("proof") }.ifBlank { narration }.trim()
                            )
                            val spoken = HinglishConverter.toHinglish(
                                answer.optString("spokenReply").ifBlank { narration }.ifBlank { summaryBody }.trim()
                            ).ifBlank { "Ho gaya!" }
                            outcome = spoken
                            speakProgressNonBlocking(appCtx, spoken, force = true)
                            break@loop
                        }

                        "fail" -> {
                            succeeded = false
                            outcome = narration.ifBlank { "Screen par aage nahi badh paya, ek baar dekh lo." }
                            speakProgressNonBlocking(appCtx, outcome, force = true)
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

                val finalTitle = summaryTitle.ifBlank { if (succeeded) "Kaam poora ho gaya" else "Kaam poora nahi ho paya" }
                val finalBody = summaryBody.ifBlank { outcome }
                if (succeeded || summaryBody.isNotBlank()) {
                    NovaState.postSummaryCard(finalTitle, finalBody)
                }
                FloatingOrbService.postBubble(appCtx, if (succeeded) finalTitle else outcome, "", 9_000L)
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
     * Polls every ~85ms between [minMs] and [maxMs] until UI tree changes and finishes loading.
     */
    private fun waitForScreenSettle(prevFingerprint: Int, minMs: Long = 180L, maxMs: Long = 350L) {
        val safeMin = minMs.coerceIn(100L, 600L)
        Thread.sleep(safeMin)
        val deadline = System.currentTimeMillis() + (maxMs - safeMin).coerceAtLeast(80L)
        while (!agentStop && System.currentTimeMillis() < deadline) {
            val snap = UiScreenMapper.captureLiveScreen(this)
            if (snap != null && snap.graph.fingerprint != prevFingerprint && !snap.graph.isLoading) {
                return
            }
            Thread.sleep(85)
        }
        val latest = UiScreenMapper.captureLiveScreen(this)
        if (latest?.graph?.isLoading == true) {
            FloatingOrbService.postBubble(applicationContext, "Load ho raha hai...", "", 3500L)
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
        // 1-Second YouTube Fast-Path: jump straight onto YouTube search results via ACTION_SEARCH
        if (hintLower.contains("youtube") && !hintLower.contains("music")) {
            val ytQuery = extractYouTubeFastPathQuery(goal)
            val ytApp = index.byPackage("com.google.android.youtube") ?: AppInfo("YouTube", "com.google.android.youtube")
            if (!ytQuery.isNullOrBlank()) {
                val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
                    setPackage(ytApp.pkg)
                    putExtra(android.app.SearchManager.QUERY, ytQuery)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { ctx.startActivity(searchIntent) }.isSuccess) {
                    return ytApp
                }
                val webFallback = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(ytQuery)}")).apply {
                    setPackage(ytApp.pkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { ctx.startActivity(webFallback) }.isSuccess) {
                    return ytApp
                }
            }
        }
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
     * Downscales cleanly to <= 1080px and returns JPEG Base64 (null gracefully on FLAG_SECURE).
     */
    /** Zero-API-call upfront task planner for multi-step cross-app commands (keeps free tier quota intact). */
    private fun buildFreeUpfrontPlan(goal: String): List<String> {
        val g = goal.lowercase(Locale.ROOT)
        val steps = ArrayList<String>()
        when {
            g.contains("copy") && g.contains("paste") -> {
                steps += "1. Open source app and locate the requested video/item/content."
                steps += "2. Open Share/Menu and tap Copy Link (verify clipboard updates)."
                steps += "3. Switch to destination app via open_app and locate the target input/chat."
                steps += "4. Use paste_clipboard to insert the copied link and confirm completion."
            }
            (g.contains("youtube") || g.contains("movie") || g.contains("song")) && (g.contains("whatsapp") || g.contains("share") || g.contains("bhej")) -> {
                steps += "1. Search and open the target video/song."
                steps += "2. Copy link via Share -> Copy Link (or share directly)."
                steps += "3. Open target chat/app and paste or attach without guessing blind taps."
            }
            g.contains(" aur ") || g.contains(" phir ") || g.contains(" then ") || g.contains(" and ") -> {
                val parts = goal.split(Regex("\\b(?:aur|phir|then|and)\\b", RegexOption.IGNORE_CASE))
                    .map { it.trim() }
                    .filter { it.length >= 3 }
                    .take(5)
                parts.forEachIndexed { idx, p -> steps += "${idx + 1}. $p" }
            }
        }
        return steps
    }

    /** Tracks active foreground package + masked live clipboard content at every autopilot step. */
    private fun readLiveStateTracker(context: Context, foregroundPkg: String): String {
        val clipPreview = runCatching {
            val cm = context.getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val raw = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
            if (raw.isBlank()) ""
            else raw.replace(Regex("\\b\\d{4,8}\\b"), "[MASKED]").take(90)
        }.getOrDefault("")
        return buildString {
            append("Live State: foreground=").append(foregroundPkg.ifBlank { "unknown" })
            if (clipPreview.isNotBlank()) append(" | clipboard=\"").append(clipPreview).append("\"")
        }
    }

    /** Draws high-contrast Set-of-Mark [id] badges over clickable/editable elements for accurate Vision LLM taps. */
    private fun drawSetOfMarkTags(
        bmp: Bitmap,
        srcW: Int,
        srcH: Int,
        nodes: List<IndexedUiNode>
    ): Bitmap {
        if (nodes.isEmpty() || srcW <= 0 || srcH <= 0) return bmp
        val mutable = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true).also { bmp.recycle() }
        val canvas = android.graphics.Canvas(mutable)
        val sx = mutable.width.toFloat() / srcW.toFloat()
        val sy = mutable.height.toFloat() / srcH.toFloat()
        val bgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xD90F172A.toInt()
            style = android.graphics.Paint.Style.FILL
        }
        val strokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF00E5FF.toInt()
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 2.2f
        }
        val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = 22f
            isFakeBoldText = true
            textAlign = android.graphics.Paint.Align.CENTER
        }
        val rect = android.graphics.RectF()
        nodes.asSequence()
            .filter { (it.clickable || it.editable) && !it.adMarker && it.id.isNotBlank() }
            .take(22)
            .forEach { node ->
                val cx = (node.cx * sx).coerceIn(22f, mutable.width - 22f)
                val cy = (node.cy * sy).coerceIn(18f, mutable.height - 18f)
                val label = node.id.take(4)
                val halfW = (label.length * 7.5f + 10f).coerceAtLeast(18f)
                val halfH = 14f
                rect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                canvas.drawRoundRect(rect, 7f, 7f, bgPaint)
                canvas.drawRoundRect(rect, 7f, 7f, strokePaint)
                val yOff = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                canvas.drawText(label, cx, yOff, textPaint)
            }
        return mutable
    }

    fun captureScreenBase64Jpeg(
        screenWidth: Int = 1080,
        screenHeight: Int = 2400,
        somNodes: List<IndexedUiNode> = emptyList()
    ): String? {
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
                                    val taggedBmp = if (somNodes.isNotEmpty()) {
                                        drawSetOfMarkTags(outBmp, screenWidth, screenHeight, somNodes)
                                    } else outBmp
                                    val baos = ByteArrayOutputStream()
                                    taggedBmp.compress(Bitmap.CompressFormat.JPEG, 74, baos)
                                    taggedBmp.recycle()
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
            latch.await(2000, TimeUnit.MILLISECONDS)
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

    private fun typeIntoTarget(
        node: AccessibilityNodeInfo,
        text: String,
        submit: Boolean,
        allowPassword: Boolean = false
    ): Boolean {
        if (node.isPassword && !allowPassword) return false
        FloatingOrbService.hideCursor()
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        Thread.sleep(90)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        Thread.sleep(80)

        // Always select-all & clear any existing non-hint text before entering new text
        val showingHint = Build.VERSION.SDK_INT >= 26 && node.isShowingHintText
        val prevText = if (showingHint) "" else node.text?.toString().orEmpty()
        if (prevText.isNotEmpty() && prevText != text) {
            val selAllArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, prevText.length)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selAllArgs)
            val clearArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
            Thread.sleep(70)
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        FloatingOrbService.hideCursor()
        var ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        Thread.sleep(130)
        node.refresh()
        val afterHint = Build.VERSION.SDK_INT >= 26 && node.isShowingHintText
        val after = if (afterHint) "" else node.text?.toString().orEmpty()
        val typedMatched = text.isEmpty() || after.contains(text, ignoreCase = true) ||
            (after.isNotBlank() && after != prevText)
        var activeNode: AccessibilityNodeInfo = node
        if (!ok || !typedMatched) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) {
                tap(r.exactCenterX(), r.exactCenterY())
                Thread.sleep(220)
            }
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("nova_type", text))
            val focusedTarget = rootInActiveWindow?.let { root ->
                findNode(root) { it.isEditable && it.isFocused && (!it.isPassword || allowPassword) }
                    ?: findNode(root) { it.isEditable && (!it.isPassword || allowPassword) }
            } ?: node
            activeNode = focusedTarget
            focusedTarget.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            FloatingOrbService.hideCursor()
            ok = focusedTarget.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            Thread.sleep(110)
            focusedTarget.refresh()
            val focusedHint = Build.VERSION.SDK_INT >= 26 && focusedTarget.isShowingHintText
            val afterFocused = if (focusedHint) "" else focusedTarget.text?.toString().orEmpty()
            if (!ok || (text.isNotEmpty() && !afterFocused.contains(text, ignoreCase = true))) {
                if (afterFocused.isNotEmpty()) {
                    val selArgs = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, afterFocused.length)
                    }
                    focusedTarget.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                }
                val pasteOk = focusedTarget.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                Thread.sleep(160)
                focusedTarget.refresh()
                val afterPasteHint = Build.VERSION.SDK_INT >= 26 && focusedTarget.isShowingHintText
                val afterPaste = if (afterPasteHint) "" else focusedTarget.text?.toString().orEmpty()
                ok = pasteOk || (text.isNotEmpty() && afterPaste.contains(text, ignoreCase = true))
            }
        }
        if (ok && submit) {
            Thread.sleep(180)
            var sent = false
            if (Build.VERSION.SDK_INT >= 30) {
                activeNode.refresh()
                sent = activeNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                if (!sent) {
                    val liveFocused = rootInActiveWindow?.let { r ->
                        findNode(r) { it.isEditable && it.isFocused && (!it.isPassword || allowPassword) }
                    }
                    if (liveFocused != null && liveFocused != activeNode) {
                        sent = liveFocused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    }
                }
            }
            if (!sent) {
                val imeRoot = runCatching {
                    windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.root
                }.getOrNull()
                if (imeRoot != null) {
                    val imeKey = findNode(imeRoot) { n ->
                        if (!n.isVisibleToUser || !n.isClickable) return@findNode false
                        val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
                        val t = n.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
                        d in setOf("search", "go", "send", "done", "enter", "post") ||
                            t in setOf("search", "go", "send", "done", "post") ||
                            d.contains("search")
                    }
                    if (imeKey != null) sent = click(imeKey)
                }
            }
            if (!sent) {
                val root = rootInActiveWindow
                if (root != null) {
                    val activePkg = root.packageName?.toString().orEmpty()
                    val activeBounds = Rect().also { activeNode.getBoundsInScreen(it) }
                    // On YouTube / search screens, tap the first search suggestion below the search EditText instead of re-tapping the top Search bar!
                    if (activePkg == "com.google.android.youtube" && text.isNotBlank()) {
                        val suggestion = findNode(root) { n ->
                            if (!n.isVisibleToUser || !n.isClickable || n.isEditable) return@findNode false
                            val r = Rect(); n.getBoundsInScreen(r)
                            if (r.top <= activeBounds.bottom + 8 || r.bottom > (resources.displayMetrics.heightPixels * 0.65f).toInt()) return@findNode false
                            val sid = n.viewIdResourceName?.substringAfterLast('/')?.lowercase(Locale.ROOT).orEmpty()
                            val combined = ((n.text?.toString().orEmpty()) + " " + (n.contentDescription?.toString().orEmpty())).lowercase(Locale.ROOT)
                            sid.contains("search_suggestion") || combined.contains(text.lowercase(Locale.ROOT).take(8))
                        }
                        if (suggestion != null) sent = click(suggestion)
                    }
                    if (!sent) {
                        val btn = findNode(root) { n ->
                            if (!n.isVisibleToUser || !n.isClickable || n.isEditable || (n.isPassword && !allowPassword)) return@findNode false
                            val r = Rect(); n.getBoundsInScreen(r)
                            // Never re-click the top search bar itself (causes infinite YouTube search bar loop!)
                            val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
                            val t = n.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
                            val sid = n.viewIdResourceName?.substringAfterLast('/')?.lowercase(Locale.ROOT).orEmpty()
                            if (d == "search" && r.top < (resources.displayMetrics.heightPixels * 0.18f).toInt()) return@findNode false
                            d.contains("send") || d.contains("post") || d.contains("comment") ||
                                d.contains("generate") || d.contains("submit") || d.contains("connect") ||
                                t in setOf("send", "post", "comment", "go", "submit", "generate", "create", "connect", "ok") ||
                                d in setOf("go", "create", "post") ||
                                sid.contains("send_button") || sid.contains("post_button")
                        }
                        if (btn != null) sent = click(btn)
                    }
                    // Final fallback: tap bottom-right keyboard Search/Enter key on Vivo/Gboard IME
                    if (!sent && text.isNotBlank()) {
                        val dm = resources.displayMetrics
                        sent = tap(dm.widthPixels * 0.91f, dm.heightPixels * 0.93f)
                    }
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
            clean.contains("gallery") || clean.contains("photos") || clean.contains("photo") ->
                index.byPackage("com.vivo.gallery")
                    ?: index.byPackage("com.google.android.apps.photos")
                    ?: index.bestMatch("gallery")?.takeIf { it.second >= 0.60 }?.first
                    ?: index.bestMatch("photos")?.takeIf { it.second >= 0.60 }?.first
            clean.contains("camera") ->
                index.byPackage("com.android.camera")
                    ?: index.byPackage("com.vivo.camera")
                    ?: index.bestMatch("camera")?.takeIf { it.second >= 0.62 }?.first
            clean.contains("settings") -> index.byPackage("com.android.settings")
            else -> null
        } ?: index.bestMatch(Normalizer.key(clean))?.takeIf { it.second >= 0.62 }?.first
            ?: return null
        if (currentForegroundPackage().equals(resolved.pkg, ignoreCase = true)) {
            return resolved
        }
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

    fun readClipboardText(): String = runCatching {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
    }.getOrDefault("")

    fun showVoiceGrid(): Int {
        val snap = snapshot() ?: return 0
        val rects = ArrayList<Rect>()
        for (n in snap.nodes) {
            if (!n.isVisibleToUser || n.isPassword) continue
            if (!n.isClickable && !n.isEditable) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() >= 18 && r.height() >= 18) {
                if (rects.none { existing ->
                        kotlin.math.abs(existing.centerX() - r.centerX()) < 26 &&
                            kotlin.math.abs(existing.centerY() - r.centerY()) < 26
                    }
                ) {
                    rects.add(r)
                    if (rects.size >= 20) break
                }
            }
        }
        val numbered = rects.mapIndexed { idx, rect -> (idx + 1) to rect }
        voiceGridNodes = numbered
        if (numbered.isNotEmpty()) {
            FloatingOrbService.showVoiceGrid(this, numbered)
        } else {
            FloatingOrbService.hideVoiceGrid()
        }
        return numbered.size
    }

    fun hideVoiceGrid() {
        voiceGridNodes = emptyList()
        FloatingOrbService.hideVoiceGrid()
    }

    fun tapVoiceGridNumber(num: Int): String {
        val match = voiceGridNodes.firstOrNull { it.first == num }
            ?: return "Number $num abhi grid mein nahi hai. Pehle 'Number grid dikhao' bolo."
        val rect = match.second
        hideVoiceGrid()
        val cx = rect.exactCenterX()
        val cy = rect.exactCenterY()
        FloatingOrbService.glideCursorClick(this, cx, cy) {
            tap(cx, cy)
        }
        return "Number $num dabaa diya hai."
    }

    fun startAutoScroll(): String {
        autoScrollActive = true
        main.removeCallbacks(autoScrollRunnable)
        main.postDelayed(autoScrollRunnable, 450L)
        return "Dheere scroll chalu kar diya hai. Band karne ke liye 'Scroll roko' bolo."
    }

    fun stopAutoScroll(): String {
        autoScrollActive = false
        main.removeCallbacks(autoScrollRunnable)
        return "Auto-scroll band kar diya hai."
    }

    fun openReels(index: AppIndex): String {
        val curPkg = currentForegroundPackage().lowercase(Locale.ROOT)
        if (curPkg.contains("instagram")) {
            val root = rootInActiveWindow
            if (root != null) {
                val reelsTab = findNode(root) { n ->
                    if (!n.isVisibleToUser) return@findNode false
                    val id = n.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
                    val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    val t = n.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    id.contains("clips_tab") || d == "reels" || t == "reels"
                }
                if (reelsTab != null && click(reelsTab)) {
                    return "Instagram Reels khol diya hai."
                }
            }
        }
        val ig = index.byPackage("com.instagram.android")
        if (ig != null) {
            val li = packageManager.getLaunchIntentForPackage(ig.pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (li != null) {
                startActivity(li)
                main.postDelayed({
                    val root = rootInActiveWindow ?: return@postDelayed
                    val tab = findNode(root) { n ->
                        val id = n.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
                        val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
                        id.contains("clips_tab") || d == "reels"
                    }
                    if (tab != null) click(tab)
                }, 1350L)
                return "Instagram Reels khol raha hoon."
            }
        }
        val yt = index.byPackage("com.google.android.youtube")
        if (yt != null) {
            val li = packageManager.getLaunchIntentForPackage(yt.pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (li != null) {
                startActivity(li)
                main.postDelayed({ clickByText("Shorts") }, 1250L)
                return "YouTube Shorts khol raha hoon."
            }
        }
        return "Reels ke liye Instagram ya YouTube phone par nahi mila."
    }

    fun nextReel(): String {
        val ok = swipeDirection("down")
        return if (ok) "Agli reel par aa gaya." else "Agli reel par swipe nahi ho paya."
    }

    fun likeCurrentReel(): String {
        val root = rootInActiveWindow ?: return "Screen active nahi hai."
        val likeNode = findNode(root) { n ->
            if (!n.isVisibleToUser || n.isPassword) return@findNode false
            val id = n.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
            val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
            val t = n.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
            (id.contains("like_button") || id.contains("row_feed_button_like") ||
                d == "like" || d.startsWith("like ") || t == "like") && n.isClickable
        }
        if (likeNode != null && click(likeNode)) {
            return "Reel like kar diya hai."
        }
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.45f
        tap(cx, cy)
        main.postDelayed({ tap(cx, cy) }, 95L)
        return "Reel like kar diya hai."
    }

    fun postCommentOnCurrentReel(commentText: String): String {
        val root = rootInActiveWindow ?: return "Reel screen active nahi hai."
        val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (payApps.any { pkg.contains(it) }) return "Banking app par comment action allowed nahi hai."

        val commentBtn = findNode(root) { n ->
            if (!n.isVisibleToUser || n.isPassword) return@findNode false
            val id = n.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
            val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
            val t = n.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
            (id.contains("comment_button") || id.contains("row_feed_button_comment") ||
                d.contains("comment") || t == "comment") && n.isClickable
        }
        if (commentBtn != null) {
            click(commentBtn)
            Thread.sleep(650L)
        }
        val freshRoot = rootInActiveWindow ?: root
        val editNode = findNode(freshRoot) { it.isEditable && !it.isPassword }
            ?: return "Comment box screen par nahi mila."
        if (!typeIntoTarget(editNode, commentText, submit = true, allowPassword = false)) {
            return "Comment type nahi ho paya."
        }
        Thread.sleep(320L)
        val postRoot = rootInActiveWindow ?: freshRoot
        val postBtn = findNode(postRoot) { n ->
            if (!n.isVisibleToUser || !n.isClickable || n.isPassword) return@findNode false
            val d = n.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val t = n.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val id = n.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
            t in setOf("post", "send", "comment", "reply") ||
                d in setOf("post", "send", "comment", "post comment", "send comment") ||
                id.contains("post_button") || id.contains("send_button")
        }
        if (postBtn != null) click(postBtn)
        return "Reel par comment post kar diya: \"$commentText\""
    }
}
