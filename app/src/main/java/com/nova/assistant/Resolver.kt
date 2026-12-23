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

    private val ONE_STEP_SAFE_KINDS = setOf(
        Kind.FLASHLIGHT, Kind.CONNECTIVITY, Kind.TIMER, Kind.ALARM, Kind.REMINDER,
        Kind.DATE_TIME, Kind.WEATHER, Kind.PHONE_INFO, Kind.MUSIC_CONTROL,
        Kind.PRIVACY_PAUSE, Kind.EMERGENCY, Kind.SMART_TV, Kind.ROBLOX,
        Kind.STORY, Kind.JOKE, Kind.SHAYARI, Kind.TRAIN_STATUS, Kind.TRAVEL_CHECKLIST,
        Kind.EXPENSE, Kind.UTILITY, Kind.CURRENCY_CONVERT, Kind.OPEN_SETTINGS,
        Kind.CLIPBOARD, Kind.DAILY_BRIEFING, Kind.CALL_CONTROL, Kind.MISSED_CALL,
        Kind.FOCUS_MODE, Kind.WORKFLOW_HISTORY, Kind.KB_SAVE, Kind.KB_LIST, Kind.KB_COMPARE,
        Kind.KB_FLASHCARDS, Kind.EXAM_SYLLABUS, Kind.STUDY_PROGRESS, Kind.VOICE_FLASHCARD,
        Kind.VIVA_INTERVIEW, Kind.SUMMARIZE_NOTIFICATIONS, Kind.READ_WHATSAPP, Kind.UNREAD_DIGEST,
        Kind.IMAGE_GEN, Kind.VIDEO_STUDIO, Kind.DOC_GENERATE, Kind.CODING, Kind.DEEP_RESEARCH,
        Kind.CAMERA_LENS, Kind.SCREEN_ANALYZE, Kind.SCREEN_TRANSLATE, Kind.SCREEN_REPLY,
        Kind.TRANSLATE, Kind.STUDY, Kind.NEARBY, Kind.NAVIGATE, Kind.MACRO_SAVE, Kind.ROUTINE_RUN,
        Kind.TASK_MANAGE, Kind.CALENDAR, Kind.NOTE, Kind.SHOPPING_LIST, Kind.HABIT_TRACKER,
        Kind.MEMORY_SAVE, Kind.MEMORY_LIST, Kind.MEMORY_SEARCH, Kind.FILE_ANALYZE, Kind.WEB_RESEARCH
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

        // Unified multi-step app-interaction phrases MUST go to AI Autopilot Planner even if
        // CommandParser partially guessed OPEN / SEARCH / PLAY / WEB_AUTOMATE / TRAVEL_PLAN
        if (NovaOrchestrator.isUnifiedAutopilotSentence(lower)) return true
        if (VoiceIntentRepair.repair(rawText, installedApps).isDeictic) return true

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

        // Crisp 1-step OPEN ("YouTube kholo") stays local; multi-step OPEN ("Instagram kholo, follow karo...") goes AI!
        if (local.kind == Kind.OPEN && local.app != null) {
            return wordCount > 5 || hasMultiClause
        }

        // Crisp 1-step SEARCH ("YouTube par kahani search karo") stays local; longer app tasks go AI!
        if (local.kind == Kind.SEARCH && local.app != null) {
            return wordCount > 8 || hasMultiClause
        }

        if (local.kind in ONE_STEP_SAFE_KINDS) return false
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
        val local = parser.parse(cleanText)

        if (!isComplexOrAutopilotIntent(cleanText, local, index.apps) && !repair.isDeictic) {
            done(local)
            return
        }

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
                                    Command(
                                        kind = Kind.AGENT,
                                        app = appHit,
                                        query = plan.goal,
                                        heard = cleanText,
                                        body = plan.goal,
                                        autopilotPlan = plan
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
                                    if (directReply.isNotBlank()) {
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

                // 2) Heuristic Autopilot fallback if planner failed on an obvious UI automation sentence
                if (plannedCmd == null && NovaOrchestrator.isUnifiedAutopilotSentence(cleanText.lowercase(Locale.ROOT))) {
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
                    }
                }

                // 3) Legacy single-command GeminiClient.interpret fallback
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
