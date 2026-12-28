package com.nova.assistant

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

enum class SkillRunStatus {
    COMPLETED,
    CANCELLED,
    TIMED_OUT,
    NEEDS_CONFIRMATION,
    BLOCKED,
    FAILED
}

data class SkillRunResult(
    val status: SkillRunStatus,
    val message: String,
    val stepOutputs: List<String> = emptyList(),
    val pausedStepIndex: Int = -1
)

interface SkillExecutionEnvironment {
    fun speak(text: String): String
    fun updateConfig(key: String, value: String): NovaConfig.ConfigValidationResult
    fun httpGetSummary(url: String, prompt: String): String
    fun runAppAction(action: SafeAppAction, target: String, extraText: String): String
}

/**
 * Coroutine-backed sequential execution engine for Dynamic Skills.
 * - Matches incoming voice/chat transcripts against enabled skill triggers BEFORE general LLM chat.
 * - Enforces per-step 15s timeout, "ruko"/"cancel" abort, SensitiveActionGuard hard-blocks,
 *   WhatsApp 1:1 ask-first restriction, and confirmation pause before sensitive/external steps.
 */
object DynamicSkillRunner {

    const val STEP_TIMEOUT_MS = 15_000L

    @Volatile
    var isRunning: Boolean = false
        private set

    private val cancelRequested = AtomicBoolean(false)

    @Volatile
    private var activeJob: Job? = null

    fun cancelActiveRun() {
        cancelRequested.set(true)
        runCatching { activeJob?.cancel(CancellationException("Cancelled by user")) }
    }

    fun isCancelPhrase(raw: String): Boolean {
        if (WakeStopDetector.isStopCommand(raw)) return true
        val low = HinglishConverter.toHinglish(raw)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (low.isEmpty()) return false
        val toks = low.split(" ")
        return low in setOf("ruko", "ruk jao", "cancel", "stop", "band karo", "abort", "chhodo", "rehne do") ||
            (toks.size <= 3 && (toks.contains("ruko") || toks.contains("cancel")))
    }

    fun normalizeForMatch(raw: String): String {
        return HinglishConverter.toHinglish(raw)
            .lowercase(Locale.ROOT)
            .replace(Regex("^(?:hey|hi|hello|okay|ok)?\\s*nova\\b\\s*"), "")
            .replace(Regex("[^a-z0-9\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun findMatch(context: Context, rawTranscript: String): DynamicSkill? =
        findMatch(DynamicSkillStore.get(context).all(), rawTranscript)

    fun findMatch(skills: List<DynamicSkill>, rawTranscript: String): DynamicSkill? {
        val cleanInput = normalizeForMatch(rawTranscript)
        if (cleanInput.isBlank()) return null

        val enabledSkills = skills.filter { it.enabled }
        if (enabledSkills.isEmpty()) return null

        // 1. Exact or polite-suffix normalized match
        for (skill in enabledSkills) {
            for (rawTrig in skill.triggerPhrases) {
                val trig = normalizeForMatch(rawTrig)
                if (trig.isBlank()) continue
                if (cleanInput == trig ||
                    cleanInput == "$trig chalu karo" ||
                    cleanInput == "$trig on karo" ||
                    cleanInput == "$trig start karo" ||
                    cleanInput == "run $trig" ||
                    cleanInput == "start $trig"
                ) {
                    return skill
                }
            }
        }

        // 2. Word-boundary phrase match (longest trigger wins)
        var bestBoundarySkill: DynamicSkill? = null
        var bestBoundaryLen = 0
        for (skill in enabledSkills) {
            for (rawTrig in skill.triggerPhrases) {
                val trig = normalizeForMatch(rawTrig)
                if (trig.length < 4) continue
                val regex = Regex("\\b${Regex.escape(trig)}\\b")
                if (regex.containsMatchIn(cleanInput) && trig.length > bestBoundaryLen) {
                    bestBoundarySkill = skill
                    bestBoundaryLen = trig.length
                }
            }
        }
        if (bestBoundarySkill != null) return bestBoundarySkill

        // 3. Fuzzy match fallback for slight STT variations
        var bestFuzzySkill: DynamicSkill? = null
        var bestSim = 0.0
        for (skill in enabledSkills) {
            for (rawTrig in skill.triggerPhrases) {
                val trig = normalizeForMatch(rawTrig)
                if (trig.length < 5) continue
                val sim = Normalizer.similarity(cleanInput, trig)
                if (sim >= 0.84 && sim > bestSim) {
                    bestSim = sim
                    bestFuzzySkill = skill
                }
            }
        }
        return bestFuzzySkill
    }

    fun stepRequiresConfirmation(skill: DynamicSkill, step: SkillStep): Boolean {
        if (skill.requiresConfirmation) return true
        if (step.type == SkillStepType.HTTP_GET_SUMMARY) return true
        if (step.type == SkillStepType.APP_ACTION && step.resolvedAppAction() == SafeAppAction.WHATSAPP_PREPARE_REPLY) {
            return true
        }
        return false
    }

    fun buildStepConfirmationPrompt(skill: DynamicSkill, step: SkillStep): String = when (step.type) {
        SkillStepType.HTTP_GET_SUMMARY ->
            "Confirm karu: '${skill.name}' ke liye ${step.url} se summary fetch karu? Haan ya Nahi bolo."
        SkillStepType.APP_ACTION -> when (step.resolvedAppAction()) {
            SafeAppAction.WHATSAPP_PREPARE_REPLY -> {
                val who = step.target.ifBlank { "contact" }
                "Confirm karu: $who ke liye WhatsApp reply prepare karu? Haan ya Nahi bolo."
            }
            else -> "Confirm karu: '${skill.name}' ka agla step (${step.action}) chalau? Haan ya Nahi bolo."
        }
        else -> "Confirm karu: '${skill.name}' skill chalau? Haan ya Nahi bolo."
    }

    suspend fun runSkill(
        skill: DynamicSkill,
        env: SkillExecutionEnvironment,
        startStepIndex: Int = 0,
        alreadyConfirmed: Boolean = false,
        stepTimeoutMs: Long = STEP_TIMEOUT_MS,
        onConfirm: (suspend (String) -> Boolean)? = null
    ): SkillRunResult {
        if (!skill.enabled) {
            return SkillRunResult(
                status = SkillRunStatus.BLOCKED,
                message = "'${skill.name}' abhi disabled hai."
            )
        }
        if (SensitiveActionGuard.isHardBlockedGoal(skill.name) ||
            skill.triggerPhrases.any { SensitiveActionGuard.isHardBlockedGoal(it) }
        ) {
            return SkillRunResult(
                status = SkillRunStatus.BLOCKED,
                message = "Security Guard: Sensitive banking/UPI/OTP/password skill blocked hai."
            )
        }

        cancelRequested.set(false)
        AiRouter.resetCancellation()
        isRunning = true
        val outputs = ArrayList<String>()
        var confirmedInRun = alreadyConfirmed

        try {
            for (idx in startStepIndex.coerceAtLeast(0) until skill.steps.size) {
                if (cancelRequested.get() || AiRouter.isCancelled()) {
                    return SkillRunResult(
                        status = SkillRunStatus.CANCELLED,
                        message = "'${skill.name}' cancel kar diya.",
                        stepOutputs = outputs
                    )
                }

                val step = skill.steps[idx]
                val stepCombined = step.params.values.joinToString(" ")
                if (SensitiveActionGuard.isHardBlockedGoal(stepCombined)) {
                    return SkillRunResult(
                        status = SkillRunStatus.BLOCKED,
                        message = "Security Guard ne step ${idx + 1} block kiya.",
                        stepOutputs = outputs
                    )
                }

                if (!confirmedInRun && stepRequiresConfirmation(skill, step)) {
                    val prompt = buildStepConfirmationPrompt(skill, step)
                    if (onConfirm == null) {
                        return SkillRunResult(
                            status = SkillRunStatus.NEEDS_CONFIRMATION,
                            message = prompt,
                            stepOutputs = outputs,
                            pausedStepIndex = idx
                        )
                    }
                    val ok = onConfirm(prompt)
                    if (!ok || cancelRequested.get() || AiRouter.isCancelled()) {
                        return SkillRunResult(
                            status = SkillRunStatus.CANCELLED,
                            message = "Theek hai, '${skill.name}' cancel kar diya.",
                            stepOutputs = outputs
                        )
                    }
                    confirmedInRun = true
                }

                val stepResult = try {
                    withTimeout(stepTimeoutMs.coerceAtLeast(100L)) {
                        executeSingleStep(step, env)
                    }
                } catch (_: TimeoutCancellationException) {
                    return SkillRunResult(
                        status = SkillRunStatus.TIMED_OUT,
                        message = "'${skill.name}' ka step ${idx + 1} timeout ho gaya (15s limit).",
                        stepOutputs = outputs
                    )
                } catch (_: CancellationException) {
                    return SkillRunResult(
                        status = SkillRunStatus.CANCELLED,
                        message = "'${skill.name}' cancel kar diya.",
                        stepOutputs = outputs
                    )
                }

                if (stepResult.blocked) {
                    return SkillRunResult(
                        status = SkillRunStatus.BLOCKED,
                        message = stepResult.output,
                        stepOutputs = outputs
                    )
                }
                if (stepResult.output.isNotBlank()) {
                    outputs.add(stepResult.output)
                }
            }

            val doneLine = buildCompletionMessage(skill, outputs)
            return SkillRunResult(
                status = SkillRunStatus.COMPLETED,
                message = doneLine,
                stepOutputs = outputs
            )
        } finally {
            isRunning = false
            activeJob = null
        }
    }

    private data class SingleStepOutcome(val output: String, val blocked: Boolean = false)

    private suspend fun executeSingleStep(
        step: SkillStep,
        env: SkillExecutionEnvironment
    ): SingleStepOutcome {
        return when (step.type) {
            SkillStepType.SPEAK -> {
                val msg = HinglishConverter.toHinglish(step.text).trim()
                SingleStepOutcome(env.speak(msg))
            }
            SkillStepType.UPDATE_CONFIG -> {
                val res = env.updateConfig(step.key, step.value)
                if (!res.ok) {
                    SingleStepOutcome(res.error, blocked = true)
                } else {
                    SingleStepOutcome("${res.normalizedKey} set to ${res.normalizedValue}.")
                }
            }
            SkillStepType.HTTP_GET_SUMMARY -> {
                if (!DynamicSkillStore.isValidHttpsUrl(step.url)) {
                    SingleStepOutcome("Security Guard: Sirf public https:// URL allowed hai.", blocked = true)
                } else {
                    SingleStepOutcome(env.httpGetSummary(step.url, step.text))
                }
            }
            SkillStepType.APP_ACTION -> {
                val act = step.resolvedAppAction()
                    ?: return SingleStepOutcome("Action whitelist me nahi hai.", blocked = true)
                if (act == SafeAppAction.WHATSAPP_PREPARE_REPLY) {
                    val tLow = step.target.lowercase(Locale.ROOT)
                    if (tLow.contains("group") || tLow.contains("broadcast")) {
                        return SingleStepOutcome("WhatsApp group replies allowed nahi hain.", blocked = true)
                    }
                }
                SingleStepOutcome(env.runAppAction(act, step.target, step.text))
            }
            SkillStepType.WAIT -> {
                val totalMs = step.seconds.coerceIn(1, 30) * 1000L
                var elapsed = 0L
                while (elapsed < totalMs) {
                    if (cancelRequested.get() || AiRouter.isCancelled()) {
                        throw CancellationException("WAIT cancelled")
                    }
                    val slice = minOf(200L, totalMs - elapsed)
                    delay(slice)
                    elapsed += slice
                }
                SingleStepOutcome("")
            }
        }
    }

    private fun buildCompletionMessage(skill: DynamicSkill, outputs: List<String>): String {
        val meaningful = outputs.filter { it.isNotBlank() }
        val base = "Done, ${skill.name} chalu ho gaya."
        if (meaningful.isEmpty()) return base
        // Include concise substantive results (spoken/HTTP/action lines) cleanly
        val joined = meaningful.joinToString(" ")
        return if (joined.equals(base, ignoreCase = true)) base else "$joined $base"
    }

    /**
     * Synchronous Android runtime bridge for ActionExecutor / ListenService / Resolver.
     * Supports interactive confirmation pause via ActionExecutor.PendingConfirmation.
     */
    fun runSkillBlocking(
        context: Context,
        index: AppIndex,
        skill: DynamicSkill,
        startStepIndex: Int = 0,
        alreadyConfirmed: Boolean = false
    ): String {
        val env = AndroidSkillEnvironment(context.applicationContext, index)
        val onMainThread = runCatching {
            android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        }.getOrDefault(false)
        val res = if (onMainThread) {
            java.util.concurrent.CompletableFuture.supplyAsync {
                runBlocking {
                    runSkill(
                        skill = skill,
                        env = env,
                        startStepIndex = startStepIndex,
                        alreadyConfirmed = alreadyConfirmed
                    )
                }
            }.get()
        } else {
            runBlocking {
                runSkill(
                    skill = skill,
                    env = env,
                    startStepIndex = startStepIndex,
                    alreadyConfirmed = alreadyConfirmed
                )
            }
        }
        if (res.status == SkillRunStatus.NEEDS_CONFIRMATION && res.pausedStepIndex >= 0) {
            val nextIdx = res.pausedStepIndex
            ActionExecutor.pending = ActionExecutor.PendingConfirmation(
                prompt = res.message,
                onConfirm = {
                    runSkillBlocking(
                        context = context,
                        index = index,
                        skill = skill,
                        startStepIndex = nextIdx,
                        alreadyConfirmed = true
                    )
                },
                onCancel = {
                    "Theek hai, '${skill.name}' cancel kar diya."
                }
            )
        }
        return res.message
    }

    class AndroidSkillEnvironment(
        private val context: Context,
        private val index: AppIndex
    ) : SkillExecutionEnvironment {

        override fun speak(text: String): String {
            runCatching { FloatingOrbService.postBubble(context, text, "", 4500L) }
            return text
        }

        override fun updateConfig(key: String, value: String): NovaConfig.ConfigValidationResult =
            NovaConfig.apply(context, key, value)

        override fun httpGetSummary(url: String, prompt: String): String {
            if (!DynamicSkillStore.isValidHttpsUrl(url)) {
                return "Security Guard: Sirf public https:// URL allowed hai."
            }
            if (!PhoneInfoHelper.isOnline(context)) {
                return "Internet off hai, isliye URL fetch nahi ho paya."
            }
            val resp = runCatching { HttpClient.get(url, trackActive = true) }.getOrNull()
                ?: return "URL fetch karne me network error aaya."
            if (resp.code !in 200..299) {
                return "Website se HTTP ${resp.code} mila."
            }
            val plain = resp.body
                .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
                .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(3500)
            if (plain.isBlank()) return "Page par readable text nahi mila."
            val instruction = prompt.ifBlank { "Summarize this content in 1-2 short natural Roman Hinglish sentences without markdown." }
            return if (Prefs.hasAi(context)) {
                GeminiClient.askWithAgentPrompt(
                    context = context,
                    systemPrompt = "Summarize web content in concise, natural Roman Hinglish (max 2 sentences, no markdown).",
                    userMessage = "$instruction\n\nContent:\n$plain",
                    keepContext = false,
                    maxTokens = 200
                )
            } else {
                plain.take(220)
            }
        }

        override fun runAppAction(action: SafeAppAction, target: String, extraText: String): String {
            val parser = CommandParser(index)
            return when (action) {
                SafeAppAction.OPEN_APP -> {
                    val cmd = parser.parse("open $target")
                    ActionExecutor.executeSync(context, index, cmd)
                }
                SafeAppAction.SET_TIMER -> {
                    val mins = target.filter { it.isDigit() }.toIntOrNull() ?: 0
                    val q = target.ifBlank { "timer" }
                    TimerManager.handleVoiceCommand(context, q, mins)
                }
                SafeAppAction.TOGGLE_DND -> {
                    val desiredOn = when (target.trim().lowercase(Locale.ROOT)) {
                        "on", "true", "1" -> true
                        "off", "false", "0" -> false
                        else -> null
                    }
                    ConnectivityControlHelper.toggle(context, "dnd", desiredOn)
                }
                SafeAppAction.YOUTUBE_SEARCH -> {
                    val yt = index.byPackage("com.google.android.youtube")
                        ?: AppInfo("YouTube", "com.google.android.youtube")
                    val cmd = Command(
                        kind = Kind.SEARCH,
                        app = yt,
                        query = target,
                        heard = "youtube par $target search karo"
                    )
                    ActionExecutor.executeSync(context, index, cmd)
                }
                SafeAppAction.RAIL_STATUS -> {
                    RailRadarHelper.getLiveTrainStatusVoice(context, target)
                }
                SafeAppAction.WHATSAPP_PREPARE_REPLY -> {
                    val tLow = target.lowercase(Locale.ROOT)
                    if (tLow.contains("group") || tLow.contains("broadcast")) {
                        return "WhatsApp group replies allowed nahi hain."
                    }
                    val draft = extraText.ifBlank { "Haan, abhi message dekhta hoon." }
                    val msgTarget = NovaNotificationListener.findTarget(Normalizer.key(target))
                    if (msgTarget != null) {
                        val cmd = Command(
                            kind = Kind.REPLY,
                            contact = msgTarget.sender,
                            contactKey = Normalizer.key(msgTarget.sender),
                            body = draft,
                            heard = "reply to ${msgTarget.sender}: $draft"
                        )
                        ActionExecutor.executeSync(context, index, cmd)
                    } else {
                        val contactLabel = target.ifBlank { "1:1 contact" }
                        "$contactLabel ke liye 1:1 WhatsApp reply ready hai: \"$draft\". Bhejne ke liye confirm karein."
                    }
                }
            }
        }
    }
}
