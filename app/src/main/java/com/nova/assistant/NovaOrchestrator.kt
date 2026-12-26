package com.nova.assistant

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class ActionStatus {
    COMPLETED,
    FAILED,
    NEEDS_PERMISSION,
    NEEDS_CONFIRMATION,
    UNSUPPORTED
}

data class ActionResult(
    val status: ActionStatus,
    val message: String,
    val agent: AgentType = AgentType.MAIN_ASSISTANT,
    val artifactFile: File? = null
)

data class ActiveTaskState(
    val kind: String,
    val description: String,
    val awaitingSlot: String = "",
    val createdAtMs: Long = System.currentTimeMillis()
)

data class PlanStep(
    val agent: AgentType,
    val action: String,
    val input: String
)

/**
 * Multi-Agent Autonomous Orchestrator:
 * - Plans multi-step cross-agent workflows (e.g. Image -> Web Upload, Deep Research -> PDF, Video Script -> Subtitles)
 * - Enforces execution step caps, duplicate-step loop detection, cancellation, error recovery & confirmation gates
 * - Records structured AgentStepEntry traces in NovaState for live UI progress tracking
 */
object NovaOrchestrator {

    const val MAX_AUTONOMOUS_STEPS = 8

    @Volatile
    var activeTask: ActiveTaskState? = null
        private set

    private val cancelRequested = AtomicBoolean(false)

    fun cancelAutonomousRun() {
        cancelRequested.set(true)
        AiRouter.cancelActiveRequest()
        NovaState.setTaskProgress(false, NovaState.taskGoal, "Cancelled by user")
    }

    fun clearActiveTask() {
        activeTask = null
        cancelRequested.set(false)
        NovaState.setTaskProgress(false, "", "Idle")
    }

    fun hasActiveTask(): Boolean {
        val t = activeTask ?: return false
        if (System.currentTimeMillis() - t.createdAtMs > 180_000L) {
            activeTask = null
            return false
        }
        return true
    }

    fun classifyOutcome(reply: String): ActionStatus {
        val l = reply.lowercase(Locale.ROOT)
        return when {
            l.contains("haan ya nahi") || l.contains("say yes or no") || l.contains("confirm") -> ActionStatus.NEEDS_CONFIRMATION
            l.contains("permission") || l.contains("accessibility") || l.contains("allow ") || l.contains("dnd access") -> ActionStatus.NEEDS_PERMISSION
            l.contains("unsupported") || l.contains("available nahi") || l.contains("hardware nahi mila") || l.contains("unavailable") -> ActionStatus.UNSUPPORTED
            l.contains("error") || l.contains("failed") || l.contains("nahi ho paya") || l.contains("could not") -> ActionStatus.FAILED
            else -> ActionStatus.COMPLETED
        }
    }

    fun detectImagePreset(raw: String): ImageStudioManager.StudioPreset {
        val l = raw.lowercase(Locale.ROOT)
        return when {
            l.contains("logo") -> ImageStudioManager.StudioPreset.LOGO
            l.contains("thumbnail") -> ImageStudioManager.StudioPreset.THUMBNAIL
            l.contains("poster") -> ImageStudioManager.StudioPreset.POSTER
            l.contains("banner") -> ImageStudioManager.StudioPreset.BANNER
            else -> ImageStudioManager.StudioPreset.REALISTIC
        }
    }

    /** Pure-JVM fallback prompt builder when AI prompt polishing is skipped/offline. */
    fun buildFallbackVisualPrompt(goal: String): String {
        val stripped = normalizeCreationSpeech(goal)
            .replace(Regex("\\b(gemini|meta ai|chatgpt|grok|canva|whatsapp|telegram|instagram|outlook|gmail|aur|and|then|se|par|pe|me|mein|ko|ke|ki|ka|ek|photo|image|pic|picture|logo|banao|banane|banwane|banwa|bhej\\s*do|bhejo|send|share|forward|kaho|liye|please)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (stripped.isNotBlank()) {
            "Generate a high-detail photorealistic image of $stripped"
        } else {
            "Generate a detailed high-quality creative image based on: $goal"
        }
    }

    private fun polishVisualPrompt(context: Context, goal: String, appHint: String): String {
        val fallback = buildFallbackVisualPrompt(goal)
        if (!PhoneInfoHelper.isOnline(context) || !Prefs.hasAi(context)) return fallback
        return runCatching {
            val sys = "You convert a casual Hindi/Hinglish/English command into ONE vivid, detailed prompt ready to type into ${appHint.ifEmpty { "an AI image app" }}. Reply ONLY with one concise English prompt starting with 'Generate an image of ...' (max 38 words, zero markdown, zero quotes)."
            val ans = GeminiClient.askWithAgentPrompt(
                context = context,
                systemPrompt = sys,
                userMessage = "Command: $goal",
                keepContext = false,
                maxTokens = 110,
                task = AiTaskType.GENERAL_CHAT
            ).trim().trim('"', '\'')
            val low = ans.lowercase(Locale.ROOT)
            if (ans.length >= 12 && !low.contains("api key") && !low.contains("error") && !low.contains("quota")) {
                ans
            } else {
                fallback
            }
        }.getOrDefault(fallback)
    }

    fun extractWebsiteTarget(raw: String): String {
        val urlMatch = Regex("https?://[^\\s)]+", RegexOption.IGNORE_CASE).find(raw)
        if (urlMatch != null) return urlMatch.value
        val domainMatch = Regex("\\b([a-zA-Z0-9-]+\\.(?:com|in|org|io|net|ai|dev)(?:/[^\\s]*)?)\\b").find(raw)
        return domainMatch?.groupValues?.get(1)?.let { "https://$it" }.orEmpty()
    }

    private val creationPlatforms = listOf(
        "meta ai" to "Meta AI",
        "chatgpt" to "ChatGPT",
        "gemini" to "Gemini",
        "grok" to "Grok",
        "canva" to "Canva",
        "copilot" to "Copilot",
        "perplexity" to "Perplexity",
        "midjourney" to "Midjourney",
        "bing" to "Bing",
        "firefly" to "Firefly"
    )

    private val sendPlatforms = listOf(
        "outlook" to "Outlook",
        "gmail" to "Gmail",
        "whatsapp" to "WhatsApp",
        "telegram" to "Telegram",
        "instagram" to "Instagram",
        "linkedin" to "LinkedIn",
        "slack" to "Slack",
        "discord" to "Discord",
        "teams" to "Teams",
        "snapchat" to "Snapchat",
        "twitter" to "X"
    )

    private val mediaNounRegex = Regex(
        "\\b(image|images|photo|photos|pic|pics|picture|logo|poster|banner|thumbnail|illustration|tasveer|art|wallpaper)\\b",
        RegexOption.IGNORE_CASE
    )
    private val createVerbRegex = Regex(
        "\\b(generate|create|banao|bnao|banane|bnane|banwane|banwa|banvao|banwao|make|draw|design|nikalo|likho|likhne)\\b",
        RegexOption.IGNORE_CASE
    )

    /**
     * Repairs common Hindi/Hinglish speech-recognition phonetic slips before intent planning:
     * e.g. "bnao" -> "banao", "main aise ... photo" -> "Meta AI se ... photo", "jemini/jamini" -> "Gemini".
     */
    fun normalizeCreationSpeech(raw: String): String {
        var s = HinglishConverter.toHinglish(raw).trim()
        s = s.replace(Regex("\\bbnao\\b", RegexOption.IGNORE_CASE), "banao")
            .replace(Regex("\\bbnane\\b", RegexOption.IGNORE_CASE), "banane")
            .replace(Regex("\\b(?:jemini|jamini|gem\\s+in\\s+i)\\b", RegexOption.IGNORE_CASE), "Gemini")
            .replace(Regex("\\b(?:meta\\s+eye|meta\\s+a\\s+i|mate\\s+ai|mehta\\s+ai)\\b", RegexOption.IGNORE_CASE), "Meta AI")
            .replace(Regex("\\b(gemini|meta ai|chatgpt|outlook|gmail|whatsapp|telegram|instagram|grok|youtube|chrome)\\s+per\\b", RegexOption.IGNORE_CASE), "$1 par")
        if (mediaNounRegex.containsMatchIn(s) || createVerbRegex.containsMatchIn(s)) {
            s = s.replace(Regex("\\b(?:main|mai|mein)\\s+(?:aise|aese)\\b", RegexOption.IGNORE_CASE), "Meta AI se")
            // Android SR frequently writes English "car" as Hindi "kar" before "ki photo / ka photo / image"
            s = s.replace(Regex("\\b(?:ek\\s+)?kar\\s+(?=ki\\b|ka\\b|ke\\b|photo\\b|image\\b|pic\\b|picture\\b|logo\\b|wallpaper\\b|drawing\\b)", RegexOption.IGNORE_CASE)) { m ->
                m.value.replace(Regex("\\bkar\\b", RegexOption.IGNORE_CASE), "car")
            }
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Preserves an app/platform prefix heard in partial STT if Android SpeechRecognizer drops it
     * on final commit (e.g. partial="Gemini" + final="Ek kar ki photo bnao" -> "Gemini par Ek kar ki photo bnao").
     */
    fun mergePartialAppPrefix(partial: String, finalResult: String): String {
        val f = finalResult.trim()
        val p = partial.trim()
        if (f.isEmpty()) return p
        if (p.isEmpty()) return f
        val normP = normalizeCreationSpeech(p)
        val normF = normalizeCreationSpeech(f)
        val appMention = detectPlatformMention(normP) ?: return f
        if (detectPlatformMention(normF) != null) return f
        val m = Regex(
            "^.*?\\b(${Regex.escape(appMention)})(?:\\s+(par|pe|per|se|me|mein|ko))?\\b",
            RegexOption.IGNORE_CASE
        ).find(normP) ?: return f
        val prep = m.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() } ?: "par"
        return "$appMention $prep $f"
    }

    private fun detectInstalledAppMention(text: String, installedApps: List<AppInfo>): AppInfo? {
        if (installedApps.isEmpty()) return null
        val stop = setOf(
            "par", "pe", "per", "se", "me", "mein", "ko", "ki", "ka", "ke", "ek", "aur", "and",
            "photo", "photos", "gallery", "camera", "image", "pic", "picture", "banao", "banane",
            "bhejo", "send", "karo", "kar", "kholo", "open", "kaho", "liye", "video", "song"
        )
        val tokens = text.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9 ]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && it !in stop }
        var bestApp: AppInfo? = null
        var bestScore = 0.0
        for (i in tokens.indices) {
            for (span in 1..2) {
                if (i + span > tokens.size) break
                val phrase = tokens.subList(i, i + span).joinToString("")
                if (phrase in setOf("photo", "photos", "gallery", "camera", "video", "music")) continue
                val key = Normalizer.key(phrase)
                if (key.length < 3) continue
                for (app in installedApps) {
                    if (app.pkg == "com.google.android.apps.photos" || app.pkg.contains("gallery")) continue
                    val score = Normalizer.similarity(key, app.key)
                    if (score >= 0.86 && score > bestScore) {
                        bestScore = score
                        bestApp = app
                    }
                }
            }
        }
        return bestApp
    }

    fun detectPlatformMention(text: String, platforms: List<Pair<String, String>> = sendPlatforms + creationPlatforms): String? {
        val low = text.lowercase(Locale.ROOT)
        for ((token, canonical) in platforms) {
            if (Regex("\\b${Regex.escape(token)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(low)) {
                return canonical
            }
        }
        return null
    }

    /**
     * Splits messy natural Hinglish/English speech into independent executable clauses.
     */
    fun splitNaturalClauses(clean: String): List<String> {
        return clean
            .split(
                Regex(
                    "(?:\\.{2,}|[,;!?]+\\s+|\\s+\\b(?:aur yaar|aur bhai|uske baad|phir|fir|saath me|saath mein|along with|and then)\\b\\s+|\\s+\\b(?:aur|and|then)\\b\\s+)",
                    RegexOption.IGNORE_CASE
                )
            )
            .map { it.replace(Regex("^(?:aur|and|then|yaar|bhai|bhi)\\s+", RegexOption.IGNORE_CASE), "").trim() }
            .filter { it.length >= 4 }
    }

    private fun isMediaPlayClause(clause: String): Boolean {
        val l = clause.lowercase(Locale.ROOT)
        if (Regex("\\b(email|mail|outlook|gmail|message|msg|photo|image|pic|whatsapp|send|bhejo|bhejna)\\b").containsMatchIn(l)) {
            return false
        }
        return Regex("\\b(play|bajao|baja\\s+do|chalao|sunao|lagao)\\b").containsMatchIn(l) &&
            (Regex("\\b(song|gaana|gana|music|track|video|bhajan|rap)\\b").containsMatchIn(l) || l.split(Regex("\\s+")).size <= 7)
    }

    private fun extractMediaPlayCommand(clause: String): String {
        val q = clause
            .replace(Regex("\\b(aur|yaar|bhai|bhi|ek|koi|ka|ki|ke|please|plz|song|gaana|gana|music|track|baja\\s*do|bajao|play|chalao|sunao|lagao|karo|do)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (q.isNotBlank()) "play $q" else "play music"
    }

    private fun isDeviceControlClause(clause: String): Boolean {
        val l = clause.lowercase(Locale.ROOT)
        if (Regex("\\b(email|mail|outlook|gmail|whatsapp|meta ai|chatgpt|instagram|telegram|bhejo|send|photo|image)\\b").containsMatchIn(l)) {
            return false
        }
        return Regex("\\b(wifi|wi-fi|bluetooth|flashlight|torch|dnd|do not disturb|volume|brightness|alarm|timer|hotspot|rotation)\\b").containsMatchIn(l)
    }

    private fun looksLikeUiTaskClause(clause: String): Boolean {
        val l = clause.lowercase(Locale.ROOT)
        if (detectPlatformMention(l) != null) return true
        if (extractWebsiteTarget(clause).isNotEmpty()) return true
        return Regex("\\b(email|mail|bhejo|send|reply|dm|message|generate|create|banao|fill|form|submit|upload)\\b").containsMatchIn(l)
    }

    private val unifiedAutopilotKeywordRegex = Regex(
        "\\b(playlist|gaane\\s+add|add\\s+karo|naukri|job\\s+apply|apply\\s+karo|swiggy|zomato|blinkit|zepto|order\\s+karo|group\\s+banao|group\\s+create|follow\\s+karo|reels?\\s+par|comment\\s+karo|play\\s+store|install\\s+karo|login\\s+karo|sign\\s+in|profile\\s+dekh|add\\s+to\\s+cart|checkout)\\b",
        RegexOption.IGNORE_CASE
    )

    /** True when a multi-clause Hinglish utterance represents one unified cross-app/in-app Autopilot goal. */
    fun isUnifiedAutopilotSentence(rawLower: String): Boolean {
        val l = rawLower.trim().lowercase(Locale.ROOT)
        if (l.length < 10) return false
        if (unifiedAutopilotKeywordRegex.containsMatchIn(l)) return true
        val hasAppOrSite = detectPlatformMention(l) != null || extractWebsiteTarget(l).isNotEmpty() ||
            Regex("\\b(spotify|youtube|instagram|whatsapp|play store|swiggy|zomato|naukri|linkedin|amazon|flipkart|phonepe)\\b").containsMatchIn(l)
        val hasRichVerb = Regex("\\b(banao|add|follow|comment|like|apply|order|install|login|profile|book|subscribe|reply|type|write|dm|share|post|watch)\\b").containsMatchIn(l)
        return hasAppOrSite && hasRichVerb
    }

    /**
     * Pure-JVM heuristic AutopilotPlan builder (serves as fast structural fallback and unit-test oracle
     * when online AI planner is unavailable or returns partial fields).
     */
    fun buildHeuristicAutopilotPlan(rawText: String, installedApps: List<AppInfo> = emptyList()): AutopilotPlan? {
        val clean = normalizeCreationSpeech(rawText)
        val l = clean.lowercase(Locale.ROOT)
        if (clean.length < 6) return null
        if (SensitiveActionGuard.isHardBlockedGoal(l)) return null

        fun findInstalled(vararg names: String): String? {
            for (n in names) {
                val m = installedApps.firstOrNull {
                    it.label.contains(n, ignoreCase = true) || Normalizer.similarity(Normalizer.key(n), it.key) >= 0.85
                }
                if (m != null) return m.label
            }
            return null
        }

        // 1) Play Store install & login (e.g. "Play Store se PhonePe install karo aur mere number se login karo")
        if ((l.contains("play store") || l.contains("playstore") || l.contains("install")) &&
            (l.contains("install") || l.contains("download"))
        ) {
            val psLabel = findInstalled("Google Play Store", "Play Store") ?: "Play Store"
            val subGoals = buildList {
                add("Open $psLabel")
                add("Search & install requested app")
                if (l.contains("login") || l.contains("number") || l.contains("sign in")) {
                    add("Open app & start login (pause for OTP via ask_user)")
                }
            }
            return AutopilotPlan(
                mode = "ui_autopilot",
                goal = clean,
                targetApp = psLabel,
                subGoals = subGoals,
                initialSpeech = "Theek hai, $psLabel khol kar install aur setup shuru kar raha hoon."
            )
        }

        // 2) Music / Wedding Playlist ("Mere ghar mein wedding hone wala hai, shaadi ka playlist banao, gaane add karo aur play karo")
        if (l.contains("playlist") || ((l.contains("gaane") || l.contains("songs") || l.contains("song")) && l.contains("add") && l.contains("play"))) {
            val musicLabel = findInstalled("Spotify", "YouTube Music", "JioSaavn", "YouTube") ?: "Spotify"
            return AutopilotPlan(
                mode = "ui_autopilot",
                goal = clean,
                targetApp = musicLabel,
                subGoals = listOf(
                    "Open $musicLabel",
                    "Create playlist",
                    "Search & add matching songs",
                    "Start playing playlist"
                ),
                initialSpeech = "Theek hai, $musicLabel khol kar playlist bana raha hoon."
            )
        }

        // 3) Job Search / Profile & Apply ("Mera job chala gaya, Naukri.com par profile dekh kar job apply karo")
        if (l.contains("naukri") || ((l.contains("job") || l.contains("jobs")) && (l.contains("apply") || l.contains("profile")))) {
            val jobApp = findInstalled("Naukri", "LinkedIn", "Indeed")
                ?: findInstalled("Chrome", "Google")
                ?: "Chrome"
            return AutopilotPlan(
                mode = "ui_autopilot",
                goal = clean,
                targetApp = jobApp,
                subGoals = listOf(
                    "Open Naukri.com in $jobApp",
                    "Review profile skills & preferences",
                    "Search matching job openings",
                    "Apply to best matching jobs"
                ),
                initialSpeech = "Samajh gaya, $jobApp mein Naukri profile aur matching jobs dekh raha hoon."
            )
        }

        // 4) Food Ordering up to Payment Options ("Tumhe jo pasand hai Swiggy se order karo")
        if (l.contains("swiggy") || l.contains("zomato") || l.contains("blinkit") || l.contains("zepto") ||
            (l.contains("order") && !l.contains("order status"))
        ) {
            val foodApp = when {
                l.contains("zomato") -> findInstalled("Zomato") ?: "Zomato"
                l.contains("blinkit") -> findInstalled("Blinkit") ?: "Blinkit"
                l.contains("zepto") -> findInstalled("Zepto") ?: "Zepto"
                else -> findInstalled("Swiggy", "Zomato") ?: "Swiggy"
            }
            return AutopilotPlan(
                mode = "ui_autopilot",
                goal = "$clean (Add items to cart, proceed to Payment Options screen, and STOP before payment/UPI PIN with a clear Cart Summary)",
                targetApp = foodApp,
                subGoals = listOf(
                    "Open $foodApp",
                    "Browse & pick popular food item",
                    "Add to cart & view checkout",
                    "Stop at Payment Options screen for user safety"
                ),
                initialSpeech = "Theek hai, $foodApp khol kar badhiya item cart mein add karta hoon."
            )
        }

        // 5) WhatsApp Group Creation ("WhatsApp pe Avengers group banao aur Tony Stark aur Sheru bhai ko add karo")
        if (l.contains("whatsapp") && (l.contains("group") || l.contains("add"))) {
            val waApp = findInstalled("WhatsApp", "WhatsApp Business") ?: "WhatsApp"
            return AutopilotPlan(
                mode = "ui_autopilot",
                goal = clean,
                targetApp = waApp,
                subGoals = listOf(
                    "Open $waApp",
                    "Open New Group menu",
                    "Select requested contacts",
                    "Set group subject & create"
                ),
                initialSpeech = "Theek hai, $waApp khol kar group bana raha hoon."
            )
        }

        // 6) Instagram Follow + Reels Comment ("Instagram kholo, @handle ko follow karo aur pehli 3 reels par comment karo")
        if (l.contains("instagram") && (l.contains("follow") || l.contains("comment") || l.contains("reel") || l.contains("like"))) {
            val igApp = findInstalled("Instagram") ?: "Instagram"
            return AutopilotPlan(
                mode = "ui_autopilot",
                goal = clean,
                targetApp = igApp,
                subGoals = listOf(
                    "Open $igApp",
                    "Search target account & follow",
                    "Open Reels & post comments"
                ),
                initialSpeech = "Theek hai, $igApp khol kar profile aur reels par kaam shuru karta hoon."
            )
        }

        // 6b) YouTube Multi-Step Video / Comment / Like / Subscribe
        if (l.contains("youtube") && (l.contains("comment") || l.contains("like") || l.contains("subscribe") || l.contains("reply"))) {
            val ytApp = findInstalled("YouTube") ?: "YouTube"
            return AutopilotPlan(
                mode = "ui_autopilot",
                goal = clean,
                targetApp = ytApp,
                subGoals = listOf(
                    "Open $ytApp",
                    "Search target channel or video",
                    "Open latest matching video",
                    "Complete requested comment/like/action"
                ),
                initialSpeech = "Theek hai, $ytApp khol raha hoon."
            )
        }

        // 7) Any general installed app + multi-step action
        val installedMention = detectInstalledAppMention(clean, installedApps)?.label
            ?: detectPlatformMention(clean)
        if (installedMention != null && isUnifiedAutopilotSentence(l)) {
            return AutopilotPlan(
                mode = "ui_autopilot",
                goal = clean,
                targetApp = installedMention,
                subGoals = listOf("Open $installedMention", "Complete requested steps on screen"),
                initialSpeech = "Theek hai, $installedMention khol raha hoon."
            )
        }

        return null
    }

    /**
     * Decomposes natural multi-task Hinglish & named cross-app / cross-website instructions into structured steps:
     * 1) Named app/website image or content creation + cross-app sharing (e.g., Meta AI -> WhatsApp)
     * 2) Background media/device tasks + foreground Outlook/Gmail/WhatsApp/Web UI goals
     * 3) Rich single email/creation/web UI tasks requiring screen or DOM navigation
     */
    fun decomposeNaturalMultiTask(rawInput: String, installedApps: List<AppInfo> = emptyList()): List<PlanStep> {
        val clean = normalizeCreationSpeech(rawInput)
        val l = clean.lowercase(Locale.ROOT)
        if (clean.length < 6) return emptyList()
        // Never route financial transfer / UPI PIN / password / recharge goals through autonomous screen loops
        if (SensitiveActionGuard.isHardBlockedGoal(l) ||
            (Regex("\\b(paytm|gpay|google pay|phonepe|upi)\\b").containsMatchIn(l) &&
                Regex("\\b(\\d{2,}|bhejo|send|transfer|pay|recharge)\\b").containsMatchIn(l))
        ) {
            return emptyList()
        }

        // 1. Creation + Share/Send cross-app or cross-site workflow
        val wantsCreateMedia = mediaNounRegex.containsMatchIn(l) && createVerbRegex.containsMatchIn(l)
        val wantsShareSend = Regex("\\b(send|bhejo|bhej\\s*do|bhejna|forward|share|post|dal\\s*do|daal\\s*do)\\b").containsMatchIn(l) &&
            (detectPlatformMention(l, sendPlatforms) != null || Regex("\\b[a-z]{2,20}\\s+ko\\b", RegexOption.IGNORE_CASE).containsMatchIn(l))

        if (wantsCreateMedia && wantsShareSend) {
            val creationSite = extractWebsiteTarget(clean)
            val destApp = detectPlatformMention(clean, sendPlatforms) ?: "WhatsApp"
            val creationApp = detectPlatformMention(clean, creationPlatforms)
                ?: detectInstalledAppMention(clean, installedApps)?.takeIf { !it.label.equals(destApp, true) }?.label
            return when {
                creationSite.isNotEmpty() -> listOf(
                    PlanStep(AgentType.WEB, "autonomous_web_task", "url=$creationSite||goal=$clean")
                )
                creationApp != null -> listOf(
                    PlanStep(
                        AgentType.SCREEN_UI,
                        "cross_app_ui",
                        "app=$creationApp||goal=Step 1: Open $creationApp (if Meta AI isn't standalone, open WhatsApp Meta AI), type the generated visual prompt for '$clean', submit it, and `wait` until rendering finishes completely. Step 2: Save/download/forward/share the generated result to $destApp for the recipient mentioned in '$clean', follow AUTO_SEND rule before final Send, and verify delivery."
                    )
                )
                else -> listOf(
                    PlanStep(AgentType.IMAGE, "generate_image", clean),
                    PlanStep(AgentType.SCREEN_UI, "share_image_cross_app", "app=$destApp||goal=$clean")
                )
            }
        }

        // 2. Multi-task decomposition: background media/device control + cross-app/web UI goal
        val clauses = splitNaturalClauses(clean)
        if (clauses.size >= 2) {
            val mediaOrSysSteps = ArrayList<PlanStep>()
            val uiClauses = ArrayList<String>()
            for (c in clauses) {
                when {
                    isMediaPlayClause(c) -> mediaOrSysSteps.add(
                        PlanStep(AgentType.MAIN_ASSISTANT, "run_sub_command", extractMediaPlayCommand(c))
                    )
                    isDeviceControlClause(c) -> mediaOrSysSteps.add(
                        PlanStep(AgentType.MAIN_ASSISTANT, "run_sub_command", c)
                    )
                    looksLikeUiTaskClause(c) || detectInstalledAppMention(c, installedApps) != null || uiClauses.isNotEmpty() ->
                        uiClauses.add(c)
                }
            }
            if (mediaOrSysSteps.isNotEmpty() && uiClauses.isNotEmpty()) {
                val mergedUiGoal = uiClauses.joinToString(", ")
                val webTarget = extractWebsiteTarget(mergedUiGoal)
                val appHint = detectPlatformMention(mergedUiGoal)
                    ?: detectInstalledAppMention(mergedUiGoal, installedApps)?.label.orEmpty()
                val uiStep = if (webTarget.isNotEmpty()) {
                    PlanStep(AgentType.WEB, "autonomous_web_task", "url=$webTarget||goal=$mergedUiGoal")
                } else {
                    PlanStep(AgentType.SCREEN_UI, "cross_app_ui", "app=$appHint||goal=$mergedUiGoal")
                }
                return mediaOrSysSteps + uiStep
            }
        }

        // 3. Single rich cross-app email / social DM / AI-app / website / installed-app workflow
        val mailOrSocialApp = detectPlatformMention(
            l,
            listOf(
                "outlook" to "Outlook", "gmail" to "Gmail", "instagram" to "Instagram",
                "telegram" to "Telegram", "linkedin" to "LinkedIn", "slack" to "Slack",
                "discord" to "Discord", "teams" to "Teams", "snapchat" to "Snapchat", "twitter" to "X"
            )
        )
        if (mailOrSocialApp != null && Regex("\\b(email|mail|bhejo|send|likho|compose|leave|sick|dm|post|reply|message|msg)\\b").containsMatchIn(l)) {
            return listOf(PlanStep(AgentType.SCREEN_UI, "cross_app_ui", "app=$mailOrSocialApp||goal=$clean"))
        }

        val namedCreationApp = detectPlatformMention(l, creationPlatforms)
        if (namedCreationApp != null && (createVerbRegex.containsMatchIn(l) || mediaNounRegex.containsMatchIn(l) || l.contains("prompt"))) {
            val site = extractWebsiteTarget(clean)
            return if (site.isNotEmpty()) {
                listOf(PlanStep(AgentType.WEB, "autonomous_web_task", "url=$site||goal=$clean"))
            } else {
                listOf(PlanStep(AgentType.SCREEN_UI, "cross_app_ui", "app=$namedCreationApp||goal=$clean"))
            }
        }

        val siteUrl = extractWebsiteTarget(clean)
        if (siteUrl.isNotEmpty() && Regex("\\b(create|banao|banane|generate|fill|form|submit|upload|post|book|download)\\b").containsMatchIn(l)) {
            return listOf(PlanStep(AgentType.WEB, "autonomous_web_task", "url=$siteUrl||goal=$clean"))
        }

        // 4. Universal Installed App Interactive Task (e.g. "Zomato me...", "Picsart me...", "Threads par...")
        val anyInstalledApp = detectInstalledAppMention(clean, installedApps)
        if (anyInstalledApp != null &&
            Regex("\\b(prompt|generate|create|banao|banane|banwao|fill|form|order|book|cart|download|upload|post|comment|forward|dm)\\b").containsMatchIn(l)
        ) {
            return listOf(PlanStep(AgentType.SCREEN_UI, "cross_app_ui", "app=${anyInstalledApp.label}||goal=$clean"))
        }

        return emptyList()
    }

    data class DownloadChainSpec(
        val website: String,
        val destApp: String,
        val destContact: String
    )

    /** Pure-JVM extractor for YouTube -> Specific Website -> Download -> WhatsApp/Instagram Share workflows. */
    fun extractDownloadChainSpec(rawInput: String): DownloadChainSpec? {
        val clean = normalizeCreationSpeech(rawInput)
        val l = clean.lowercase(Locale.ROOT)
        if (!l.contains("youtube") && !l.contains("youtu.be")) return null
        if (!l.contains("download") && !l.contains("downlod")) return null
        val site = extractWebsiteTarget(clean).ifBlank {
            Regex("\\b(y2mate|ssyoutube|savefrom|cobalt|ytmp3|ytmp4|snaptube|ymp4)\\b", RegexOption.IGNORE_CASE)
                .find(l)?.value?.let { "$it.com" }.orEmpty()
        }
        val destApp = when {
            l.contains("instagram") || l.contains("insta") -> "Instagram"
            l.contains("whatsapp") -> "WhatsApp"
            l.contains("telegram") -> "Telegram"
            else -> ""
        }
        val contact = (Regex("\\b([A-Za-z]{2,18}(?:\\s+[A-Za-z]{2,18})?)\\s+ko\\s+(?:whatsapp|instagram|insta|telegram)\\b", RegexOption.IGNORE_CASE)
            .findAll(clean)
            .lastOrNull()
            ?.groupValues?.get(1)
            ?: Regex("\\b(?:whatsapp|instagram|insta|telegram)\\s+(?:par|pe|mein|me|on)\\s+([A-Za-z]{2,18}(?:\\s+[A-Za-z]{2,18})?)\\s+ko\\b", RegexOption.IGNORE_CASE)
                .findAll(clean)
                .lastOrNull()
                ?.groupValues?.get(1))
            ?.trim()
            ?.replace(Regex("^(?:karke|aur|and|to|video|audio|mp3|mp4|file|se)\\s+", RegexOption.IGNORE_CASE), "")
            ?.trim()
            .orEmpty()
        return DownloadChainSpec(website = site, destApp = destApp, destContact = contact)
    }

    /**
     * Pure-JVM testable multi-step workflow planner for cross-agent requests.
     */
    fun detectMultiStepPlan(rawInput: String, installedApps: List<AppInfo> = emptyList()): List<PlanStep> {
        val clean = normalizeCreationSpeech(rawInput)
        val l = clean.lowercase(Locale.ROOT)

        // Pipeline 0: YouTube -> Specific Website -> Download -> WhatsApp/Instagram Share
        extractDownloadChainSpec(clean)?.let { spec ->
            if (spec.website.isNotBlank() || spec.destApp.isNotBlank()) {
                return listOf(PlanStep(AgentType.SCREEN_UI, "youtube_web_download_share", clean))
            }
        }

        // Pipeline 1: Image generation + Website upload + preview confirmation
        val hasNamedCreationTool = creationPlatforms.any { Regex("\\b${Regex.escape(it.first)}\\b").containsMatchIn(l) } ||
            detectPlatformMention(l, listOf("whatsapp" to "WhatsApp", "telegram" to "Telegram", "instagram" to "Instagram")) != null
        val wantsImage = mediaNounRegex.containsMatchIn(l) && createVerbRegex.containsMatchIn(l)
        val wantsWebUpload = l.contains("upload") || l.contains("website") || (!hasNamedCreationTool && extractWebsiteTarget(clean).isNotEmpty())
        if (wantsImage && wantsWebUpload && !hasNamedCreationTool) {
            return listOf(
                PlanStep(AgentType.IMAGE, "generate_image", clean),
                PlanStep(AgentType.WEB, "open_web_upload", clean)
            )
        }

        // Pipeline 2: Deep Web Research + Document Report (PDF/DOCX/MD)
        val wantsResearch = l.contains("research") || l.contains("compare websites")
        val wantsDocReport = l.contains("pdf") || l.contains("docx") || l.contains("report") || l.contains("markdown")
        if (wantsResearch && wantsDocReport) {
            return listOf(
                PlanStep(AgentType.RESEARCH, "deep_research", clean),
                PlanStep(AgentType.FILE, "export_report", clean)
            )
        }

        // Pipeline 3: Video Script + Subtitles/Short Reel
        val wantsVideoScript = (l.contains("video") || l.contains("reel")) && l.contains("script") &&
            (l.contains("subtitle") || l.contains("caption") || l.contains("srt") || l.contains("vtt") || l.contains("reel"))
        if (wantsVideoScript) {
            return listOf(
                PlanStep(AgentType.VIDEO, "write_script", clean),
                PlanStep(AgentType.VIDEO, "export_subtitles", clean)
            )
        }

        // Pipeline 4: Natural Multi-Task & Universal Cross-App / Cross-Website Orchestration
        return decomposeNaturalMultiTask(clean, installedApps)
    }

    fun executeAutonomousPipeline(context: Context, rawRequest: String, steps: List<PlanStep>): ActionResult {
        AiRouter.resetCancellation()
        cancelRequested.set(false)
        NovaState.setTaskProgress(true, rawRequest.take(64), "Running ${steps.size}-step workflow")
        val seenSignatures = HashSet<String>()
        val outputs = ArrayList<String>()
        var sharedImageFile: File? = null
        var sharedTextBody = ""
        var sharedDocFile: File? = null

        // If a play-music subtask exists alongside a cross-app UI task and only regular YouTube
        // (no background player like Spotify/YT Music) is installed, run the UI task BEFORE YouTube
        // so Android doesn't pause playback when switching apps.
        val appIdx = AppIndex(context).apply { refresh(false) }
        val hasBgMusicApp = listOf(
            "com.spotify.music",
            "com.google.android.apps.youtube.music",
            "com.jio.media.jiobeats",
            "com.gaana",
            "com.bsbportal.music"
        ).any { appIdx.byPackage(it) != null }
        val orderedSteps = if (!hasBgMusicApp &&
            steps.any { it.action == "run_sub_command" && it.input.startsWith("play ", true) } &&
            steps.any { it.action == "cross_app_ui" || it.action == "autonomous_web_task" }
        ) {
            val deferredPlay = steps.filter { it.action == "run_sub_command" && it.input.startsWith("play ", true) }
            val primary = steps.filterNot { it.action == "run_sub_command" && it.input.startsWith("play ", true) }
            primary + deferredPlay
        } else {
            steps
        }

        for ((idx, step) in orderedSteps.take(MAX_AUTONOMOUS_STEPS).withIndex()) {
            if (cancelRequested.get() || AiRouter.isCancelled()) {
                NovaState.recordAgentStep(step.agent.displayName, step.action, "CANCELLED", "Stopped by user")
                NovaState.setTaskProgress(false, rawRequest.take(64), "Cancelled")
                return ActionResult(ActionStatus.FAILED, "Autonomous workflow cancelled.", step.agent)
            }
            val sig = "${step.agent}:${step.action}:${step.input.take(60)}"
            if (!seenSignatures.add(sig)) {
                NovaState.recordAgentStep(step.agent.displayName, step.action, "LOOP_GUARD", "Skipped repeated step")
                break
            }

            NovaState.update(activeAgent = step.agent.displayName)
            NovaState.setTaskProgress(true, rawRequest.take(64), "Step ${idx + 1}/${orderedSteps.size}: ${step.action}")

            when (step.action) {
                "youtube_web_download_share" -> {
                    val spec = extractDownloadChainSpec(step.input)
                    val acc = NovaAccessibility.instance
                    if (acc == null || !Prefs.hasAi(context)) {
                        val msg = "YouTube download aur share chain chalane ke liye Accessibility aur AI provider ON rakhein."
                        outputs.add(msg)
                        NovaState.recordAgentStep(step.agent.displayName, step.action, "NEEDS_SETUP", msg)
                    } else {
                        val provider = AiRouter.resolveProviderChain(context, AiTaskType.REASONING).firstOrNull()
                            ?: Prefs.aiProvider(context)
                        val key = Prefs.aiKey(context, provider)
                        val model = AiRouter.resolveModelForTask(provider, Prefs.aiModel(context, provider), AiTaskType.REASONING)
                        val customUrl = Prefs.customAiBaseUrl(context)
                        val sinceMs = System.currentTimeMillis()

                        // Phase 1: Copy YouTube video link to clipboard via Share -> Copy link
                        val copyLatch = CountDownLatch(1)
                        var copiedUrl = ""
                        acc.startAgent(
                            goal = "On the current YouTube video (or open YouTube first if not foreground), tap Share -> Copy link so the YouTube URL is copied to clipboard.",
                            key = key,
                            model = model,
                            provider = provider,
                            customBaseUrl = customUrl,
                            initialAppHint = "YouTube",
                            initialSpeech = "YouTube video link copy kar raha hoon",
                            onComplete = { _, _ ->
                                copiedUrl = acc.readClipboardText()
                                copyLatch.countDown()
                            }
                        )
                        copyLatch.await(75, TimeUnit.SECONDS)
                        if (copiedUrl.isBlank()) copiedUrl = acc.readClipboardText()

                        if (!NovaAccessibility.hasValidYouTubeClipboardUrl(copiedUrl)) {
                            val msg = "Clipboard par valid YouTube link nahi mila. Video khol kar dubara bolo."
                            outputs.add(msg)
                            NovaState.recordAgentStep(step.agent.displayName, step.action, "FAILED", msg)
                        } else if (spec != null && spec.website.isNotBlank()) {
                            // Phase 2: Open specified website in Chrome, paste URL & trigger Download (pause + voice alert if CAPTCHA)
                            val targetUrl = if (spec.website.startsWith("http")) spec.website else "https://${spec.website}"
                            val chromeIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(targetUrl)).apply {
                                setPackage("com.android.chrome")
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(chromeIntent) }.onFailure {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, android.net.Uri.parse(targetUrl))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            }
                            runCatching { Thread.sleep(1600) }
                            val webLatch = CountDownLatch(1)
                            var captchaHit = false
                            acc.startAgent(
                                goal = "Paste the copied YouTube URL ($copiedUrl) into the input box on ${spec.website} and tap Download. If any CAPTCHA appears, STOP and ask user.",
                                key = key,
                                model = model,
                                provider = provider,
                                customBaseUrl = customUrl,
                                initialAppHint = "Chrome",
                                extraContext = "Clipboard already contains: $copiedUrl. Focus the URL input box, paste or type it, and click Download.",
                                initialSpeech = "${spec.website} par download shuru kar raha hoon",
                                onComplete = { _, msg ->
                                    val live = UiScreenMapper.captureLiveScreen(acc)?.graph?.let { UiScreenMapper.readVisibleScreenSummary(it) }.orEmpty()
                                    if (NovaAccessibility.isCaptchaText(msg) || NovaAccessibility.isCaptchaText(live)) {
                                        captchaHit = true
                                    }
                                    webLatch.countDown()
                                }
                            )
                            webLatch.await(90, TimeUnit.SECONDS)

                            if (captchaHit) {
                                val captchaMsg = "${spec.website} par CAPTCHA verification aa gaya hai. Please screen par verify karo, phir main aage badhunga."
                                FloatingOrbService.postBubble(context, "CAPTCHA Alert", captchaMsg, 10_000L)
                                outputs.add(captchaMsg)
                                NovaState.recordAgentStep(step.agent.displayName, step.action, "CAPTCHA_PAUSED", captchaMsg)
                            } else {
                                // Phase 3: Watch Downloads folder / MediaStore for completed .mp4/.mkv/.mp3
                                FloatingOrbService.postBubble(context, "Download complete hone ka wait...", spec.website, 8_000L)
                                val downloaded = FileAssistant.DownloadCompletionWatcher.waitForNewDownload(context, sinceMs, 90_000L)
                                if (downloaded == null) {
                                    val msg = "${spec.website} se download shuru kiya hai, file complete hote hi Downloads mein milegi."
                                    outputs.add(msg)
                                    NovaState.recordAgentStep(step.agent.displayName, step.action, "PENDING", msg)
                                } else {
                                    val mediaUri = downloaded.uri ?: downloaded.file?.let { f ->
                                        runCatching {
                                            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                        }.getOrNull()
                                    }
                                    val destApp = spec.destApp.ifBlank { "WhatsApp" }
                                    val destPkg = when {
                                        destApp.equals("Instagram", true) -> "com.instagram.android"
                                        destApp.equals("Telegram", true) -> "org.telegram.messenger"
                                        else -> "com.whatsapp"
                                    }
                                    val shareTitle = "${downloaded.displayName} download ho gaya! $destApp par${if (spec.destContact.isNotBlank()) " ${spec.destContact} ko" else ""} bhejun?"
                                    val doShare = {
                                        if (mediaUri != null) {
                                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = downloaded.mimeType
                                                putExtra(Intent.EXTRA_STREAM, mediaUri)
                                                setPackage(destPkg)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            runCatching { context.startActivity(sendIntent) }.onFailure {
                                                runCatching {
                                                    context.startActivity(
                                                        Intent.createChooser(sendIntent.setPackage(null), "Share via Nova")
                                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (Prefs.autoSendCrossApp(context) && mediaUri != null) {
                                        doShare()
                                        val msg = "${downloaded.displayName} download ho gaya aur $destApp share khol diya hai."
                                        outputs.add(msg)
                                        NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", msg)
                                    } else {
                                        ActionExecutor.pending = ActionExecutor.PendingConfirmation(
                                            prompt = shareTitle,
                                            onConfirm = {
                                                doShare()
                                                "${downloaded.displayName} $destApp par share karne ke liye khol diya hai."
                                            },
                                            onCancel = { "Theek hai, file Downloads mein save hai." }
                                        )
                                        FloatingOrbService.postConfirm(
                                            context = context,
                                            title = "Download Complete — Share?",
                                            detail = shareTitle,
                                            confirmLabel = "Share Now",
                                            cancelLabel = "Keep Local",
                                            onConfirm = { doShare() },
                                            onCancel = {}
                                        )
                                        outputs.add(shareTitle)
                                        NovaState.recordAgentStep(step.agent.displayName, step.action, "AWAITING_CONFIRM", shareTitle)
                                    }
                                }
                            }
                        } else {
                            outputs.add("YouTube link copy ho gaya: $copiedUrl")
                            NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", copiedUrl)
                        }
                    }
                }

                "run_sub_command" -> {
                    FloatingOrbService.postBubble(context, "Chala raha hoon: ${step.input.take(40)}", "", 7_000L)
                    val reply = ActionExecutor.runSubCommandSync(context, step.input)
                    outputs.add("${outputs.size + 1}. $reply")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", reply.take(120))
                    if (step.input.startsWith("play ", true) && orderedSteps.size > idx + 1) {
                        runCatching { Thread.sleep(1500) }
                    }
                }

                "cross_app_ui" -> {
                    val appHint = step.input.substringAfter("app=", "").substringBefore("||").trim()
                    val goal = step.input.substringAfter("||goal=", step.input).trim()
                    val acc = NovaAccessibility.instance
                    if (acc == null) {
                        val msg = "${appHint.ifEmpty { "App" }} ke andar automatic type aur photo generate karne ke liye Android Settings -> Accessibility -> Nova ko ON karna zaroori hai."
                        FloatingOrbService.postConfirm(
                            context = context,
                            title = "Accessibility Permission ON Karein",
                            detail = msg,
                            confirmLabel = "Open Accessibility",
                            cancelLabel = "Dismiss",
                            onConfirm = {
                                runCatching {
                                    context.startActivity(
                                        Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            },
                            onCancel = {}
                        )
                        outputs.add("${outputs.size + 1}. $msg")
                        NovaState.recordAgentStep(step.agent.displayName, step.action, "NEEDS_PERMISSION", msg)
                    } else if (!Prefs.hasAi(context)) {
                        val msg = "Screen automation ke liye Settings me ek AI API key save karein."
                        outputs.add("${outputs.size + 1}. $msg")
                        NovaState.recordAgentStep(step.agent.displayName, step.action, "FAILED", msg)
                    } else {
                        val wantsVisual = mediaNounRegex.containsMatchIn(goal) && createVerbRegex.containsMatchIn(goal)
                        val extraPromptContext = if (wantsVisual) {
                            FloatingOrbService.postBubble(context, "Smart prompt bana raha hoon ✨", goal.take(70), 8_000L)
                            val polished = polishVisualPrompt(context, goal, appHint)
                            if (polished.isNotBlank()) {
                                "AUTO-GENERATED PROMPT TO TYPE INTO $appHint:\n$polished\n\nInstructions: Focus the prompt box in $appHint, type or paste the exact prompt above, submit/send immediately, wait patiently (`wait`) while the image renders, and if a recipient app/contact is named in Goal, save/share/forward it there."
                            } else ""
                        } else ""

                        val provider = AiRouter.resolveProviderChain(context, AiTaskType.REASONING).firstOrNull()
                            ?: Prefs.aiProvider(context)
                        val key = Prefs.aiKey(context, provider).ifEmpty { Prefs.activeKey(context) }
                        val model = AiRouter.resolveModelForTask(provider, Prefs.aiModel(context, provider), AiTaskType.REASONING)
                        val customUrl = Prefs.customAiBaseUrl(context)
                        val latch = CountDownLatch(1)
                        var uiOk = false
                        var uiMsg = "Screen par poora nahi ho paya, ek baar dekh lo."
                        val heuristicPlan = buildHeuristicAutopilotPlan(goal, appIdx.apps)
                        acc.startAgent(
                            goal = goal,
                            key = key,
                            model = model,
                            provider = provider,
                            customBaseUrl = customUrl,
                            initialAppHint = appHint.ifEmpty { heuristicPlan?.targetApp.orEmpty() },
                            extraContext = extraPromptContext,
                            subGoals = heuristicPlan?.subGoals.orEmpty(),
                            initialSpeech = heuristicPlan?.initialSpeech.orEmpty(),
                            onComplete = { ok, msg ->
                                uiOk = ok
                                uiMsg = msg
                                latch.countDown()
                            }
                        )
                        val deadline = System.currentTimeMillis() + 185_000L
                        while (latch.count > 0 && System.currentTimeMillis() < deadline) {
                            if (cancelRequested.get() || AiRouter.isCancelled()) {
                                acc.stopAgent()
                                break
                            }
                            latch.await(500, TimeUnit.MILLISECONDS)
                        }
                        outputs.add(uiMsg)
                        NovaState.recordAgentStep(step.agent.displayName, step.action, if (uiOk) "COMPLETED" else "FINISHED", uiMsg.take(120))
                    }
                }

                "share_image_cross_app" -> {
                    val destApp = step.input.substringAfter("app=", "").substringBefore("||").trim().ifEmpty { "WhatsApp" }
                    val goal = step.input.substringAfter("||goal=", step.input).trim()
                    val img = sharedImageFile
                    if (img != null && img.exists()) {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", img)
                        val destPkg = appIdx.bestMatch(destApp)?.takeIf { it.second >= 0.55 }?.first?.pkg
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "image/*"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            if (destPkg != null) setPackage(destPkg)
                        }
                        val opened = runCatching { context.startActivity(sendIntent) }.isSuccess ||
                            runCatching {
                                context.startActivity(
                                    Intent.createChooser(sendIntent.setPackage(null), "Share Image to $destApp")
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }.isSuccess
                        if (opened && NovaAccessibility.instance != null && Prefs.hasAi(context)) {
                            runCatching { Thread.sleep(1300) }
                            val provider = AiRouter.resolveProviderChain(context, AiTaskType.REASONING).firstOrNull()
                                ?: Prefs.aiProvider(context)
                            val key = Prefs.aiKey(context, provider).ifEmpty { Prefs.activeKey(context) }
                            val model = AiRouter.resolveModelForTask(provider, Prefs.aiModel(context, provider), AiTaskType.REASONING)
                            val latch = CountDownLatch(1)
                            var uiMsg = "$destApp me image share screen khol di hai."
                            NovaAccessibility.instance?.startAgent(
                                goal = "Select recipient in $destApp for: '$goal', follow AUTO_SEND rule on final Send, and verify sent.",
                                key = key,
                                model = model,
                                provider = provider,
                                customBaseUrl = Prefs.customAiBaseUrl(context),
                                onComplete = { _, msg ->
                                    uiMsg = msg
                                    latch.countDown()
                                }
                            )
                            val deadline = System.currentTimeMillis() + 90_000L
                            while (latch.count > 0 && System.currentTimeMillis() < deadline) {
                                if (cancelRequested.get() || AiRouter.isCancelled()) {
                                    NovaAccessibility.instance?.stopAgent()
                                    break
                                }
                                latch.await(500, TimeUnit.MILLISECONDS)
                            }
                            outputs.add("${outputs.size + 1}. $destApp: $uiMsg")
                        } else {
                            outputs.add("${outputs.size + 1}. ${img.name} share ke liye $destApp khol diya hai.")
                        }
                    }
                }

                "autonomous_web_task" -> {
                    val webUrl = step.input.substringAfter("url=", "").substringBefore("||").trim()
                    val webGoal = step.input.substringAfter("||goal=", step.input).trim()
                    WebAgentActivity.launchAutonomous(context, webUrl, webGoal, sharedImageFile?.absolutePath.orEmpty())
                    val msg = "Web Agent ne $webUrl khol kar task shuru kar diya hai."
                    outputs.add("${outputs.size + 1}. $msg")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", webUrl)
                }

                "generate_image" -> {
                    val preset = detectImagePreset(step.input)
                    val prompt = step.input
                        .replace(Regex("(?i)\\b(and\\s+upload.*|to\\s+my\\s+website.*|aur\\s+website.*|aur\\s+whatsapp.*|aur\\s+telegram.*|aur\\s+instagram.*)\\b"), "")
                        .trim()
                        .ifEmpty { step.input }
                    val res = ImageStudioManager.generateImages(context, prompt, preset, variations = 1)
                    if (!res.ok || res.images.isEmpty()) {
                        NovaState.recordAgentStep(step.agent.displayName, step.action, "FAILED", res.message)
                        NovaState.setTaskProgress(false, rawRequest.take(64), "Failed at image generation")
                        runCatching {
                            context.startActivity(
                                Intent(context, ImageStudioActivity::class.java)
                                    .putExtra(ImageStudioActivity.EXTRA_PROMPT, prompt)
                                    .putExtra(ImageStudioActivity.EXTRA_TARGET_SITE_URL, extractWebsiteTarget(step.input))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                        return ActionResult(ActionStatus.FAILED, "${res.message} Image Studio khol diya hai.", AgentType.IMAGE)
                    }
                    sharedImageFile = res.images.first().file
                    outputs.add("Step 1 (Image Agent): Generated ${sharedImageFile.name} via ${res.images.first().providerLabel}.")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", sharedImageFile.name)
                }

                "open_web_upload" -> {
                    val targetUrl = extractWebsiteTarget(step.input)
                    val i = Intent(context, WebAgentActivity::class.java).apply {
                        putExtra(WebAgentActivity.EXTRA_URL, targetUrl)
                        sharedImageFile?.let { putExtra(WebAgentActivity.EXTRA_UPLOAD_FILE, it.absolutePath) }
                        putExtra(
                            WebAgentActivity.EXTRA_GOAL,
                            "Upload the generated image, prepare content preview, and ask user confirmation before publishing."
                        )
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(i) }
                    val msg = if (targetUrl.isNotEmpty()) {
                        "Step 2 (Web Agent): Opened $targetUrl with ${sharedImageFile?.name ?: "image"} queued for upload. Web Agent will preview and ask confirmation before publishing."
                    } else {
                        "Step 2 (Web Agent): Opened Web Agent with ${sharedImageFile?.name ?: "image"} ready — enter your website URL, attach/upload, and confirm before publishing."
                    }
                    outputs.add(msg)
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "NEEDS_CONFIRMATION", msg)
                }

                "deep_research" -> {
                    val (report, _) = WebResearchHelper.deepResearchReport(context, step.input, createPdf = false)
                    sharedTextBody = report
                    outputs.add("Step 1 (Research Agent): Verified multi-source research complete (${report.length} chars).")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", report.take(120))
                }

                "export_report" -> {
                    val fmt = DocumentGenerator.detectFormat(step.input)
                    val title = step.input.replace(Regex("(?i)\\b(research|report|pdf|docx|create|banao|save)\\b"), " ")
                        .replace(Regex("\\s+"), " ").trim().ifEmpty { "Nova Research Report" }
                    val doc = DocumentGenerator.generateFromTopicOrBody(
                        context,
                        title,
                        sharedTextBody.ifBlank { step.input },
                        fmt,
                        useAiToExpand = sharedTextBody.isBlank()
                    )
                    sharedDocFile = doc.file
                    outputs.add("Step 2 (Document Agent): Saved ${doc.format.label} '${doc.file.name}' (${doc.bytesCount / 1024} KB).")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", doc.file.name)
                }

                "write_script" -> {
                    sharedTextBody = VideoStudioManager.generateVideoScript(context, step.input, 30)
                    outputs.add("Step 1 (Video Agent): Video script prepared.")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", sharedTextBody.take(120))
                }

                "export_subtitles" -> {
                    val vtt = step.input.lowercase(Locale.ROOT).contains("vtt")
                    val subFile = VideoStudioManager.saveSubtitlesFile(context, "nova_script", sharedTextBody.ifBlank { step.input }, vtt = vtt)
                    sharedDocFile = subFile
                    outputs.add("Step 2 (Video Agent): Exported captions file ${subFile.name}.")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", subFile.name)
                }
            }
        }

        val combined = if (sharedTextBody.isNotBlank() && outputs.any { it.contains("Research") || it.contains("Video") }) {
            outputs.joinToString("\n") + "\n\n" + sharedTextBody.take(1200)
        } else {
            outputs.joinToString("\n")
        }
        val finalStatus = classifyOutcome(combined)
        NovaState.setTaskProgress(false, rawRequest.take(64), "Completed (${outputs.size} steps)")
        return ActionResult(finalStatus, combined, steps.lastOrNull()?.agent ?: AgentType.MAIN_ASSISTANT, sharedDocFile ?: sharedImageFile)
    }

    fun extractTravelDestination(raw: String): String {
        val clean = HinglishConverter.toHinglish(raw).trim()
        val m1 = Regex("(?:travel plan|trip plan|trip|safar|yatra)\\s+(?:for|to|ke liye|ka|ki)\\s+([a-zA-Z][a-zA-Z\\s]{1,30})", RegexOption.IGNORE_CASE).find(clean)
        val m2 = Regex("([a-zA-Z][a-zA-Z\\s]{1,28})\\s+(?:ka|ki|ke liye)\\s+(?:travel plan|trip plan|trip|yatra)", RegexOption.IGNORE_CASE).find(clean)
        val m3 = Regex("(?:kal|tomorrow|aaj|parso|next week|mujhe|main|hum|going to|travel to)\\s+(?:kal\\s+|aaj\\s+|tomorrow\\s+)?([a-zA-Z][a-zA-Z\\s]{1,24})\\s+(?:jaana|jana|jaane|ja raha|jaa raha|travel karna)", RegexOption.IGNORE_CASE).find(clean)
        val rawDest = (m1?.groupValues?.get(1) ?: m2?.groupValues?.get(1) ?: m3?.groupValues?.get(1)).orEmpty()
        return rawDest
            .replace(Regex("\\b(banao|prepare|karo|please|mera|my|nova|plan|ready)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun tryContinueActiveTask(context: Context, userInput: String): String? {
        if (!hasActiveTask()) return null
        val t = activeTask ?: return null
        val lower = userInput.lowercase(Locale.ROOT).trim()
        if (lower in setOf("cancel", "chhodo", "rehne do", "stop", "nahi")) {
            clearActiveTask()
            return "Active task cancel kar diya hai."
        }
        if (t.kind == "travel_plan" && t.awaitingSlot == "destination") {
            val dest = userInput.replace(Regex("^(?:for|to|main|hum)?\\s*", RegexOption.IGNORE_CASE), "").trim()
            if (dest.length >= 2) {
                clearActiveTask()
                return executeTravelPlanWorkflow(context, dest, userInput)
            }
        }
        return null
    }

    fun executeTravelPlanWorkflow(context: Context, destinationHint: String, rawRequest: String): String {
        val dest = destinationHint.ifBlank { extractTravelDestination(rawRequest) }
        if (dest.isBlank()) {
            activeTask = ActiveTaskState(
                kind = "travel_plan",
                description = "Prepare travel plan",
                awaitingSlot = "destination"
            )
            return "Zaroor! Aap kis jagah (destination) ka travel plan banana chahte ho? Shehar ya station ka naam bolo."
        }

        NovaState.update(activeAgent = "Orchestrator (Travel + Planner)")
        val sections = ArrayList<String>()
        sections.add("Travel Plan ready for $dest:")

        val checklist = RailRadarHelper.getChecklist(context)
        val pendingItems = checklist.filter { !it.checked }.map { it.name }
        sections.add(
            if (pendingItems.isEmpty()) "1. Packing Checklist: Sabhi items packed hain."
            else "1. Packing Checklist (${pendingItems.size} pending): ${pendingItems.take(5).joinToString(", ")}."
        )

        val trainNo = RailRadarHelper.extractTrainNumber(rawRequest) ?: RailRadarHelper.recentTrainNo()
        if (!trainNo.isNullOrBlank()) {
            val trainNote = if (PhoneInfoHelper.isOnline(context) && Prefs.railRadarKey(context).isNotEmpty()) {
                RailRadarHelper.getLiveTrainStatusVoice(context, "train $trainNo status")
            } else {
                "Remembered Train $trainNo — live status dekhne ke liye bolo 'Train $trainNo status'."
            }
            sections.add("2. Train Info: $trainNote")
        } else {
            sections.add("2. Transport: Train status dekhne ke liye train number bolo, ya '$dest ka rasta dikhao' bolo.")
        }

        val weather = if (PhoneInfoHelper.isOnline(context)) NearbyPlacesHelper.fetchWeather(context)
        else "Offline mode — internet ON hone par live weather check kar sakte ho."
        sections.add("3. Weather: $weather")

        DailyPlannerStore.addTask(context, "Travel prep for $dest (ID, ticket, charger, powerbank)")
        sections.add("4. Planner: '$dest travel prep' task Daily Planner me add kar diya hai.")

        if (PhoneInfoHelper.isOnline(context) && Prefs.hasAi(context)) {
            val tips = GeminiClient.askWithAgentPrompt(
                context,
                "You are Nova's Travel Planner. Give 2 short practical travel tips for visiting $dest in India (no markdown).",
                "Give 2 quick preparation tips for traveling to $dest.",
                keepContext = false,
                maxTokens = 220
            )
            if (tips.isNotBlank() && !tips.contains("error", ignoreCase = true)) {
                sections.add("5. Smart Tips: $tips")
            }
        }

        clearActiveTask()
        NovaState.recordAgentStep("Travel Agent", "travel_plan", "COMPLETED", dest)
        return sections.joinToString("\n")
    }
}
