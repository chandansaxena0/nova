package com.nova.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import kotlin.concurrent.thread

/**
 * Accessibility helper for user-requested UI tasks:
 * - Play the first YouTube search result video
 * - Tap Send in WhatsApp ONLY after explicit user confirmation
 * - Optional Gemini screen agent with strict payment/password safety blocks
 */
class NovaAccessibility : AccessibilityService() {

    companion object {
        @Volatile
        var instance: NovaAccessibility? = null

        @Volatile
        var agentRunning: Boolean = false

        private val blockedGoal = Regex(
            "\\b(upi|paytm|phonepe|gpay|google pay|bank|payment|transfer|password|otp|paise|recharge|purchase|buy|delete account)\\b"
        )
        private val payApps = listOf("paytm", "phonepe", "paisa", "bhim", "bank", "upi", "razorpay")

        private val adActionLabels = setOf(
            "skip ad", "skip video", "close ad", "dismiss ad", "no thanks",
            "not now", "maybe later", "skip for now", "continue to app", "close"
        )

        /** Identifies UI elements that dismiss ads, promotional interstitials, or cookie popups. */
        fun isAdOrDismissLabel(label: String, viewId: String = ""): Boolean {
            val l = label.trim().lowercase()
            val id = viewId.trim().lowercase()
            if (id.contains("ad_skip") || id.contains("skip_ad") || id.contains("ad_close") ||
                id.contains("close_ad") || id.contains("interstitial_close") || id.contains("dismiss_ad")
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
    @Volatile private var pendingConfirmSignal: Boolean? = null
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
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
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
                    // Allow normal short press volume change unless long-press already fired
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
    fun captureReadableScreen(): String? = snapshot()?.text

    fun stopAgent() {
        agentStop = true
        pendingConfirmSignal = false
        agentRunning = false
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
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        if (agentRunning) {
            say("Pehla kaam abhi chal raha hai.")
            FloatingOrbService.postBubble(this, "Pehla kaam chal raha hai...", goal.take(70), 4000L)
            onComplete?.invoke(false, "Pehla kaam abhi chal raha hai.")
            return
        }
        if (blockedGoal.containsMatchIn(goal.lowercase())) {
            val msg = "Paise, bank, OTP, password jaise kaam safety ke liye Nova nahi karta."
            say(msg)
            FloatingOrbService.postBubble(this, "Safety Block", msg, 6000L)
            onComplete?.invoke(false, msg)
            return
        }
        agentRunning = true
        agentStop = false
        pendingConfirmSignal = null
        FloatingOrbService.setGlow(this, true)
        FloatingOrbService.postBubble(this, "Nova kaam shuru kar raha hai...", goal.take(90), 12000L)

        thread {
            val history = ArrayList<String>()
            var outcome = "Kaam poora nahi hua."
            var succeeded = false
            val appCtx = applicationContext
            val autoSend = Prefs.autoSendCrossApp(appCtx)
            val appIndex = AppIndex(appCtx).apply { refresh(true) }
            val resolvedContacts = runCatching { Contacts.lookupContactContext(appCtx, goal) }.getOrDefault("")
            val myName = Prefs.userName(appCtx)
            val contextBlock = buildString {
                if (myName.isNotBlank()) append("User Name: ").append(myName).append('\n')
                if (resolvedContacts.isNotBlank()) append(resolvedContacts).append('\n')
                if (extraContext.isNotBlank()) append(extraContext.trim()).append('\n')
            }.trim()

            try {
                var delegatedToWeb = false
                if (initialAppHint.isNotBlank()) {
                    val launched = openAppByName(appIndex, initialAppHint)
                    if (launched != null) {
                        FloatingOrbService.postBubble(appCtx, "${launched.label} khol diya!", goal.take(80), 8000L)
                        history.add("step 0: opened initial app ${launched.label}")
                        Thread.sleep(1350)
                    } else {
                        val fallbackUrl = guessWebUrlForService(initialAppHint)
                        if (fallbackUrl != null) {
                            WebAgentActivity.launchAutonomous(appCtx, fallbackUrl, "$goal\n$extraContext".trim())
                            succeeded = true
                            outcome = "$initialAppHint app phone me nahi mila, Web Agent me $fallbackUrl khol diya hai."
                            delegatedToWeb = true
                        }
                    }
                }

                var prevFingerprint = 0
                var unchangedStreak = 0

                loop@ for (step in 1..32) {
                    if (delegatedToWeb) break@loop
                    if (agentStop) {
                        outcome = "Agent rok diya."
                        break@loop
                    }
                    Thread.sleep(if (step == 1) 950L else 1150L)
                    if (agentStop) {
                        outcome = "Agent rok diya."
                        break@loop
                    }

                    val snap = snapshot() ?: continue@loop
                    if (payApps.any { snap.pkg.contains(it) }) {
                        outcome = "Payment/Banking screen aa gayi, safety ke liye ruk gaya."
                        break@loop
                    }

                    // Proactively bypass ad/interstitial overlays before querying LLM
                    val adNode = findBestAdDismissNode(snap)
                    if (adNode != null && isLikelyAdScreen(snap.text)) {
                        click(adNode)
                        FloatingOrbService.postBubble(appCtx, "Ad skip kar diya ✨", "Main kaam par wapas aa raha hoon...", 6000L)
                        NovaState.recordAgentStep("CrossAppAgent", "step $step: auto skip_ad", "ok", snap.pkg)
                        history.add("step $step: auto_skip_ad clicked")
                        Thread.sleep(800)
                        continue@loop
                    }

                    if (prevFingerprint != 0 && prevFingerprint == snap.fingerprint && history.lastOrNull()?.contains("wait") != true) {
                        unchangedStreak++
                        if (unchangedStreak >= 1) {
                            history.add("note: screen did not change after previous step — verify target or try tap_xy/scroll/paste")
                        }
                    } else {
                        unchangedStreak = 0
                    }
                    prevFingerprint = snap.fingerprint

                    val answer = GeminiClient.agentStep(
                        key = key,
                        model = model,
                        goal = goal,
                        history = history,
                        screen = snap.text,
                        provider = provider,
                        customBaseUrl = customBaseUrl,
                        resolvedContext = contextBlock,
                        autoSend = autoSend,
                        stepNum = step,
                        maxSteps = 32
                    ) ?: continue@loop

                    val action = answer.optString("action").lowercase().trim()
                    val reason = answer.optString("reason").trim()
                    val proof = answer.optString("proof").trim()
                    val bubble = answer.optString("bubble").trim()
                    val idx = answer.optInt("index", -1)
                    val tapX = answer.optDouble("x", 0.0).toFloat()
                    val tapY = answer.optDouble("y", 0.0).toFloat()
                    val waitMs = answer.optLong("waitMs", 2400L).coerceIn(900L, 4500L)
                    val submit = answer.optBoolean("submit", false)
                    val url = answer.optString("url").trim()
                    val text = HinglishConverter.toHinglish(answer.optString("text"))

                    if (bubble.isNotBlank()) {
                        FloatingOrbService.postBubble(appCtx, bubble, reason, 10_000L)
                    } else if (reason.isNotBlank()) {
                        FloatingOrbService.postBubble(appCtx, reason.take(64), "", 8_000L)
                    }
                    NovaState.recordAgentStep("CrossAppAgent", "step $step: $action", "running", bubble.ifEmpty { reason })
                    history.add("step $step: $action idx=$idx text=${text.take(40)} ($reason)")

                    when (action) {
                        "click" -> {
                            val node = snap.nodes.getOrNull(idx)
                            if (node != null) click(node)
                            else if (tapX > 0f && tapY > 0f) tap(tapX, tapY)
                        }
                        "tap_xy" -> if (tapX > 0f && tapY > 0f) tap(tapX, tapY)
                        "long_press" -> {
                            val node = snap.nodes.getOrNull(idx)
                            if (node != null) longPressNode(node)
                            else if (tapX > 0f && tapY > 0f) longPressXY(tapX, tapY)
                        }
                        "type" -> {
                            val target = if (idx >= 0) snap.nodes.getOrNull(idx)
                            else snap.nodes.firstOrNull { it.isEditable && it.isFocused }
                                ?: snap.nodes.firstOrNull { it.isEditable }
                            if (target != null && !target.isPassword) {
                                typeIntoTarget(target, text, submit)
                            }
                        }
                        "scroll_down" -> {
                            val ok = snap.nodes.firstOrNull { it.isScrollable }
                                ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
                            if (!ok) swipeVertical(down = true)
                        }
                        "scroll_up" -> {
                            val ok = snap.nodes.firstOrNull { it.isScrollable }
                                ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true
                            if (!ok) swipeVertical(down = false)
                        }
                        "enter" -> {
                            val n = snap.nodes.firstOrNull { it.isEditable && it.isFocused }
                                ?: snap.nodes.firstOrNull { it.isEditable }
                            if (Build.VERSION.SDK_INT >= 30 && n != null) {
                                n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                            }
                        }
                        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                        "open_app" -> {
                            val appName = text.ifBlank { reason }
                            val hit = openAppByName(appIndex, appName)
                            if (hit != null) {
                                FloatingOrbService.postBubble(appCtx, "${hit.label} open ho gaya!", "", 8000L)
                                Thread.sleep(1200)
                            } else {
                                val fallbackUrl = guessWebUrlForService(appName)
                                if (fallbackUrl != null) {
                                    WebAgentActivity.launchAutonomous(appCtx, fallbackUrl, goal)
                                    succeeded = true
                                    outcome = "$appName app phone me nahi tha, Nova Web Agent me $fallbackUrl khol diya hai."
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
                            break@loop
                        }
                        "share_last_image" -> {
                            val shared = shareLatestSavedImage(appIndex, text)
                            history.add("share_last_image result=$shared target=$text")
                            Thread.sleep(1400)
                        }
                        "skip_ad" -> {
                            val node = snap.nodes.getOrNull(idx) ?: findBestAdDismissNode(snap)
                            if (node != null) click(node)
                            else if (tapX > 0f && tapY > 0f) tap(tapX, tapY)
                            else performGlobalAction(GLOBAL_ACTION_BACK)
                            Thread.sleep(800)
                        }
                        "wait" -> {
                            val detail = reason.ifEmpty { "Wait kar raha hoon..." }
                            FloatingOrbService.postBubble(appCtx, bubble.ifEmpty { "Generating / Loading..." }, detail, waitMs + 2500L)
                            Thread.sleep(waitMs)
                        }
                        "ask_confirm" -> {
                            val sendNode = snap.nodes.getOrNull(idx)
                            val sendRect = Rect()
                            sendNode?.getBoundsInScreen(sendRect)
                            val cx = if (sendRect.width() > 0) sendRect.exactCenterX() else tapX
                            val cy = if (sendRect.height() > 0) sendRect.exactCenterY() else tapY
                            val confirmPrompt = bubble.ifEmpty { "Sab ready hai! Final Send kar doon?" }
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
                                detail = reason.ifEmpty { goal.take(120) },
                                confirmLabel = "Confirm Send",
                                cancelLabel = "Cancel",
                                onConfirm = { pendingConfirmSignal = true },
                                onCancel = { pendingConfirmSignal = false }
                            )
                            if (!Prefs.liveBubbleEnabled(appCtx)) {
                                say("$confirmPrompt — Haan ya Cancel bolo.")
                            }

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

                            val fresh = snapshot()
                            val freshNode = if (idx >= 0) fresh?.nodes?.getOrNull(idx) else null
                            var clicked = false
                            if (freshNode != null) {
                                clicked = click(freshNode)
                            }
                            if (!clicked && cx > 0f && cy > 0f) {
                                clicked = tap(cx, cy)
                            }
                            history.add("step $step: confirmed_send clicked=$clicked")
                            FloatingOrbService.postBubble(appCtx, "Send kar raha hoon...", "Delivery verify ho rahi hai", 8000L)
                            Thread.sleep(1800)
                        }
                        "done" -> {
                            succeeded = true
                            val msg = proof.ifBlank { reason }.ifBlank { "Kaam poora ho gaya." }
                            outcome = if (bubble.isNotBlank() && bubble != msg) "$bubble — $msg" else msg
                            break@loop
                        }
                        "fail" -> {
                            succeeded = false
                            outcome = reason.ifBlank { "Screen par aage nahi badh paya." }
                            break@loop
                        }
                    }
                }
            } catch (e: Exception) {
                outcome = "Error: ${e.message}"
            } finally {
                agentRunning = false
                NovaState.setOverlayGlow(false)
                val title = if (succeeded) "Kaam poora ho gaya ✅" else "Agent Update"
                FloatingOrbService.postBubble(appCtx, title, outcome, 11_000L)
                NovaState.recordAgentStep(
                    "CrossAppAgent",
                    if (succeeded) "Completed" else "Stopped",
                    if (succeeded) "done" else "info",
                    outcome
                )
                if (onComplete != null) {
                    main.post { onComplete.invoke(succeeded, outcome) }
                } else {
                    say(outcome)
                }
            }
        }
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

    private fun isLikelyAdScreen(screenText: String): Boolean {
        val low = screenText.lowercase()
        return low.contains("sponsored") || low.contains("advertisement") ||
            low.contains("google ads") || low.contains("ad_skip") ||
            low.contains("skip ad") || low.contains("close ad") ||
            low.contains("interstitial")
    }

    private fun findBestAdDismissNode(snap: Snap): AccessibilityNodeInfo? {
        for (n in snap.nodes) {
            if (!n.isVisibleToUser) continue
            val t = n.text?.toString().orEmpty()
            val d = n.contentDescription?.toString().orEmpty()
            val id = n.viewIdResourceName.orEmpty()
            if (isAdOrDismissLabel(t, id) || isAdOrDismissLabel(d, id)) {
                return n
            }
        }
        return null
    }

    private fun typeIntoTarget(node: AccessibilityNodeInfo, text: String, submit: Boolean): Boolean {
        if (node.isPassword) return false
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        Thread.sleep(140)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        Thread.sleep(120)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        Thread.sleep(180)
        node.refresh()
        val after = node.text?.toString().orEmpty()
        if (!ok || (text.isNotEmpty() && after.isBlank())) {
            // Compose / WebView fields often require an actual coordinate tap before accepting focus/paste
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) {
                tap(r.exactCenterX(), r.exactCenterY())
                Thread.sleep(280)
            }
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("nova_type", text))
            val focusedTarget = rootInActiveWindow?.let { root ->
                findNode(root) { it.isEditable && it.isFocused && !it.isPassword }
                    ?: findNode(root) { it.isEditable && !it.isPassword }
            } ?: node
            focusedTarget.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            ok = focusedTarget.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            Thread.sleep(200)
        }
        if (ok && submit) {
            Thread.sleep(260)
            var sent = false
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
                if (btn != null) {
                    sent = click(btn)
                }
            }
            if (!sent && Build.VERSION.SDK_INT >= 30) {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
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

    private fun swipeVertical(down: Boolean): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val yStart = if (down) dm.heightPixels * 0.74f else dm.heightPixels * 0.28f
        val yEnd = if (down) dm.heightPixels * 0.28f else dm.heightPixels * 0.74f
        val p = Path().apply { moveTo(x, yStart); lineTo(x, yEnd) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 320))
            .build()
        return dispatchGesture(g, null, null)
    }

    private fun openAppByName(index: AppIndex, query: String): AppInfo? {
        val clean = query.trim().lowercase()
        val resolved = when {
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
            else -> null
        } ?: index.bestMatch(clean)?.takeIf { it.second >= 0.62 }?.first
            ?: return null
        val launch = packageManager.getLaunchIntentForPackage(resolved.pkg) ?: return null
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { startActivity(launch) }.isSuccess) resolved else null
    }

    private fun guessWebUrlForService(name: String): String? {
        val k = name.trim().lowercase()
        return when {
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

    // ---- Nova v8.0 Ultimate Hands-Free System & Screen Control ----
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
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val y1 = dm.heightPixels * (if (down) 0.72f else 0.28f)
        val y2 = dm.heightPixels * (if (down) 0.28f else 0.72f)
        val p = Path().apply { moveTo(cx, y1); lineTo(cx, y2) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 260))
            .build()
        return dispatchGesture(g, null, null)
    }

    fun clickByText(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (payApps.any { pkg.contains(it) }) return false
        val exact = findNode(root) { n ->
            val t = n.text?.toString()?.trim()?.lowercase().orEmpty()
            val d = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            (t == q || d == q) && !n.isPassword
        }
        val fuzzy = exact ?: findNode(root) { n ->
            val t = n.text?.toString()?.trim()?.lowercase().orEmpty()
            val d = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            (t.contains(q) || d.contains(q)) && !n.isPassword
        }
        return if (fuzzy != null) click(fuzzy) else false
    }

    fun typeIntoFocused(textToType: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (payApps.any { pkg.contains(it) }) return false
        val target = findNode(root) { it.isEditable && it.isFocused && !it.isPassword }
            ?: findNode(root) { it.isEditable && !it.isPassword }
            ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val b = Bundle()
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, textToType)
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
    }



    /**
     * Universal Screen Text Typing (Nova v12.0):
     * - Matches editable field by optional hint/label/id/desc (e.g. "search", "name", "message")
     *   or falls back to focused / first visible non-password editable node.
     * - Tries ACTION_SET_TEXT first, safely retries once via Clipboard ACTION_PASTE if unsupported.
     * - Optionally presses IME Enter / clicks Search/Submit button when [submit] is true.
     * - Strictly blocks password fields and payment apps.
     */
    fun typeIntoField(fieldHint: String?, textToType: String, submit: Boolean = false): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (payApps.any { pkg.contains(it) }) return false

        val hintLow = fieldHint?.trim()?.lowercase().orEmpty()
        var target: AccessibilityNodeInfo? = null
        if (hintLow.isNotEmpty()) {
            target = findNode(root) { n ->
                if (!n.isEditable || n.isPassword || !n.isVisibleToUser) return@findNode false
                val id = n.viewIdResourceName?.lowercase().orEmpty()
                val t = n.text?.toString()?.lowercase().orEmpty()
                val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                val h = if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString()?.lowercase().orEmpty() else ""
                id.contains(hintLow) || t.contains(hintLow) || d.contains(hintLow) || h.contains(hintLow)
            }
            // If user asked for "search box", tap any Search button/icon first to open editable search bar!
            if (target == null && (hintLow.contains("search") || hintLow.contains("find"))) {
                val searchBtn = findNode(root) { n ->
                    if (!n.isVisibleToUser || n.isPassword) return@findNode false
                    val id = n.viewIdResourceName?.lowercase().orEmpty()
                    val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                    val t = n.text?.toString()?.lowercase().orEmpty()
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
            // Safe retry via Clipboard ACTION_PASTE for WebViews / custom text inputs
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
                    val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                    val t = n.text?.toString()?.lowercase().orEmpty()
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
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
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
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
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

    /**
     * Hands-free Quick Settings Tile toggle for Android 10-16 (OriginOS, FuntouchOS, MIUI, OneUI, AOSP):
     *   1) Opens Quick Settings shade
     *   2) Searches page 1 (and swipes to page 2 if not found) for any matching tile alias
     *   3) Inspects current ON/OFF state (checked/selected/stateDescription/subtitle)
     *   4) Toggles ONLY if needed, supports Android 12+ combined "Internet" panel for Wi-Fi / Mobile Data,
     *      and closes the shade cleanly back to the user's app.
     */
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

            // Android 12+ combined "Internet" tile fallback for Wi-Fi / Mobile Data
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
            node.stateDescription?.toString()?.lowercase().orEmpty()
        } else ""
        val combined = buildString {
            append(stateDesc).append(' ')
            append(node.contentDescription?.toString()?.lowercase().orEmpty()).append(' ')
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
        n.text?.toString()?.let { sb.append(it.lowercase()).append(' ') }
        n.contentDescription?.toString()?.let { sb.append(it.lowercase()).append(' ') }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            sb.append(collectNodeTexts(c, depth + 1))
        }
        return sb.toString()
    }

    private fun findTileInCurrentWindow(aliases: List<String>): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        val lowerAliases = aliases.map { it.lowercase() }
        // First pass: clickable tile whose own text/desc matches
        val exact = findNode(root) { n ->
            if (!n.isVisibleToUser || n.isPassword) return@findNode false
            val t = n.text?.toString()?.trim()?.lowercase().orEmpty()
            val d = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            lowerAliases.any { a -> t == a || d == a || d.startsWith("$a,") || d.startsWith("$a ") || t.startsWith("$a ") }
        }
        if (exact != null) return exact
        // Second pass: substring match
        return findNode(root) { n ->
            if (!n.isVisibleToUser || n.isPassword) return@findNode false
            val t = n.text?.toString()?.trim()?.lowercase().orEmpty()
            val d = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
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
