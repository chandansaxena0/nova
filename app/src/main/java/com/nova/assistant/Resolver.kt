package com.nova.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.util.Locale
import kotlin.concurrent.thread

data class AutopilotPlan(
    val mode: String, // "direct_answer" | "local_action" | "ui_autopilot"
    val goal: String,
    val targetApp: String,
    val subGoals: List<String>,
    val initialSpeech: String,
    val screenContext: String = ""
)

/**
 * AI-First Natural Speech Understanding & Goal Planner (Nova v18.0 Ultra Autopilot):
 *   1) Crisp 1-step local shortcut (flashlight/timer/alarm/volume/simple open/story/weather) -> immediate offline execution.
 *   2) Casual, multi-sentence, or app-interaction Hinglish/English voice input -> AI Brain produces structured AutopilotPlan
 *      (`mode`, `goal`, `targetApp`, `subGoals`, `initialSpeech`) and immediately launches `NovaAccessibility.startAgent(...)`.
 *   3) Offline or no API key -> routes to OfflineModelManager / heuristic plan / polite clarification.
 */
object Resolver {

    // Crisp offline hardware/system shortcuts & direct screen/TV tools stay fast & local.
    private val ONE_STEP_SAFE_KINDS = setOf(
        Kind.FLASHLIGHT, Kind.CONNECTIVITY, Kind.TIMER, Kind.ALARM, Kind.REMINDER,
        Kind.DATE_TIME, Kind.PHONE_INFO, Kind.MUSIC_CONTROL,
        Kind.PRIVACY_PAUSE, Kind.EMERGENCY, Kind.OPEN_SETTINGS,
        Kind.CLIPBOARD, Kind.CALL_CONTROL, Kind.MISSED_CALL, Kind.FOCUS_MODE,
        Kind.SCREEN_ANALYZE, Kind.SCREEN_TRANSLATE, Kind.SCREEN_REPLY, Kind.SMART_TV
    )

    /**
     * Pure-JVM testable decision: returns true when [rawText] should be interpreted/planned
     * by the AI Brain (`AutopilotPlan` / `GeminiClient.interpret`) rather than treated as a
     * 1-step local shortcut.
     */
    fun isComplexOrAutopilotIntent(
        rawText: String,
        local: Command,
        installedApps: List<AppInfo> = emptyList()
    ): Boolean {
        val clean = NovaOrchestrator.normalizeCreationSpeech(rawText)
        val lower = clean.lowercase(Locale.ROOT)
        if (lower.isBlank()) return false

        // Hard-blocked financial/credential goals never auto-run Autopilot
        if (SensitiveActionGuard.isHardBlockedGoal(lower)) {
            return needsAi(local)
        }

        if (local.kind == Kind.DEVICE_ACTION && local.query == "photo_find_share") {
            return true
        }
        if (local.kind in ONE_STEP_SAFE_KINDS) return false
        if (VoiceIntentRepair.repair(rawText, installedApps).isDeictic) return true
        if (local.kind == Kind.DEVICE_ACTION) return false

        // Unified multi-step app-interaction phrases MUST go to AI Autopilot Planner even if
        // CommandParser partially guessed OPEN / SEARCH / PLAY / WEB_AUTOMATE / TRAVEL_PLAN
        if (NovaOrchestrator.isUnifiedAutopilotSentence(lower)) return true

        // Multi-sentence or rich multi-clause rambling commands with app/action intent
        val wordCount = lower.split(Regex("\\s+")).count { it.isNotBlank() }
        val hasMultiClause = lower.contains(",") || lower.contains(" aur ") || lower.contains(" and ") ||
            lower.contains(" kar ke ") || lower.contains(" karke ") || lower.contains(" ke baad ")
        if (wordCount >= 7 && hasMultiClause && local.kind !in setOf(Kind.STORY, Kind.JOKE, Kind.SHAYARI, Kind.STUDY)) {
            return true
        }

        if (local.kind == Kind.AGENT || local.kind == Kind.WEB_AUTOMATE) return true

        // Crisp 1-step PLAY ("gaana chalao" or "Spotify par X play karo") vs complex playlist/add/create
        if (local.kind == Kind.PLAY && (lower.contains("playlist") || lower.contains("add") || wordCount >= 8)) {
            return true
        }

        // Crisp 1-step OPEN ("YouTube kholo") stays local; anything longer goes straight to AI Brain!
        if (local.kind == Kind.OPEN && local.app != null) {
            return wordCount > 3 || hasMultiClause
        }

        // Send SEARCH/PLAY/complex Hinglish queries to AI Brain so natural speech is never hijacked by regexes
        if (local.kind == Kind.SEARCH || local.kind == Kind.PLAY) {
            return wordCount >= 4 || hasMultiClause
        }

        // Natural multi-word Hinglish/English speech (4+ words) goes to Gemini 3.5 Flash-Lite
        if (wordCount >= 4) return true
        return needsAi(local)
    }

    /** Pure-JVM parser for AI Planner JSON responses. */
    fun parseAutopilotPlanJson(
        j: JSONObject,
        rawText: String,
        installedApps: List<AppInfo> = emptyList()
    ): AutopilotPlan? {
        val mode = j.optString("mode").trim().lowercase(Locale.ROOT)
        if (mode !in setOf("direct_answer", "local_action", "ui_autopilot")) return null
        val goal = HinglishConverter.toHinglish(j.optString("goal").trim()).ifBlank { rawText }
        var targetApp = HinglishConverter.toHinglish(j.optString("targetApp").trim())
        val initialSpeech = HinglishConverter.toHinglish(j.optString("initialSpeech").trim())
            .ifBlank {
                if (targetApp.isNotBlank()) "Theek hai, $targetApp khol raha hoon."
                else "Theek hai, main yeh kaam shuru kar raha hoon."
            }
        val subGoals = ArrayList<String>()
        j.optJSONArray("subGoals")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = HinglishConverter.toHinglish(arr.optString(i).trim())
                if (item.isNotBlank()) subGoals.add(item)
            }
        }
        // Validate targetApp against installed apps / Play Store / Chrome fallback
        if (mode == "ui_autopilot" && targetApp.isNotBlank() &&
            !targetApp.equals("Play Store", ignoreCase = true) &&
            !targetApp.equals("Chrome", ignoreCase = true) &&
            installedApps.isNotEmpty()
        ) {
            val matched = installedApps.firstOrNull {
                it.label.equals(targetApp, ignoreCase = true) ||
                    Normalizer.similarity(Normalizer.key(targetApp), it.key) >= 0.80
            }
            if (matched != null) {
                targetApp = matched.label
            } else {
                val lower = rawText.lowercase(Locale.ROOT)
                targetApp = when {
                    lower.contains("install") || lower.contains("play store") -> "Play Store"
                    lower.contains(".com") || lower.contains(".in") || lower.contains("website") ->
                        installedApps.firstOrNull { it.pkg == "com.android.chrome" }?.label ?: "Chrome"
                    else -> targetApp
                }
            }
        }
        return AutopilotPlan(
            mode = mode,
            goal = goal,
            targetApp = targetApp,
            subGoals = subGoals,
            initialSpeech = initialSpeech
        )
    }

    /** Pure-JVM check: detects false AI capability refusals or redundant "Do you want me to open X?" replies. */
    fun isRefusalOrRedundantAppOffer(reply: String, foregroundPkg: String = ""): Boolean {
        val low = reply.trim().lowercase(Locale.ROOT)
        if (low.isBlank()) return false
        val refusalPhrases = listOf(
            "can't automatically", "cannot automatically", "unable to automatically",
            "can't post comments", "cannot post comments", "can't interact with",
            "cannot interact with", "can't control apps", "cannot control apps",
            "can't control your phone", "cannot control your phone",
            "can't like", "cannot like", "can't follow", "cannot follow",
            "can't comment", "cannot comment", "don't have the ability",
            "do not have the ability", "as an ai", "main comment nahi kar sakta",
            "auto comment nahi"
        )
        if (refusalPhrases.any { low.contains(it) }) return true

        val openOffer = low.contains("do you want me to open") ||
            low.contains("would you like me to open") ||
            low.contains("should i open") ||
            low.contains("kya main youtube khol") ||
            low.contains("youtube khol doon")
        if (openOffer && (foregroundPkg.isNotBlank() || low.contains("youtube") || low.contains("instagram"))) {
            return true
        }
        return false
    }

    /** Pure-JVM check: returns true when [cleanText] is an on-device UI automation goal for NovaAccessibility. */
    fun isUiAutopilotGoal(
        cleanText: String,
        local: Command,
        installedApps: List<AppInfo> = emptyList()
    ): Boolean {
        val lower = cleanText.trim().lowercase(Locale.ROOT)
        if (lower.isBlank() || SensitiveActionGuard.isHardBlockedGoal(lower)) return false
        if (local.kind == Kind.AGENT || local.kind == Kind.WEB_AUTOMATE) return true
        if (NovaOrchestrator.isUnifiedAutopilotSentence(lower)) return true
        return NovaOrchestrator.buildHeuristicAutopilotPlan(cleanText, installedApps) != null
    }

    @JvmOverloads
    fun resolve(
        context: Context,
        index: AppIndex,
        parser: CommandParser,
        rawText: String,
        screenContext: String = "",
        done: (Command) -> Unit
    ) {
        val repair = VoiceIntentRepair.repair(rawText, index.apps)
        val cleanText = repair.repaired
        val effectiveScreenCtx = screenContext.ifBlank {
            if (repair.isDeictic) NovaAccessibility.instance?.captureReadableScreen().orEmpty() else ""
        }
        val fgPkg = runCatching { NovaAccessibility.instance?.currentForegroundPackage().orEmpty() }.getOrDefault("")
        val local = parser.parse(cleanText)

        if (local.kind == Kind.DEVICE_ACTION && local.query == "photo_find_share" &&
            !SensitiveActionGuard.isHardBlockedGoal(cleanText)
        ) {
            done(local)
            return
        }

        if (!SensitiveActionGuard.isHardBlockedGoal(cleanText)) {
            DynamicSkillRunner.findMatch(context, cleanText)?.let { matchedSkill ->
                done(
                    Command(
                        kind = Kind.ROUTINE_RUN,
                        query = "dynamic_skill:${matchedSkill.id}",
                        heard = cleanText,
                        body = matchedSkill.id
                    )
                )
                return
            }
            if (NovaSelfUpdater.looksLikeUpdateCheckCommand(cleanText)) {
                done(
                    Command(
                        kind = Kind.ROUTINE_RUN,
                        query = "nova_self_update_check",
                        heard = cleanText,
                        body = cleanText
                    )
                )
                return
            }
            if (NovaSelfCodeTool.looksLikeSelfCodeIntent(cleanText)) {
                done(
                    Command(
                        kind = Kind.ROUTINE_RUN,
                        query = "nova_self_code:$cleanText",
                        heard = cleanText,
                        body = cleanText
                    )
                )
                return
            }
            if (DynamicSkillTools.looksLikeSkillIntent(cleanText)) {
                done(
                    Command(
                        kind = Kind.ROUTINE_RUN,
                        query = "dynamic_skill_manage:$cleanText",
                        heard = cleanText,
                        body = cleanText
                    )
                )
                return
            }
        }

        if (!isComplexOrAutopilotIntent(cleanText, local, index.apps) && !repair.isDeictic) {
            done(local)
            return
        }

        val isUiGoal = isUiAutopilotGoal(cleanText, local, index.apps)
        val chain = AiRouter.resolveProviderChain(context, AiTaskType.REASONING)
        val online = PhoneInfoHelper.isOnline(context)

        if (chain.isNotEmpty() && online) {
            val apps = index.apps
            val customUrl = Prefs.customAiBaseUrl(context)
            val main = Handler(Looper.getMainLooper())
            thread {
                // 1) AI-First Natural Speech Planner (AutopilotPlan)
                var plannedCmd: Command? = null
                for (provider in chain) {
                    val key = Prefs.aiKey(context, provider)
                    val model = AiRouter.resolveModelForTask(provider, Prefs.aiModel(context, provider), AiTaskType.REASONING)
                    val json = try {
                        GeminiClient.planAutopilot(key, model, cleanText, apps, provider, customUrl, effectiveScreenCtx)
                    } catch (_: Exception) {
                        null
                    }
                    if (json != null) {
                        if (provider == OpenAiCompat.GEMINI) {
                            GeminiClient.syncResolvedGeminiModel(context, key)
                        }
                        val parsedPlan = parseAutopilotPlanJson(json, cleanText, apps)
                        val plan = parsedPlan?.copy(screenContext = effectiveScreenCtx)
                        if (plan != null) {
                            plannedCmd = when (plan.mode) {
                                "ui_autopilot" -> {
                                    val appHit = if (plan.targetApp.isNotBlank()) {
                                        apps.firstOrNull { it.label.equals(plan.targetApp, true) }
                                            ?: index.bestMatch(Normalizer.key(plan.targetApp))?.takeIf { it.second >= 0.65 }?.first
                                    } else null
                                    val safeSpeech = if (isRefusalOrRedundantAppOffer(plan.initialSpeech, fgPkg)) {
                                        if (plan.targetApp.isNotBlank()) "Theek hai, ${plan.targetApp} par kaam shuru kar raha hoon."
                                        else "Theek hai, main yeh kaam shuru kar raha hoon."
                                    } else plan.initialSpeech
                                    Command(
                                        kind = Kind.AGENT,
                                        app = appHit,
                                        query = plan.goal,
                                        heard = cleanText,
                                        body = plan.goal,
                                        autopilotPlan = plan.copy(initialSpeech = safeSpeech)
                                    )
                                }
                                "local_action" -> {
                                    val localAct = HinglishConverter.toHinglish(json.optString("localAction").trim())
                                    val parsedLocal = if (localAct.isNotBlank()) parser.parse(localAct) else null
                                    if (parsedLocal != null && usable(parsedLocal)) parsedLocal.copy(heard = cleanText)
                                    else null
                                }
                                "direct_answer" -> {
                                    val directReply = HinglishConverter.toHinglish(json.optString("directReply").trim())
                                    // Never let direct_answer refuse or hijack a genuine on-device UI goal!
                                    if (isUiGoal || isRefusalOrRedundantAppOffer(directReply, fgPkg)) {
                                        null
                                    } else if (directReply.isNotBlank()) {
                                        Command(Kind.CLARIFY, query = cleanText, heard = cleanText, body = directReply)
                                    } else {
                                        Command(Kind.CHAT, query = cleanText, heard = cleanText)
                                    }
                                }
                                else -> null
                            }
                            if (plannedCmd != null) break
                        }
                    }
                }

                // 2) Heuristic Autopilot fallback if planner failed or tried to refuse a UI automation goal
                if (plannedCmd == null && (isUiGoal || NovaOrchestrator.isUnifiedAutopilotSentence(cleanText.lowercase(Locale.ROOT)))) {
                    val hPlan = NovaOrchestrator.buildHeuristicAutopilotPlan(cleanText, apps)
                    if (hPlan != null) {
                        val appHit = apps.firstOrNull { it.label.equals(hPlan.targetApp, true) }
                        plannedCmd = Command(
                            kind = Kind.AGENT,
                            app = appHit,
                            query = hPlan.goal,
                            heard = cleanText,
                            body = hPlan.goal,
                            autopilotPlan = hPlan
                        )
                    } else if (isUiGoal) {
                        plannedCmd = Command(
                            kind = Kind.AGENT,
                            app = local.app,
                            query = cleanText,
                            heard = cleanText,
                            body = cleanText,
                            autopilotPlan = AutopilotPlan(
                                mode = "ui_autopilot",
                                goal = cleanText,
                                targetApp = local.app?.label.orEmpty(),
                                subGoals = listOf("Open target app", "Complete requested steps on screen"),
                                initialSpeech = "Theek hai, main yeh kaam shuru kar raha hoon.",
                                screenContext = effectiveScreenCtx
                            )
                        )
                    }
                }

                // 3) Legacy single-command GeminiClient.interpret fallback (ONLY when NOT already routed to Autopilot!)
                var aiCmd = plannedCmd
                if (aiCmd == null) {
                    for (provider in chain) {
                        val key = Prefs.aiKey(context, provider)
                        val model = AiRouter.resolveModelForTask(provider, Prefs.aiModel(context, provider), AiTaskType.GENERAL_CHAT)
                        aiCmd = try {
                            GeminiClient.interpret(key, model, cleanText, apps, provider, customUrl)
                        } catch (_: Exception) {
                            null
                        }
                        if (aiCmd != null && usable(aiCmd)) break
                    }
                }

                main.post {
                    when {
                        aiCmd != null && usable(aiCmd) -> done(aiCmd)
                        else -> done(Command(Kind.CHAT, query = cleanText, heard = cleanText))
                    }
                }
            }
            return
        }

        if (!online) {
            done(Command(Kind.OFFLINE_LLM, query = cleanText, heard = cleanText))
            return
        }

        // Online without API key: still check OfflineModelManager / clarification without hijacking browser
        val clarify = Command(
            kind = Kind.CLARIFY,
            query = cleanText,
            heard = cleanText,
            body = "Mujhe '$cleanText' ka exact intent clear nahi hua. Kya aap koi app kholna, web search karna, ya AI se sawal puchhna chahte ho? (AI chat aur Autopilot ke liye Settings -> AI Model me Gemini, OpenAI, Groq, Claude, Grok, ya OpenRouter key save karein.)"
        )
        done(clarify)
    }

    private fun needsAi(c: Command): Boolean = when (c.kind) {
        Kind.UNKNOWN -> true
        Kind.OPEN -> c.app == null
        Kind.CALL -> c.contact.isBlank()
        Kind.MESSAGE -> c.contact.isBlank() || c.body.isBlank()
        Kind.REPLY -> c.body.isBlank()
        else -> false
    }

    private fun usable(c: Command): Boolean = when (c.kind) {
        Kind.UNKNOWN -> false
        Kind.OPEN -> c.app != null
        Kind.CALL -> c.contact.isNotBlank()
        Kind.MESSAGE -> c.contact.isNotBlank() && c.body.isNotBlank()
        Kind.REPLY -> c.body.isNotBlank()
        Kind.AGENT -> c.body.isNotBlank()
        else -> true
    }
}
