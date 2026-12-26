package com.nova.assistant

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet

enum class ListenMode {
    STOPPED,
    LOADING_MODEL,
    WAKE_LISTENING,
    COMMAND_LISTENING,
    PROCESSING,
    SPEAKING,
    MIC_CONFLICT,
    ERROR_RECOVERING
}

/** Lightweight observable state bus connecting ListenService, Agents, and MainActivity dashboard. */
object NovaState {
    @Volatile var mode: ListenMode = ListenMode.STOPPED
    @Volatile var statusMessage: String = "Stopped"
    @Volatile var lastHeard: String = ""
    @Volatile var lastReply: String = ""
    @Volatile var activeAgent: String = "Main Assistant"
    @Volatile var sessionRemainingSec: Int = 0
    @Volatile var micActive: Boolean = false
    @Volatile var modelProgress: Int = -1
    @Volatile var neuralWakeReady: Boolean = false
    @Volatile var multiPhraseWakeReady: Boolean = false
    @Volatile var lastWakePhrase: String = ""
    @Volatile var lastErrorReason: String = ""
    @Volatile var serviceStartedAtMs: Long = 0L
    @Volatile var batteryAtStartPct: Int = -1
    @Volatile var wakeTriggerCount: Int = 0
    @Volatile var falseTriggersBlockedCount: Int = 0
    @Volatile var noiseFloorRms: Int = 0
    @Volatile var headsetConnected: Boolean = false
    @Volatile var lastMicRms: Int = 0
    @Volatile var audioSourceName: String = "VOICE_RECOGNITION"
    @Volatile var taskRunning: Boolean = false
    @Volatile var taskGoal: String = ""
    @Volatile var taskProgressSummary: String = "Idle"

    // Live floating Edge Glow + Action Bubble + Confirmation Overlay state
    @Volatile var overlayGlowActive: Boolean = false
    @Volatile var liveBubbleTitle: String = ""
    @Volatile var liveBubbleDetail: String = ""
    @Volatile var liveBubbleConfirmLabel: String = ""
    @Volatile var liveBubbleCancelLabel: String = ""
    @Volatile var liveBubbleExpiresAtMs: Long = 0L
    @Volatile var onBubbleConfirm: (() -> Unit)? = null
    @Volatile var onBubbleCancel: (() -> Unit)? = null
    @Volatile var onBubbleStop: (() -> Unit)? = null

    // v18.0 Ultra Autopilot HUD, Pause/Resume, OTP/Input Pause & Completion Summary Card state
    @Volatile var autopilotActive: Boolean = false
    @Volatile var autopilotPaused: Boolean = false
    @Volatile var autopilotStep: Int = 0
    @Volatile var autopilotMaxSteps: Int = 45
    @Volatile var autopilotActionLabel: String = ""
    @Volatile var autopilotGoalSummary: String = ""
    @Volatile var autopilotVoiceMuted: Boolean = false

    @Volatile var autopilotWaitingInputPrompt: String = ""
    @Volatile var autopilotWaitingInputType: String = ""
    @Volatile var onAutopilotUserInput: ((String) -> Unit)? = null
    @Volatile var onAutopilotUserCancel: (() -> Unit)? = null

    @Volatile var summaryCardVisible: Boolean = false
    @Volatile var summaryCardTitle: String = ""
    @Volatile var summaryCardBody: String = ""
    @Volatile var summaryCardExpiresAtMs: Long = 0L

    // v20.0 Continuous Live Hands-Free Control Mode
    @Volatile var liveControlActive: Boolean = false
    @Volatile var liveControlPaused: Boolean = false

    // v24.0 Interactive Ask-User-First WhatsApp Reply state (1:1 personal chats ONLY)
    data class PendingWhatsAppReply(
        val sender: String,
        val messageText: String,
        val target: NovaNotificationListener.ChatMessage,
        val expiresAtMs: Long
    )

    @Volatile private var pendingWhatsAppReply: PendingWhatsAppReply? = null
    private val waRecentMessagesBySender = java.util.concurrent.ConcurrentHashMap<String, ArrayDeque<String>>()

    fun recordIncomingWhatsAppContext(sender: String, messageText: String) {
        val key = sender.trim().lowercase(java.util.Locale.ROOT)
        val clean = messageText.trim()
        if (key.isBlank() || clean.isBlank()) return
        synchronized(waRecentMessagesBySender) {
            val q = waRecentMessagesBySender.getOrPut(key) { ArrayDeque() }
            if (q.lastOrNull() != clean) {
                q.addLast(clean)
                while (q.size > 5) q.removeFirst()
            }
        }
    }

    fun recentWhatsAppContextFor(sender: String): List<String> {
        val key = sender.trim().lowercase(java.util.Locale.ROOT)
        if (key.isBlank()) return emptyList()
        synchronized(waRecentMessagesBySender) {
            return waRecentMessagesBySender[key]?.toList().orEmpty()
        }
    }

    fun setPendingWhatsAppReply(target: NovaNotificationListener.ChatMessage, ttlMs: Long = 60_000L) {
        pendingWhatsAppReply = PendingWhatsAppReply(
            sender = target.sender,
            messageText = target.messageText,
            target = target,
            expiresAtMs = System.currentTimeMillis() + ttlMs
        )
        notifyListeners()
    }

    fun peekPendingWhatsAppReply(nowMs: Long = System.currentTimeMillis()): PendingWhatsAppReply? {
        val cur = pendingWhatsAppReply ?: return null
        if (nowMs > cur.expiresAtMs) {
            pendingWhatsAppReply = null
            return null
        }
        return cur
    }

    fun clearPendingWhatsAppReply() {
        pendingWhatsAppReply = null
        notifyListeners()
    }

    data class AgentStepEntry(
        val agent: String,
        val step: String,
        val status: String,
        val detail: String,
        val timestampMs: Long = System.currentTimeMillis()
    )

    val agentTrace = CopyOnWriteArrayList<AgentStepEntry>()

    private val main: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let { Handler(it) } }.getOrNull()
    }
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun recordAgentStep(agent: String, step: String, status: String, detail: String) {
        agentTrace.add(0, AgentStepEntry(agent, step, status, detail.take(180)))
        while (agentTrace.size > 30) {
            runCatching { agentTrace.removeAt(agentTrace.lastIndex) }
        }
        taskProgressSummary = "$agent · $step ($status)"
        notifyListeners()
    }

    fun setTaskProgress(running: Boolean, goal: String, summary: String) {
        taskRunning = running
        taskGoal = goal
        taskProgressSummary = summary
        notifyListeners()
    }

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    fun update(
        mode: ListenMode = this.mode,
        status: String = this.statusMessage,
        heard: String = this.lastHeard,
        reply: String = this.lastReply,
        activeAgent: String = this.activeAgent,
        remainingSec: Int = this.sessionRemainingSec,
        micActive: Boolean = this.micActive,
        modelProgress: Int = this.modelProgress,
        lastErrorReason: String = this.lastErrorReason
    ) {
        this.mode = mode
        this.statusMessage = status
        this.lastHeard = heard
        this.lastReply = reply
        this.activeAgent = activeAgent
        this.sessionRemainingSec = remainingSec
        this.micActive = micActive
        this.modelProgress = modelProgress
        this.lastErrorReason = lastErrorReason
        notifyListeners()
    }

    fun setOverlayGlow(active: Boolean) {
        if (this.overlayGlowActive != active) {
            this.overlayGlowActive = active
            notifyListeners()
        }
    }

    fun postBubble(
        title: String,
        detail: String = "",
        durationMs: Long = 10000L,
        onStop: (() -> Unit)? = this.onBubbleStop
    ) {
        this.liveBubbleTitle = title.trim()
        this.liveBubbleDetail = detail.trim()
        this.liveBubbleConfirmLabel = ""
        this.liveBubbleCancelLabel = ""
        this.onBubbleConfirm = null
        this.onBubbleCancel = null
        this.onBubbleStop = onStop
        this.liveBubbleExpiresAtMs = if (durationMs > 0) System.currentTimeMillis() + durationMs else Long.MAX_VALUE
        notifyListeners()
    }

    fun postConfirmBubble(
        title: String,
        detail: String = "",
        confirmLabel: String = "Confirm Send",
        cancelLabel: String = "Cancel",
        onConfirm: () -> Unit,
        onCancel: () -> Unit
    ) {
        this.liveBubbleTitle = title.trim()
        this.liveBubbleDetail = detail.trim()
        this.liveBubbleConfirmLabel = confirmLabel
        this.liveBubbleCancelLabel = cancelLabel
        this.onBubbleConfirm = onConfirm
        this.onBubbleCancel = onCancel
        this.liveBubbleExpiresAtMs = System.currentTimeMillis() + 90_000L
        notifyListeners()
    }

    fun clearBubble() {
        this.liveBubbleTitle = ""
        this.liveBubbleDetail = ""
        this.liveBubbleConfirmLabel = ""
        this.liveBubbleCancelLabel = ""
        this.onBubbleConfirm = null
        this.onBubbleCancel = null
        this.liveBubbleExpiresAtMs = 0L
        notifyListeners()
    }

    fun updateAutopilotStatus(
        active: Boolean,
        paused: Boolean = this.autopilotPaused,
        step: Int = this.autopilotStep,
        maxSteps: Int = this.autopilotMaxSteps,
        actionLabel: String = this.autopilotActionLabel,
        goalSummary: String = this.autopilotGoalSummary
    ) {
        this.autopilotActive = active
        this.autopilotPaused = if (active) paused else false
        this.autopilotStep = if (active) step else 0
        this.autopilotMaxSteps = maxSteps.coerceAtLeast(1)
        this.autopilotActionLabel = if (active) actionLabel.trim() else ""
        this.autopilotGoalSummary = if (active) goalSummary.trim() else ""
        notifyListeners()
    }

    fun postInputPrompt(
        prompt: String,
        inputType: String = "otp",
        onInput: (String) -> Unit,
        onCancel: () -> Unit
    ) {
        this.autopilotWaitingInputPrompt = prompt.trim()
        this.autopilotWaitingInputType = inputType.trim().ifEmpty { "otp" }
        this.onAutopilotUserInput = onInput
        this.onAutopilotUserCancel = onCancel
        notifyListeners()
    }

    fun clearInputPrompt() {
        this.autopilotWaitingInputPrompt = ""
        this.autopilotWaitingInputType = ""
        this.onAutopilotUserInput = null
        this.onAutopilotUserCancel = null
        notifyListeners()
    }

    fun postSummaryCard(title: String, body: String, durationMs: Long = 22_000L) {
        this.summaryCardTitle = title.trim()
        this.summaryCardBody = body.trim()
        this.summaryCardVisible = this.summaryCardTitle.isNotEmpty() || this.summaryCardBody.isNotEmpty()
        this.summaryCardExpiresAtMs = if (durationMs > 0) System.currentTimeMillis() + durationMs else Long.MAX_VALUE
        notifyListeners()
    }

    fun clearSummaryCard() {
        this.summaryCardVisible = false
        this.summaryCardTitle = ""
        this.summaryCardBody = ""
        this.summaryCardExpiresAtMs = 0L
        notifyListeners()
    }

    fun setLiveControl(active: Boolean, paused: Boolean = false) {
        this.liveControlActive = active
        this.liveControlPaused = if (active) paused else false
        notifyListeners()
    }

    fun notifyListeners() {
        main?.post {
            listeners.forEach {
                try { it() } catch (_: Exception) {}
            }
        }
    }
}
