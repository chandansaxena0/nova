package com.nova.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Gemini AI client for Nova v18.1 Ultra Autopilot.
 * - Uses 3.x-first defaults (`gemini-3.5-flash-lite`, `gemini-3.8-flash`, `gemini-3.6-flash`)
 *   with automatic 2.5 fallback AND live `GET /v1beta/models` (`ListModels`) auto-discovery
 *   whenever any model returns HTTP 404.
 * - Supports dual auth (`x-goog-api-key` + `Authorization: Bearer`) for both `AIza...` and `AQ...` keys,
 *   Multi-Agent system prompts, Google Search Grounding, SSE Streaming, and Multimodal Vision.
 */
object GeminiClient {

    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
    const val FAST_MODEL = "gemini-3.5-flash-lite"
    val FALLBACK_MODELS = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash",
        "gemini-2.5-flash-lite",
        "gemini-3.5-flash",
        "gemini-3.1-flash-lite",
        "gemini-4-argon"
    )
    private val workingModelByKey = ConcurrentHashMap<Int, String>()
    private val discoveredModelsByKey = ConcurrentHashMap<Int, List<String>>()

    fun workingModelForKey(rawKey: String): String? =
        rawKey.trim().takeIf { it.isNotEmpty() }?.let { workingModelByKey[it.hashCode()] }

    /** Persists a newly auto-discovered working Gemini model if it differs from stored Prefs. */
    fun syncResolvedGeminiModel(context: Context, rawKey: String) {
        val resolved = workingModelForKey(rawKey) ?: return
        val current = Prefs.geminiModel(context)
        if (!resolved.equals(current, ignoreCase = true)) {
            Prefs.setGemini(context, rawKey.trim(), resolved)
        }
    }

    fun clearResolvedModelCache() {
        workingModelByKey.clear()
        discoveredModelsByKey.clear()
    }

    data class TestOutcome(val ok: Boolean, val workingModel: String, val message: String)
    data class GroundedReply(val text: String, val sources: List<Pair<String, String>>)

    private data class ChatTurn(val role: String, val text: String)
    private val chatHistory = ArrayList<ChatTurn>()

    /** Stores a question/answer pair that Nova answered locally, so follow-up questions have context. */
    fun rememberExchange(context: Context, userText: String, reply: String) {
        if (Prefs.privacyPaused(context) || userText.isBlank() || reply.isBlank()) return
        FollowUpTracker.markActive()
        synchronized(chatHistory) {
            chatHistory.add(ChatTurn("user", userText))
            chatHistory.add(ChatTurn("model", reply))
            while (chatHistory.size > 14) chatHistory.removeAt(0)
        }
    }

    fun clearChatHistory() {
        synchronized(chatHistory) { chatHistory.clear() }
    }

    /** Restores recent conversation turns from persistent SQLite history (NovaMemoryDb). */
    fun restoreChatHistory(exchanges: List<Pair<String, String>>) {
        synchronized(chatHistory) {
            chatHistory.clear()
            exchanges.takeLast(7).forEach { (userText, replyText) ->
                if (userText.isNotBlank() && replyText.isNotBlank()) {
                    chatHistory.add(ChatTurn("user", userText))
                    chatHistory.add(ChatTurn("model", replyText))
                }
            }
        }
    }

    fun chatHistorySize(): Int = synchronized(chatHistory) { chatHistory.size }

    private fun isGemini4ReasoningModel(model: String): Boolean {
        val low = model.lowercase(Locale.ROOT)
        return low.contains("gemini-4")
    }

    private fun supportsZeroThinkingBudget(model: String): Boolean {
        val low = model.lowercase(Locale.ROOT)
        if (isGemini4ReasoningModel(low) || low.contains("pro")) return false
        return low.contains("2.5") || low.contains("3.5") || low.contains("3.6") ||
            low.contains("3.8") || low.contains("3.1") || low.contains("flash-lite") || low.contains("flash")
    }

    fun buildGenerationConfig(
        model: String,
        temp: Double,
        maxTokens: Int,
        jsonMode: Boolean = false,
        thinkingLevel: String = "LOW"
    ): JSONObject {
        val low = model.lowercase(Locale.ROOT)
        val isGemini4 = isGemini4ReasoningModel(low)
        val isZeroBudgetFlash = supportsZeroThinkingBudget(low)
        val cfg = JSONObject()
        if (isGemini4) {
            val safeLevel = when (thinkingLevel.uppercase(Locale.ROOT)) {
                "LOW", "MEDIUM", "HIGH", "XHIGH" -> thinkingLevel.uppercase(Locale.ROOT)
                else -> "LOW"
            }
            cfg.put("maxOutputTokens", maxOf(maxTokens, 2048))
            cfg.put("thinkingConfig", JSONObject().put("thinkingLevel", safeLevel))
        } else {
            cfg.put("temperature", temp)
            cfg.put("maxOutputTokens", if (isZeroBudgetFlash) maxTokens else maxOf(maxTokens, 1536))
            if (isZeroBudgetFlash) {
                cfg.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            }
        }
        if (jsonMode) cfg.put("responseMimeType", "application/json")
        return cfg
    }

    private fun generationConfig(
        model: String,
        temp: Double,
        maxTokens: Int,
        jsonMode: Boolean = false,
        thinkingLevel: String = "LOW"
    ): JSONObject = buildGenerationConfig(model, temp, maxTokens, jsonMode, thinkingLevel)

    private fun adaptBodyForModel(body: JSONObject, targetModel: String): JSONObject {
        val copy = JSONObject(body.toString())
        val cfg = copy.optJSONObject("generationConfig") ?: return copy
        val low = targetModel.lowercase(Locale.ROOT)
        val isGemini4 = isGemini4ReasoningModel(low)
        val isZeroBudgetFlash = supportsZeroThinkingBudget(low)
        if (isGemini4) {
            cfg.remove("temperature")
            cfg.remove("topP")
            cfg.remove("topK")
            val curThinking = cfg.optJSONObject("thinkingConfig")
            val level = curThinking?.optString("thinkingLevel")?.takeIf { it.isNotBlank() } ?: "LOW"
            cfg.put("thinkingConfig", JSONObject().put("thinkingLevel", level))
            val curMax = cfg.optInt("maxOutputTokens", 2048)
            if (curMax < 2048) cfg.put("maxOutputTokens", 2048)
        } else if (isZeroBudgetFlash) {
            cfg.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            if (!cfg.has("temperature")) cfg.put("temperature", 0.4)
        } else {
            cfg.remove("thinkingConfig")
            if (!cfg.has("temperature")) cfg.put("temperature", 0.4)
            val curMax = cfg.optInt("maxOutputTokens", 1536)
            if (curMax < 1536) cfg.put("maxOutputTokens", 1536)
        }
        return copy
    }

    /**
     * Pure-JVM parser for `GET /v1beta/models` response.
     * Keeps active `generateContent` Gemini text/multimodal models and prioritizes `gemini-3.5-flash-lite` -> `gemini-3.8-flash` -> `gemini-2.5-flash-lite`.
     */
    fun parseAvailableGenerateModels(jsonBody: String): List<String> {
        val arr = try {
            JSONObject(jsonBody).optJSONArray("models")
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        data class ScoredModel(val id: String, val score: Int)
        val candidates = ArrayList<ScoredModel>()
        val seen = HashSet<String>()

        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val methods = item.optJSONArray("supportedGenerationMethods") ?: continue
            var supportsGenerate = false
            for (j in 0 until methods.length()) {
                if (methods.optString(j) == "generateContent") {
                    supportsGenerate = true
                    break
                }
            }
            if (!supportsGenerate) continue

            val id = item.optString("name").trim().removePrefix("models/")
            if (id.isBlank() || !seen.add(id)) continue
            val low = id.lowercase(Locale.ROOT)
            if (!low.startsWith("gemini-")) continue
            if (low.contains("embedding") || low.contains("tts") || low.contains("imagen") ||
                low.contains("veo") || low.contains("audio") || low.contains("live") ||
                low.contains("aqa") || low.contains("robotics") || low.contains("customtools") ||
                low.contains("-image") || low.contains("computer-use") || low.contains("hydrogen")
            ) continue

            var score = 0
            when {
                low == "gemini-3.5-flash-lite" || low.contains("gemini-3.5-flash-lite") -> score += 110
                low.contains("gemini-3.8-flash") -> score += 92
                low.contains("gemini-3.8") -> score += 80
                low.contains("gemini-3.5") -> score += 74
                low.contains("gemini-3.6") -> score += 70
                low.contains("gemini-2.5-flash-lite") -> score += 66
                low.contains("gemini-3.1") -> score += 62
                low.contains("gemini-3") -> score += 56
                low.contains("gemini-2.5") -> score += 48
                low.contains("gemini-4") -> score += 30
                low.contains("gemini-flash-latest") || low.contains("gemini-flash-lite-latest") -> score += 40
            }
            if (low.contains("flash-lite")) score += 22
            else if (low.contains("flash")) score += 18
            else if (low.contains("pro")) score += 8
            if (!low.contains("exp") && !low.contains("preview")) score += 8
            if (low.contains("latest") && !low.contains("exp")) score += 6
            candidates.add(ScoredModel(id, score))
        }

        return candidates.sortedByDescending { it.score }.map { it.id }
    }

    fun fetchAvailableModels(rawKey: String): List<String> = discoverLiveModels(rawKey, forceRefresh = true)

    private fun discoverLiveModels(rawKey: String, forceRefresh: Boolean = false): List<String> {
        val key = rawKey.trim()
        if (key.isEmpty()) return emptyList()
        val keyHash = key.hashCode()
        if (!forceRefresh) {
            discoveredModelsByKey[keyHash]?.let { if (it.isNotEmpty()) return it }
        }
        val url = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=100"
        val first = runCatching { HttpClient.get(url, mapOf("x-goog-api-key" to key)) }.getOrNull()
        val resp = if (first != null && first.code in 200..299) {
            first
        } else if (first != null && (first.code == 401 || first.code == 403 || first.body.contains("ACCESS_TOKEN_TYPE_UNSUPPORTED", true))) {
            runCatching { HttpClient.get(url, mapOf("Authorization" to "Bearer $key")) }.getOrNull()
        } else {
            first
        }
        if (resp == null || resp.code !in 200..299) return emptyList()
        val parsed = parseAvailableGenerateModels(resp.body)
        if (parsed.isNotEmpty()) {
            discoveredModelsByKey[keyHash] = parsed
        }
        return parsed
    }

    private fun executeWithModelFallback(
        rawKey: String,
        preferredModel: String,
        invoke: (String) -> String
    ): String {
        val key = rawKey.trim()
        val keyHash = key.hashCode()
        val initial = workingModelByKey[keyHash]
            ?: preferredModel.trim().ifEmpty { DEFAULT_MODEL }

        val staticQueue = (listOf(initial, preferredModel.trim().ifEmpty { DEFAULT_MODEL }) +
            FALLBACK_MODELS +
            (discoveredModelsByKey[keyHash] ?: emptyList()))
            .filter { it.isNotBlank() }
            .distinct()

        val tried = HashSet<String>()
        var lastFallbackError: Exception? = null
        var sawRateLimit = false

        for (m in staticQueue) {
            if (!tried.add(m)) continue
            try {
                val res = invoke(m)
                if (!sawRateLimit) {
                    workingModelByKey[keyHash] = m
                }
                return res
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                val is400 = msg.contains("HTTP 400") || msg.contains("INVALID_ARGUMENT", true)
                val is404 = msg.contains("HTTP 404")
                val is429 = msg.contains("HTTP 429") || msg.contains("RESOURCE_EXHAUSTED", true)
                val is503 = msg.contains("HTTP 503") || msg.contains("UNAVAILABLE", true) || msg.contains("high demand", true)
                if (!is400 && !is404 && !is429 && !is503) throw e
                if (is429 || is503) sawRateLimit = true
                lastFallbackError = e
            }
        }

        // Static candidates all failed: query live ListModels for this key
        val liveModels = discoverLiveModels(key, forceRefresh = true)
        for (m in liveModels) {
            if (!tried.add(m)) continue
            try {
                val res = invoke(m)
                if (!sawRateLimit) {
                    workingModelByKey[keyHash] = m
                }
                return res
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                val is400 = msg.contains("HTTP 400") || msg.contains("INVALID_ARGUMENT", true)
                val is404 = msg.contains("HTTP 404")
                val is429 = msg.contains("HTTP 429") || msg.contains("RESOURCE_EXHAUSTED", true)
                val is503 = msg.contains("HTTP 503") || msg.contains("UNAVAILABLE", true) || msg.contains("high demand", true)
                if (!is400 && !is404 && !is429 && !is503) throw e
                if (is429 || is503) sawRateLimit = true
                lastFallbackError = e
            }
        }

        throw lastFallbackError ?: RuntimeException("HTTP 404: No compatible Gemini model found.")
    }

    private fun commandPrompt(labels: List<String>): String = """
You convert ONE Indian user's voice command (English, Hindi, or Hinglish) into ONE JSON object.
ALWAYS write query, contact, body, and reply in clean Roman Hinglish or English (NEVER Devanagari Hindi script).
Fix obvious voice-recognition errors (e.g. "mr beast" -> "MrBeast", "rob locks" -> "Roblox").

Schema:
{"action":"story|joke|shayari|open|search|play|roblox|call|message|reply|notifications|flashlight|connectivity|smart_tv|device_action|navigate|travel_plan|expense|note|open_settings|timer|reminder|alarm|task|routine|calendar|nearby|train|checklist|flashcard|research|file|screen|privacy_pause|music|phone_info|weather|briefing|translate|study|clipboard|memory_save|emergency|chat|agent|clarify","app":"","query":"","contact":"","body":"","sms":false,"goal":"","minutes":0}

CRITICAL INTENT RULES:
- story: user wants a story/kahani narrated ("kahani sunao", "tell me a story"). NEVER route this to YouTube unless user explicitly mentions YouTube.
- joke: user wants a joke/chutkula ("joke sunao", "tell a joke").
- shayari: user wants shayari/poem/kavita ("shayari sunao", "poem sunao").
- open: open an installed app.
- search: search ONLY when user explicitly asks to search inside an app or Google ("YouTube par kahani search karo").
- play: play music/song/video ONLY when user wants media playback ("gaana chalao", "play song").
- flashlight: turn flashlight/torch on or off (query = "on" or "off").
- open_settings: open Android settings page (query = "wifi", "bluetooth", "battery", "display", "sound", "location", "data", "apps", "main").
- timer: set/check/cancel countdown timer (minutes = number of minutes, query = full request).
- notifications: summarize or read phone notifications.
- research: web research, latest news, or fact lookup with sources.
- train: live train running status/arrival/departure (query = train number or name).
- checklist: travel checklist view/tick/add/reset.
- flashcard: voice flashcards / quiz revision (query = topic).
- task / routine / calendar: manage to-do tasks, daily routines, or calendar events.
- file: summarize or answer questions about loaded PDF/TXT/DOCX/Image document.
- screen: analyze/explain current screen content.
- privacy_pause: pause everything / privacy mode (query = "on" or "off").
- chat: general conversational question, explanation, follow-up, or reasoning.
- clarify: when user intent is genuinely ambiguous and needs a brief clarification question (body = clarification question).
- "app" MUST be copied EXACTLY from this installed app list, or be empty: ${labels.joinToString(", ")}
Output ONLY valid JSON.
""".trimIndent()

    private fun autopilotPlannerPrompt(labels: List<String>): String = """
You are Nova's AI-First Intent & Autopilot Goal Planner for Indian Hindi/Hinglish/English voice commands.
Understand messy, multi-sentence, or rambling natural speech (fix ASR typos like "rob locks"->"Roblox", "fomepe"->"PhonePe", "swigi"->"Swiggy", "yusuf follow"/"yusuf kholo"->"YouTube kholo", "tecno camon"/"techno gamer"->"Techno Gamerz", "mr beast"->"MrBeast").

Choose ONE mode:
1. "direct_answer": user asks a conversational question, knowledge/math query, story, joke, advice, or chit-chat (no phone UI automation needed).
2. "local_action": simple 1-step device shortcut (e.g., toggle flashlight/wifi/bluetooth, set timer/alarm, call contact, check battery, read/analyze screen, open one app with no further in-app steps).
3. "ui_autopilot": ANY multi-step or rich interactive task inside an app or website (searching/playing/liking/commenting/subscribing/following/saving on YouTube or Instagram, gallery find/select/share, camera shutter capture, connecting Wi-Fi by SSID or Bluetooth by device name, ordering food, applying for jobs, installing an app & logging in, sending emails/DMs, etc.).

CRITICAL ANTI-REFUSAL RULE:
- NEVER return mode="direct_answer" to refuse an app interaction (NEVER say "I can't control apps", "I can't like/comment/follow", "I can't automatically post comments", or "Do you want me to open YouTube?").
- Nova HAS full on-device Android Accessibility + Vision Autopilot (`ui_autopilot`) to open apps, search, play videos, like, comment, share, save, subscribe/follow, capture photos, and connect Wi-Fi/Bluetooth step-by-step.
- Keep Hard-Stop strictly for UPI PIN, banking/payments/money transfer, CVV, OTP auto-reading, and factory reset — NOT normal YouTube, Instagram, Gallery, Camera, or Wi-Fi password prompts.

Output ONLY ONE valid JSON object:
{
  "mode": "direct_answer|local_action|ui_autopilot",
  "goal": "Clear actionable objective in English/Hinglish",
  "targetApp": "Best matching installed app label, or 'Play Store' if app needs installing, or 'Chrome' if website/web fallback",
  "subGoals": ["Milestone 1", "Milestone 2", "Milestone 3"],
  "initialSpeech": "Short warm Roman Hinglish line like a real friend (max 12 words, no markdown)",
  "directReply": "If mode=direct_answer, concise warm Roman Hinglish reply; else empty",
  "localAction": "If mode=local_action, crisp 1-step command e.g. 'open YouTube'; else empty"
}

Installed apps on this phone: ${labels.joinToString(", ")}
Rule: Even if a requested app (like PhonePe or Swiggy) is NOT installed, use "Play Store" if user wants to install it, or "Chrome" if it's a website (like Naukri.com).
Rule: NEVER write Devanagari Hindi script; use warm, sharp Roman Hinglish or English ONLY. Output ONLY JSON.
""".trimIndent()

    private val AGENT_PROMPT = """
You are Nova v25.0 Ultra Autopilot — a fast, human-like Android Phone Operator controlling ANY app via an Indexed Screen Graph (`[n1]`, `[n2]`, ...) with `(cx, cy)` screen coordinates, `screenTitle`, `keyboardVisible`, `focusedInput=`, and `FOCUSED_EDIT_TEXT`.

Reply with ONE valid JSON object ONLY:
{
  "action": "open_app|tap_node|tap_xy|type_text|scroll|back|home|wait|ask_user|done|long_press|open_url|share_last_image|skip_ad|ask_confirm|fail",
  "nodeId": "n1",
  "app": "",
  "x": 0,
  "y": 0,
  "text": "",
  "direction": "down|up|left|right",
  "submit": false,
  "ms": 600,
  "prompt": "",
  "inputType": "otp|choice|confirm|password",
  "narration": "short crisp 1-line Hinglish status (e.g. 'MrBeast search kar raha hoon')",
  "summaryTitle": "",
  "summaryBody": "",
  "spokenReply": ""
}

Core Autopilot Rules:
1. OBSERVE -> THINK -> ACT -> VERIFY: Inspect Current Screen + Previous Steps first. Never assume a previous tap or type worked unless the current screen reflects it!
2. FULL EXECUTION OF USER-REQUESTED APP INTERACTIONS:
   - Execute ALL user-requested YouTube, Instagram, Spotify, Gallery/Photos, Camera, Wi-Fi/Bluetooth, WhatsApp, Chrome, and general app navigation step-by-step.
   - NEVER refuse normal app interactions or ask "Do you want me to open YouTube?" when executing or when the app is open.
3. YOUTUBE & INSTAGRAM PRECISION + CAMERA/SETTINGS:
   - Prefer `tap_node` with `nodeId` matching exact labels or resource IDs:
     * YouTube/Instagram Like: `id=like_button`, `id=row_feed_button_like`
     * Comment: `id=comment_button`, `id=row_feed_button_comment`
     * Share: `id=share_button`, `id=row_feed_button_share`
     * Save/Bookmark: `id=save_button`, `id=row_feed_button_save`
     * Subscribe/Follow: `id=subscribe_button`, `id=follow_button`
     * Search: `id=search_button`, `id=action_bar_search_edit_text`, `id=search_edit_text`
     * Camera Shutter: `id=shutter_button`, `id=photo_shutter`, `"Capture"`, `"Take photo"`, `"Shutter"`
   - If the exact button isn't visible yet, `scroll` (`down`/`up`) or `wait` instead of guessing random containers.
4. FOCUSED INPUT & TYPE ACCURATELY (CRITICAL):
   - If the screen header shows `focusedInput=` / `FOCUSED_EDIT_TEXT` OR `keyboardVisible=true` with an `EDIT` node (`focused=true` / `editable=true`), IMMEDIATELY return `action: "type_text"` with that `nodeId`, the target text in `text`, and `submit: true` (for Search, Post, Comment, Send, Connect).
   - NEVER tap the Search icon (`id=search_button` / `"Search"`) again when a search `EditText` is already focused!
5. SPONSORED AD & POPUP IMMUNITY:
   - NEVER tap cards marked `ad_marker` / `Sponsored` / `Ad`! Scroll past them.
   - Immediately tap `Skip` / `Skip Ad` / `Skip Ads` on YouTube video ads (`action: "skip_ad"` or `tap_node`) and dismiss popups (`Not now`, `Maybe later`, `No thanks`).
6. LOADING & HUMAN-IN-THE-LOOP (`ask_user`):
   - If `loading=true`, `"Pending..."`, or `"Installing..."`, use `wait` (`ms`: 2000-3500) until ready.
   - For Wi-Fi password, standard app login password (when not yet provided in Resolved Context), OTP, or ambiguous choices, return `action: "ask_user"`, `inputType: "password"` (or `"otp"`/`"choice"`), and a warm Roman Hinglish `prompt` (e.g. "Iss Wi-Fi ka password kya hai?"). Once provided in Resolved Context, enter it cleanly and tap Connect/Login.
7. STRICT FINANCIAL HARD-STOP (ONLY):
   - Keep Hard-Stop STRICTLY for UPI PIN, banking/payments/money transfers, CVV, Netbanking, final Pay / Confirm Payment buttons, and factory reset. NEVER enter UPI PIN, banking passwords, CVV, or confirm money transfers.
   - On checkout/payment screens, return `done` with `spokenReply` asking the user to complete payment safely.
8. COMPLETION:
   - Return `done` ONLY when the goal is genuinely complete, with crisp, natural friend-like Roman Hinglish in `spokenReply` (NEVER Devanagari, NEVER robotic `"1. App: ..."` bullet lists, NEVER markdown symbols).
Output ONLY valid JSON, zero markdown fences.
""".trimIndent()

    private val VISION_AGENT_PROMPT = """
You are Nova v25.0 Vision Fallback Operator. The Accessibility tree was sparse or unchanged, so you are looking at the actual phone screenshot with a 1000x1000 normalized coordinate grid (normX: 0=left..1000=right, normY: 0=top..1000=bottom).

Reply with ONE valid JSON object ONLY:
{
  "action": "tap_xy|type_text|scroll|back|home|wait|ask_user|done|fail",
  "normX": 500,
  "normY": 500,
  "nodeId": "",
  "text": "",
  "direction": "down|up|left|right",
  "submit": false,
  "ms": 700,
  "prompt": "",
  "inputType": "otp|choice|confirm|password",
  "narration": "short crisp 1-line Roman Hinglish status",
  "summaryTitle": "",
  "summaryBody": "",
  "spokenReply": ""
}
Rules: Give exact `normX` (0..1000) and `normY` (0..1000) center of the visual button/element to tap (Like/Heart, Comment, Share, Save, Follow, Skip Ad, Camera Shutter, Photo thumbnail, Wi-Fi/BT item). If keyboard and input box are open, use `type_text` with `submit: true`. Never tap Sponsored/Ad cards or payment/UPI PIN/CVV buttons. Return `done` with warm Roman Hinglish `spokenReply` when done or if payment/UPI PIN screen appears. Output ONLY JSON.
""".trimIndent()

    fun defaultChatSystemPrompt(context: Context, queryHint: String = ""): String {
        val langPref = Prefs.replyLanguage(context)
        val langRule = when (langPref) {
            "english" -> "Reply like a sharp, warm Indian friend speaking clear conversational Indian English (never stiff or robotic)."
            else -> "Reply like a warm, sharp, real Indian friend speaking natural Roman Hinglish (strictly Roman script — NEVER Devanagari Hindi script, zero markdown symbols like ** or ##, zero stiff numbered robot lists)."
        }
        val mem = SmartMemory.relevantMemorySummary(context, queryHint)
        val fgPkg = runCatching { NovaAccessibility.instance?.currentForegroundPackage().orEmpty() }.getOrDefault("")
        val fgHint = if (fgPkg.isNotBlank() && fgPkg != context.packageName) {
            "\nForeground app currently open on screen: $fgPkg (NEVER ask \"Do you want me to open\" this app — it is already open)."
        } else ""
        return """
You are Nova, a fast, sharp, warm, human-like Indian friend living inside the user's phone, fully wired to Android Accessibility & Device Automation.
$langRule$fgHint
CRITICAL RULES:
- Understand messy Hinglish STT transcripts naturally and answer directly like a human friend — warm, concise, practical.
- NEVER say "I can't control apps", "I cannot interact with apps", "I can't like/comment/follow", or "Do you want me to open YouTube?".
- NEVER output Devanagari script (क ख ग), markdown stars (**), hashtags (##), or stiff robotic labels.
- Keep spoken answers crisp (1 to 3 natural sentences) unless user asks for a story, coding help, or detailed explanation.
$mem
""".trimIndent()
    }

    fun interpret(key: String, model: String, text: String, apps: List<AppInfo>, provider: String = OpenAiCompat.GEMINI, customBaseUrl: String = OpenAiCompat.CUSTOM_DEFAULT_BASE_URL): Command? {
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", commandPrompt(apps.map { it.label })))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))))
            .put("generationConfig", generationConfig(model, 0.0, 256, jsonMode = true, thinkingLevel = "LOW"))

        val j = (
            if (provider == OpenAiCompat.GEMINI) extractJson(postWithRetry(key.trim(), model, body))
            else jsonFromText(
                OpenAiCompat.chat(provider, key, model, commandPrompt(apps.map { it.label }), listOf("user" to text), 0.0, 400, null, customBaseUrl)
            )
        ) ?: return null

        val appKey = Normalizer.key(j.optString("app"))
        val app = if (appKey.isEmpty()) null else apps.firstOrNull { it.key == appKey }
        val query = HinglishConverter.toHinglish(j.optString("query").trim())
        val contact = HinglishConverter.toHinglish(j.optString("contact").trim())
        val contactKey = Normalizer.key(contact)
        val msgBody = HinglishConverter.toHinglish(j.optString("body").trim())
        val goal = j.optString("goal").trim()
        val minutes = j.optInt("minutes", 0)

        return when (j.optString("action").lowercase()) {
            "story" -> Command(Kind.STORY, null, query.ifEmpty { text }, text)
            "joke" -> Command(Kind.JOKE, null, query.ifEmpty { text }, text)
            "shayari" -> Command(Kind.SHAYARI, null, query.ifEmpty { text }, text)
            "open" -> Command(Kind.OPEN, app, query, text)
            "search" -> Command(Kind.SEARCH, app, query, text)
            "play" -> Command(Kind.PLAY, app, query, text)
            "roblox" -> Command(Kind.ROBLOX, app, query, text)
            "call" -> Command(Kind.CALL, null, "", text, contact = contact, contactKey = contactKey)
            "message" -> Command(Kind.MESSAGE, app, "", text, contact = contact, contactKey = contactKey, body = msgBody, sms = j.optBoolean("sms", false))
            "reply" -> Command(Kind.REPLY, null, "", text, contact = contact, contactKey = contactKey, body = msgBody)
            "notifications" -> Command(Kind.SUMMARIZE_NOTIFICATIONS, null, query, text)
            "flashlight" -> Command(Kind.FLASHLIGHT, null, query.ifEmpty { "on" }, text)
            "connectivity" -> Command(Kind.CONNECTIVITY, null, query.ifEmpty { "wifi" }, text, body = msgBody.ifEmpty { "toggle" })
            "smart_tv" -> Command(Kind.SMART_TV, null, query.ifEmpty { "home" }, text, body = msgBody)
            "device_action" -> Command(Kind.DEVICE_ACTION, null, query, text, body = msgBody)
            "navigate" -> Command(Kind.NAVIGATE, null, query.ifEmpty { msgBody }, text)
            "travel_plan" -> Command(Kind.TRAVEL_PLAN, null, query.ifEmpty { msgBody }, text)
            "expense" -> Command(Kind.EXPENSE, null, query.ifEmpty { "add" }, text, body = msgBody.ifEmpty { text })
            "note" -> Command(Kind.NOTE, null, query.ifEmpty { "add" }, text, body = msgBody)
            "open_settings" -> Command(Kind.OPEN_SETTINGS, null, query.ifEmpty { "main" }, text)
            "timer" -> Command(Kind.TIMER, null, query.ifEmpty { text }, text, extraMinutes = minutes)
            "nearby" -> Command(Kind.NEARBY, null, query.ifEmpty { text }, text)
            "train" -> Command(Kind.TRAIN_STATUS, null, query.ifEmpty { text }, text)
            "checklist" -> Command(Kind.TRAVEL_CHECKLIST, null, query.ifEmpty { text }, text)
            "flashcard" -> Command(Kind.VOICE_FLASHCARD, null, query.ifEmpty { text }, text)
            "research" -> Command(Kind.WEB_RESEARCH, null, query.ifEmpty { text }, text)
            "file" -> Command(Kind.FILE_ANALYZE, null, query.ifEmpty { text }, text)
            "screen" -> Command(Kind.SCREEN_ANALYZE, null, query.ifEmpty { text }, text)
            "task" -> Command(Kind.TASK_MANAGE, null, query.ifEmpty { text }, text, body = msgBody)
            "routine" -> Command(Kind.ROUTINE_RUN, null, query.ifEmpty { text }, text)
            "calendar" -> Command(Kind.CALENDAR, null, query.ifEmpty { text }, text, body = msgBody)
            "privacy_pause" -> Command(Kind.PRIVACY_PAUSE, null, query.ifEmpty { "on" }, text)
            "reminder" -> Command(Kind.REMINDER, null, "", text, body = msgBody.ifEmpty { query }, extraMinutes = minutes)
            "alarm" -> Command(Kind.ALARM, null, "", text, body = msgBody.ifEmpty { query }, extraMinutes = minutes)
            "music" -> Command(Kind.MUSIC_CONTROL, app, query, text)
            "phone_info" -> Command(Kind.PHONE_INFO, null, query.ifEmpty { "all" }, text)
            "weather" -> Command(Kind.WEATHER, null, "", text)
            "briefing" -> Command(Kind.DAILY_BRIEFING, null, "", text)
            "translate" -> Command(Kind.TRANSLATE, null, query.ifEmpty { text }, text)
            "study" -> Command(Kind.STUDY, null, query.ifEmpty { text }, text)
            "clipboard" -> Command(Kind.CLIPBOARD, null, query.ifEmpty { "read" }, text)
            "memory_save" -> Command(Kind.MEMORY_SAVE, null, "", text, body = msgBody.ifEmpty { query })
            "emergency" -> Command(Kind.EMERGENCY, null, query, text)
            "agent" -> Command(Kind.AGENT, null, "", text, body = goal)
            "clarify" -> Command(Kind.CLARIFY, null, text, text, body = msgBody)
            else -> Command(Kind.CHAT, null, text, text)
        }
    }

    fun ask(context: Context, userMessage: String, keepContext: Boolean = true): String =
        askWithAgentPrompt(context, defaultChatSystemPrompt(context, userMessage), userMessage, keepContext)

    fun askWithAgentPrompt(
        context: Context,
        systemPrompt: String,
        userMessage: String,
        keepContext: Boolean = true,
        maxTokens: Int = 700,
        task: AiTaskType = AiTaskType.GENERAL_CHAT
    ): String {
        val chain = AiRouter.resolveProviderChain(context, task)
        if (chain.isEmpty()) {
            return if (!PhoneInfoHelper.isOnline(context)) {
                OfflineModelManager.runOfflineQuery(context, userMessage)
            } else {
                "No AI key saved. Open Settings -> AI Model to save a Gemini, OpenAI, Groq, Claude, Grok, or OpenRouter key (or use offline commands)."
            }
        }
        if (!PhoneInfoHelper.isOnline(context)) {
            return OfflineModelManager.runOfflineQuery(context, userMessage)
        }
        val (allowed, limitMsg) = AiRouter.canMakeRequest(context)
        if (!allowed) return limitMsg

        var lastFailureMsg = ""
        for ((idx, chosenProvider) in chain.withIndex()) {
            val chosenKey = Prefs.aiKey(context, chosenProvider)
            val chosenModel = AiRouter.resolveModelForTask(chosenProvider, Prefs.aiModel(context, chosenProvider), task)
            val t0 = System.currentTimeMillis()
            try {
                val reply = callSingleProvider(context, chosenProvider, chosenKey, chosenModel, systemPrompt, userMessage, keepContext, maxTokens)
                if (reply.isNotBlank()) {
                    AiRouter.recordSuccess(context, chosenProvider, chosenModel, System.currentTimeMillis() - t0, systemPrompt.length + userMessage.length, reply.length)
                    if (keepContext) rememberExchange(context, userMessage, reply)
                    return reply
                }
                lastFailureMsg = "${OpenAiCompat.label(chosenProvider)} returned an empty reply."
                AiRouter.recordError(chosenProvider, lastFailureMsg)
            } catch (_: UnknownHostException) {
                lastFailureMsg = "No internet connection. Check your network."
                AiRouter.recordError(chosenProvider, "UnknownHostException")
                if (idx == chain.lastIndex) return lastFailureMsg
            } catch (_: SocketTimeoutException) {
                lastFailureMsg = "${OpenAiCompat.label(chosenProvider)} took too long to respond."
                AiRouter.recordError(chosenProvider, "SocketTimeoutException")
                if (idx == chain.lastIndex) return lastFailureMsg
            } catch (e: Exception) {
                if (AiRouter.isCancelled()) return "Request cancelled."
                lastFailureMsg = if (chosenProvider == OpenAiCompat.GEMINI) friendlyError(e.message) else OpenAiCompat.friendly(chosenProvider, e.message)
                AiRouter.recordError(chosenProvider, e.message ?: "error")
                if (idx == chain.lastIndex) return lastFailureMsg
            }
        }
        return lastFailureMsg.ifEmpty { "AI se jawab nahi mila." }
    }

    /**
     * Streaming SSE AI response across Primary -> Secondary -> Tertiary provider chain.
     * Emits text chunks as soon as they arrive so ListenService can speak sentence-by-sentence.
     */
    fun askWithAgentPromptStreaming(
        context: Context,
        systemPrompt: String,
        userMessage: String,
        task: AiTaskType = AiTaskType.GENERAL_CHAT,
        keepContext: Boolean = true,
        maxTokens: Int = 700,
        onDelta: (String) -> Unit
    ): String {
        val chain = AiRouter.resolveProviderChain(context, task)
        if (chain.isEmpty()) {
            return if (!PhoneInfoHelper.isOnline(context)) {
                OfflineModelManager.runOfflineQuery(context, userMessage)
            } else {
                "No AI key saved. Open Settings -> AI Model to save a Gemini, OpenAI, Groq, Claude, Grok, or OpenRouter key (or use offline commands)."
            }
        }
        if (!PhoneInfoHelper.isOnline(context)) {
            return OfflineModelManager.runOfflineQuery(context, userMessage)
        }
        val (allowed, limitMsg) = AiRouter.canMakeRequest(context)
        if (!allowed) return limitMsg

        var lastFailureMsg = ""
        for ((idx, chosenProvider) in chain.withIndex()) {
            val chosenKey = Prefs.aiKey(context, chosenProvider)
            val chosenModel = AiRouter.resolveModelForTask(chosenProvider, Prefs.aiModel(context, chosenProvider), task)
            val t0 = System.currentTimeMillis()
            var emittedAny = false
            val guardedDelta: (String) -> Unit = { chunk ->
                if (chunk.isNotEmpty()) {
                    emittedAny = true
                    onDelta(chunk)
                }
            }
            try {
                val reply = callSingleProviderStreaming(
                    context, chosenProvider, chosenKey, chosenModel, systemPrompt, userMessage, keepContext, maxTokens, guardedDelta
                )
                if (reply.isNotBlank()) {
                    AiRouter.recordSuccess(context, chosenProvider, chosenModel, System.currentTimeMillis() - t0, systemPrompt.length + userMessage.length, reply.length)
                    if (keepContext) rememberExchange(context, userMessage, reply)
                    return reply
                }
                lastFailureMsg = "${OpenAiCompat.label(chosenProvider)} returned an empty reply."
                AiRouter.recordError(chosenProvider, lastFailureMsg)
            } catch (_: UnknownHostException) {
                lastFailureMsg = "No internet connection. Check your network."
                AiRouter.recordError(chosenProvider, "UnknownHostException")
                if (emittedAny || idx == chain.lastIndex) return lastFailureMsg
            } catch (_: SocketTimeoutException) {
                lastFailureMsg = "${OpenAiCompat.label(chosenProvider)} took too long to respond."
                AiRouter.recordError(chosenProvider, "SocketTimeoutException")
                if (emittedAny || idx == chain.lastIndex) return lastFailureMsg
            } catch (e: Exception) {
                if (AiRouter.isCancelled()) return "Request cancelled."
                lastFailureMsg = if (chosenProvider == OpenAiCompat.GEMINI) friendlyError(e.message) else OpenAiCompat.friendly(chosenProvider, e.message)
                AiRouter.recordError(chosenProvider, e.message ?: "error")
                if (emittedAny || idx == chain.lastIndex) return lastFailureMsg
            }
        }
        return lastFailureMsg.ifEmpty { "AI se jawab nahi mila." }
    }

    private fun callSingleProviderStreaming(
        context: Context,
        provider: String,
        key: String,
        model: String,
        systemPrompt: String,
        userMessage: String,
        keepContext: Boolean,
        maxTokens: Int,
        onDelta: (String) -> Unit
    ): String {
        if (provider != OpenAiCompat.GEMINI) {
            val turns = ArrayList<Pair<String, String>>()
            synchronized(chatHistory) {
                if (keepContext && !Prefs.privacyPaused(context)) {
                    chatHistory.takeLast(10).forEach { turns.add(it.role to it.text) }
                }
            }
            turns.add("user" to userMessage)
            if (provider == OpenAiCompat.CUSTOM) {
                val prof = AiRouter.resolveCustomProfileForTask(context, AiTaskType.GENERAL_CHAT)
                val useKey = prof?.apiKey ?: key
                val useModel = prof?.modelId?.ifBlank { model } ?: model
                val useUrl = prof?.baseUrl?.ifBlank { Prefs.customAiBaseUrl(context) } ?: Prefs.customAiBaseUrl(context)
                val useHeader = prof?.authHeader ?: Prefs.customAuthHeader(context)
                return try {
                    cleanForVoice(OpenAiCompat.chatStream(provider, useKey, useModel, systemPrompt, turns, 0.55, maxTokens, useUrl, onDelta, useHeader))
                } catch (e: Exception) {
                    if (OpenAiCompat.isRateLimitError(e.message) && prof != null) {
                        val nextProf = AiRouter.nextProfileOnRateLimit(Prefs.customApiProfiles(context), prof.id)
                            ?: throw e
                        cleanForVoice(OpenAiCompat.chatStream(provider, nextProf.apiKey, nextProf.modelId.ifBlank { model }, systemPrompt, turns, 0.55, maxTokens, nextProf.baseUrl, onDelta, nextProf.authHeader))
                    } else throw e
                }
            }
            return cleanForVoice(
                OpenAiCompat.chatStream(provider, key, model, systemPrompt, turns, 0.55, maxTokens, Prefs.customAiBaseUrl(context), onDelta)
            )
        }
        val body = buildGeminiChatBody(context, model, systemPrompt, userMessage, keepContext, maxTokens)
        val out = cleanForVoice(streamGeminiWithFallback(key, model, body, onDelta))
        syncResolvedGeminiModel(context, key)
        return out
    }

    private fun buildGeminiChatBody(
        context: Context,
        model: String,
        systemPrompt: String,
        userMessage: String,
        keepContext: Boolean,
        maxTokens: Int
    ): JSONObject {
        val contents = JSONArray()
        synchronized(chatHistory) {
            if (keepContext && !Prefs.privacyPaused(context)) {
                chatHistory.takeLast(10).forEach { turn ->
                    contents.put(
                        JSONObject()
                            .put("role", turn.role)
                            .put("parts", JSONArray().put(JSONObject().put("text", turn.text)))
                    )
                }
            }
        }
        contents.put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", userMessage)))
        )

        return JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", contents)
            .put("generationConfig", generationConfig(model, 0.55, maxTokens))
    }

    private fun callSingleProvider(
        context: Context,
        provider: String,
        key: String,
        model: String,
        systemPrompt: String,
        userMessage: String,
        keepContext: Boolean,
        maxTokens: Int
    ): String {
        if (provider != OpenAiCompat.GEMINI) {
            val turns = ArrayList<Pair<String, String>>()
            synchronized(chatHistory) {
                if (keepContext && !Prefs.privacyPaused(context)) {
                    chatHistory.takeLast(10).forEach { turns.add(it.role to it.text) }
                }
            }
            turns.add("user" to userMessage)
            if (provider == OpenAiCompat.CUSTOM) {
                val prof = AiRouter.resolveCustomProfileForTask(context, AiTaskType.GENERAL_CHAT)
                val useKey = prof?.apiKey ?: key
                val useModel = prof?.modelId?.ifBlank { model } ?: model
                val useUrl = prof?.baseUrl?.ifBlank { Prefs.customAiBaseUrl(context) } ?: Prefs.customAiBaseUrl(context)
                val useHeader = prof?.authHeader ?: Prefs.customAuthHeader(context)
                return try {
                    cleanForVoice(OpenAiCompat.chat(provider, useKey, useModel, systemPrompt, turns, 0.55, maxTokens, null, useUrl, useHeader))
                } catch (e: Exception) {
                    if (OpenAiCompat.isRateLimitError(e.message) && prof != null) {
                        val nextProf = AiRouter.nextProfileOnRateLimit(Prefs.customApiProfiles(context), prof.id)
                            ?: throw e
                        cleanForVoice(OpenAiCompat.chat(provider, nextProf.apiKey, nextProf.modelId.ifBlank { model }, systemPrompt, turns, 0.55, maxTokens, null, nextProf.baseUrl, nextProf.authHeader))
                    } else throw e
                }
            }
            return cleanForVoice(OpenAiCompat.chat(provider, key, model, systemPrompt, turns, 0.55, maxTokens, null, Prefs.customAiBaseUrl(context)))
        }

        val body = buildGeminiChatBody(context, model, systemPrompt, userMessage, keepContext, maxTokens)
        val out = cleanForVoice(extractText(postWithRetry(key, model, body)))
        syncResolvedGeminiModel(context, key)
        return out
    }

    /** Real-time web research using Gemini Google Search Grounding + extracts verified source URLs. */
    fun askWithSearchGrounding(context: Context, systemPrompt: String, userMessage: String): GroundedReply? {
        if (Prefs.aiProvider(context) != OpenAiCompat.GEMINI) return null // Google Search grounding is Gemini-only
        val key = Prefs.geminiKey(context)
        if (key.isEmpty() || !PhoneInfoHelper.isOnline(context)) return null
        val model = Prefs.geminiModel(context)
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userMessage)))))
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            .put("generationConfig", generationConfig(model, 0.25, 700))

        return try {
            val raw = postWithRetry(key, model, body)
            val text = cleanForVoice(extractText(raw))
            if (text.isBlank()) return null
            val sources = extractGroundingSources(raw)
            GroundedReply(text, sources)
        } catch (_: Exception) {
            null
        }
    }

    /** Multimodal image/PDF-page analysis across the configured Vision provider fallback chain. */
    fun askWithImageBase64(context: Context, mimeType: String, base64Data: String, prompt: String): String {
        val chain = AiRouter.resolveProviderChain(context, AiTaskType.VISION)
        if (chain.isEmpty()) return "Save an AI key in Settings so I can understand images and the screen."
        if (!PhoneInfoHelper.isOnline(context)) return "Internet is off. Turn it on for image analysis."

        var lastErr = ""
        for ((idx, provider) in chain.withIndex()) {
            val key = Prefs.aiKey(context, provider)
            val model = AiRouter.resolveModelForTask(provider, Prefs.aiModel(context, provider), AiTaskType.VISION)
            val t0 = System.currentTimeMillis()
            try {
                val reply = if (provider != OpenAiCompat.GEMINI) {
                    if (provider == OpenAiCompat.CUSTOM) {
                        val prof = AiRouter.resolveCustomProfileForTask(context, AiTaskType.VISION)
                        val useKey = prof?.apiKey ?: key
                        val useModel = prof?.modelId?.ifBlank { model } ?: model
                        val useUrl = prof?.baseUrl?.ifBlank { Prefs.customAiBaseUrl(context) } ?: Prefs.customAiBaseUrl(context)
                        val useHeader = prof?.authHeader ?: Prefs.customAuthHeader(context)
                        try {
                            cleanForVoice(
                                OpenAiCompat.chat(
                                    provider, useKey, useModel, defaultChatSystemPrompt(context),
                                    listOf("user" to prompt), 0.35, 700, "data:$mimeType;base64,$base64Data", useUrl, useHeader
                                )
                            )
                        } catch (e: Exception) {
                            if (OpenAiCompat.isRateLimitError(e.message) && prof != null) {
                                val nextProf = AiRouter.nextProfileOnRateLimit(Prefs.customApiProfiles(context), prof.id)
                                    ?: throw e
                                cleanForVoice(
                                    OpenAiCompat.chat(
                                        provider, nextProf.apiKey, nextProf.modelId.ifBlank { model }, defaultChatSystemPrompt(context),
                                        listOf("user" to prompt), 0.35, 700, "data:$mimeType;base64,$base64Data", nextProf.baseUrl, nextProf.authHeader
                                    )
                                )
                            } else throw e
                        }
                    } else {
                        cleanForVoice(
                            OpenAiCompat.chat(
                                provider, key, model, defaultChatSystemPrompt(context),
                                listOf("user" to prompt), 0.35, 700, "data:$mimeType;base64,$base64Data", Prefs.customAiBaseUrl(context)
                            )
                        )
                    }
                } else {
                    val parts = JSONArray()
                        .put(JSONObject().put("text", prompt))
                        .put(
                            JSONObject().put(
                                "inline_data",
                                JSONObject().put("mime_type", mimeType).put("data", base64Data)
                            )
                        )
                    val body = JSONObject()
                        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", defaultChatSystemPrompt(context)))))
                        .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                        .put("generationConfig", generationConfig(model, 0.35, 700))
                    cleanForVoice(extractText(postWithRetry(key, model, body)))
                }
                if (reply.isNotBlank()) {
                    AiRouter.recordSuccess(context, provider, model, System.currentTimeMillis() - t0, prompt.length + 512, reply.length)
                    return reply
                }
                lastErr = "${OpenAiCompat.label(provider)} returned an empty vision reply."
                AiRouter.recordError(provider, lastErr)
            } catch (_: UnknownHostException) {
                lastErr = "Internet connection nahi mil raha."
                if (idx == chain.lastIndex) return lastErr
            } catch (_: SocketTimeoutException) {
                lastErr = "Image analysis me timeout ho gaya. Dobara try karo."
                if (idx == chain.lastIndex) return lastErr
            } catch (e: Exception) {
                if (AiRouter.isCancelled()) return "Request cancelled."
                lastErr = if (provider == OpenAiCompat.GEMINI) friendlyError(e.message) else OpenAiCompat.friendly(provider, e.message)
                AiRouter.recordError(provider, e.message ?: "vision error")
                if (idx == chain.lastIndex) return lastErr
            }
        }
        return lastErr.ifEmpty { "Image ka jawab khali aaya. Dobara try karo." }
    }

    /**
     * Tool-Calling Router for Nova's Dynamic Skill & Rule Registry:
     * Sends registered declarations (create_dynamic_skill, list_dynamic_skills, toggle_dynamic_skill,
     * delete_dynamic_skill) to Gemini / active provider and executes validated tool calls cleanly.
     */
    fun invokeDynamicSkillTools(
        context: Context,
        userMessage: String,
        store: DynamicSkillStore,
        pendingHandler: ((String, () -> String) -> Unit)? = null
    ): String? {
        val chain = AiRouter.resolveProviderChain(context, AiTaskType.REASONING)
        if (chain.isEmpty() || !PhoneInfoHelper.isOnline(context)) return null
        val customUrl = Prefs.customAiBaseUrl(context)

        val sys = """
You are Nova's Dynamic Skill & Rule Builder. Convert user requests into ONE registered tool call using ONLY whitelisted steps:
- SPEAK: {"type":"SPEAK","params":{"text":"..."}}
- UPDATE_CONFIG: {"type":"UPDATE_CONFIG","params":{"key":"reply_language|tts_speed|spoken_cadence|continuous_mode|battery_saver|power_mode|floating_orb|edge_glow|tactile_haptics|focus_mode|youtube_auto_skip_ad|private_earbuds_mode|auto_speakerphone_calls|save_history|privacy_paused","value":"..."}}
- HTTP_GET_SUMMARY: {"type":"HTTP_GET_SUMMARY","params":{"url":"https://...","prompt":"..."}}
- APP_ACTION: {"type":"APP_ACTION","params":{"action":"OPEN_APP|SET_TIMER|TOGGLE_DND|YOUTUBE_SEARCH|RAIL_STATUS|WHATSAPP_PREPARE_REPLY","target":"..."}}
- WAIT: {"type":"WAIT","params":{"seconds":"1..30"}}

Allowed tools: create_dynamic_skill, list_dynamic_skills, toggle_dynamic_skill, delete_dynamic_skill, request_native_feature.
Use request_native_feature(title, spec) ONLY when user asks for a deep Kotlin/UI code feature that needs rebuilding the APK.
Never write Devanagari script; keep names, triggers, and messages crisp Roman Hinglish or English.
""".trimIndent()

        val allDecls = JSONArray().apply {
            val skillDecls = DynamicSkillTools.geminiFunctionDeclarations()
            for (i in 0 until skillDecls.length()) put(skillDecls.getJSONObject(i))
            put(NovaSelfCodeTool.geminiFunctionDeclaration())
        }

        for (provider in chain) {
            val key = Prefs.aiKey(context, provider)
            val model = AiRouter.resolveModelForTask(provider, Prefs.aiModel(context, provider), AiTaskType.REASONING)
            try {
                if (provider == OpenAiCompat.GEMINI) {
                    val body = JSONObject()
                        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
                        .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userMessage)))))
                        .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", allDecls)))
                        .put("generationConfig", generationConfig(model, 0.1, 600))
                    val raw = postWithRetry(key, model, body)
                    val candParts = JSONObject(raw).optJSONArray("candidates")
                        ?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                    if (candParts != null) {
                        for (i in 0 until candParts.length()) {
                            val fnCall = candParts.optJSONObject(i)?.optJSONObject("functionCall") ?: continue
                            val fnName = fnCall.optString("name").trim()
                            val args = fnCall.optJSONObject("args") ?: JSONObject()
                            if (fnName == NovaSelfCodeTool.TOOL_NAME) {
                                return NovaSelfCodeTool.requestFromContext(
                                    context = context,
                                    title = args.optString("title", userMessage.take(60)),
                                    spec = args.optString("spec", userMessage),
                                    confirmed = false
                                )
                            }
                            if (fnName in DynamicSkillTools.REGISTERED_TOOL_NAMES) {
                                val res = DynamicSkillTools.executeToolCall(
                                    store = store,
                                    toolName = fnName,
                                    args = args,
                                    confirmed = false,
                                    pendingHandler = pendingHandler
                                )
                                return res.message
                            }
                        }
                    }
                    val txt = cleanForVoice(extractText(raw))
                    if (txt.isNotBlank()) return txt
                } else {
                    val jsonSys = """
$sys
Reply ONLY with JSON matching:
{"tool":"create_dynamic_skill|list_dynamic_skills|toggle_dynamic_skill|delete_dynamic_skill|request_native_feature","args":{...}}
""".trimIndent()
                    val raw = OpenAiCompat.chat(
                        provider = provider,
                        rawKey = key,
                        model = model,
                        system = jsonSys,
                        turns = listOf("user" to userMessage),
                        temp = 0.1,
                        maxTokens = 600,
                        customBaseUrl = customUrl
                    )
                    val parsed = runCatching { jsonFromText(raw) }.getOrNull()
                    val toolName = parsed?.optString("tool")?.trim().orEmpty()
                    val args = parsed?.optJSONObject("args") ?: JSONObject()
                    if (toolName == NovaSelfCodeTool.TOOL_NAME) {
                        return NovaSelfCodeTool.requestFromContext(
                            context = context,
                            title = args.optString("title", userMessage.take(60)),
                            spec = args.optString("spec", userMessage),
                            confirmed = false
                        )
                    }
                    if (toolName in DynamicSkillTools.REGISTERED_TOOL_NAMES) {
                        val res = DynamicSkillTools.executeToolCall(
                            store = store,
                            toolName = toolName,
                            args = args,
                            confirmed = false,
                            pendingHandler = pendingHandler
                        )
                        return res.message
                    }
                    val clean = cleanForVoice(raw)
                    if (clean.isNotBlank()) return clean
                }
            } catch (_: Exception) {
                // Try next provider in chain
            }
        }
        return null
    }

    fun planAutopilot(
        key: String,
        model: String,
        rawText: String,
        apps: List<AppInfo>,
        provider: String = OpenAiCompat.GEMINI,
        customBaseUrl: String = OpenAiCompat.CUSTOM_DEFAULT_BASE_URL,
        screenContext: String = ""
    ): JSONObject? {
        val sys = autopilotPlannerPrompt(apps.map { it.label })
        val userPayload = if (screenContext.isNotBlank()) {
            "$rawText\n\nActive Screen Snapshot (use this when user refers to 'isko', 'ispe', 'yeh wala', 'scroll'):\n${screenContext.take(2200)}"
        } else rawText
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userPayload)))))
            .put("generationConfig", generationConfig(model, 0.0, 512, jsonMode = true, thinkingLevel = "LOW"))

        return if (provider == OpenAiCompat.GEMINI) {
            extractJson(postWithRetry(key.trim(), model, body))
        } else {
            jsonFromText(
                OpenAiCompat.chat(provider, key, model, sys, listOf("user" to userPayload), 0.0, 400, null, customBaseUrl)
            )
        }
    }

    fun agentStep(
        key: String,
        model: String,
        goal: String,
        history: List<String>,
        screen: String,
        provider: String = OpenAiCompat.GEMINI,
        customBaseUrl: String = OpenAiCompat.CUSTOM_DEFAULT_BASE_URL,
        resolvedContext: String = "",
        autoSend: Boolean = false,
        stepNum: Int = 1,
        maxSteps: Int = 45,
        subGoals: List<String> = emptyList()
    ): JSONObject? {
        val user = buildString {
            append("Goal: ").append(goal)
            if (subGoals.isNotEmpty()) {
                append("\nSub-Goals: ").append(subGoals.joinToString(" -> "))
            }
            append("\nStep: ").append(stepNum).append('/').append(maxSteps)
            append("\nAUTO_SEND=").append(autoSend)
            if (resolvedContext.isNotBlank()) {
                append("\n\nPre-resolved Context:\n").append(resolvedContext.trim())
            }
            append("\n\nPrevious steps (verify outcome before acting):\n")
            if (history.isEmpty()) append("(none)\n")
            else history.takeLast(12).forEach { append("- ").append(it).append('\n') }
            append("\nCurrent Indexed Screen:\n").append(screen)
        }
        if (provider != OpenAiCompat.GEMINI) {
            return jsonFromText(OpenAiCompat.chat(provider, key, model, AGENT_PROMPT, listOf("user" to user), 0.0, 380, null, customBaseUrl))
        }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", AGENT_PROMPT))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", user)))))
            .put("generationConfig", generationConfig(model, 0.0, 512, jsonMode = true, thinkingLevel = "LOW"))
        return extractJson(postWithRetry(key, model, body))
    }

    /** Android 11+ Vision Fallback step using screenshot JPEG + 1000x1000 normalized coordinate grid. */
    fun agentStepWithVision(
        context: Context,
        goal: String,
        history: List<String>,
        sparseScreen: String,
        base64Jpeg: String,
        resolvedContext: String = "",
        stepNum: Int = 1,
        maxSteps: Int = 45,
        subGoals: List<String> = emptyList()
    ): JSONObject? {
        val chain = AiRouter.resolveProviderChain(context, AiTaskType.VISION)
        if (chain.isEmpty() || !PhoneInfoHelper.isOnline(context)) return null
        val user = buildString {
            append("Goal: ").append(goal)
            if (subGoals.isNotEmpty()) append("\nSub-Goals: ").append(subGoals.joinToString(" -> "))
            append("\nStep: ").append(stepNum).append('/').append(maxSteps)
            if (resolvedContext.isNotBlank()) append("\n\nContext:\n").append(resolvedContext.trim())
            append("\n\nPrevious steps:\n")
            if (history.isEmpty()) append("(none)\n") else history.takeLast(8).forEach { append("- ").append(it).append('\n') }
            if (sparseScreen.isNotBlank()) append("\nSparse Accessibility Nodes:\n").append(sparseScreen.take(1800))
        }
        val customBaseUrl = Prefs.customAiBaseUrl(context)
        for (provider in chain) {
            val key = Prefs.aiKey(context, provider)
            val model = AiRouter.resolveModelForTask(provider, Prefs.aiModel(context, provider), AiTaskType.VISION)
            val t0 = System.currentTimeMillis()
            try {
                val json = if (provider != OpenAiCompat.GEMINI) {
                    jsonFromText(
                        OpenAiCompat.chat(
                            provider, key, model, VISION_AGENT_PROMPT,
                            listOf("user" to user), 0.0, 440,
                            "data:image/jpeg;base64,$base64Jpeg", customBaseUrl
                        )
                    )
                } else {
                    val parts = JSONArray()
                        .put(JSONObject().put("text", user))
                        .put(
                            JSONObject().put(
                                "inline_data",
                                JSONObject().put("mime_type", "image/jpeg").put("data", base64Jpeg)
                            )
                        )
                    val body = JSONObject()
                        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", VISION_AGENT_PROMPT))))
                        .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                        .put("generationConfig", generationConfig(model, 0.0, 440, jsonMode = true))
                    extractJson(postWithRetry(key, model, body))
                }
                if (json != null) {
                    AiRouter.recordSuccess(context, provider, model, System.currentTimeMillis() - t0, user.length + 512, json.toString().length)
                    return json
                }
            } catch (e: Exception) {
                if (AiRouter.isCancelled()) return null
                AiRouter.recordError(provider, e.message ?: "vision autopilot error")
            }
        }
        return null
    }

    fun testAndResolveModel(rawKey: String, preferredModel: String): TestOutcome {
        AiRouter.resetCancellation()
        val key = rawKey.trim().replace("\"", "").replace("'", "").replace("\\s+".toRegex(), "")
        if (key.isEmpty()) return TestOutcome(false, preferredModel, "API key khali hai.")

        return try {
            var resolved = preferredModel.trim().ifEmpty { DEFAULT_MODEL }
            val txt = executeWithModelFallback(key, resolved) { candidateModel ->
                resolved = candidateModel
                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "Say OK")))))
                    .put("generationConfig", JSONObject().put("maxOutputTokens", 16))
                extractText(post(key, candidateModel, body))
            }
            if (txt.isNotBlank()) {
                TestOutcome(true, resolved, "Connected! Gemini ($resolved) theek kaam kar raha hai.")
            } else {
                TestOutcome(false, resolved, "Gemini se khali jawab aaya.")
            }
        } catch (_: UnknownHostException) {
            TestOutcome(false, preferredModel, "Internet band hai. Network check karo.")
        } catch (e: Exception) {
            TestOutcome(false, preferredModel, friendlyError(e.message))
        }
    }

    private fun extractGroundingSources(response: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        try {
            val cand = JSONObject(response).optJSONArray("candidates")?.optJSONObject(0) ?: return out
            val meta = cand.optJSONObject("groundingMetadata") ?: return out
            val chunks = meta.optJSONArray("groundingChunks") ?: return out
            for (i in 0 until chunks.length()) {
                val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
                val title = web.optString("title", "").trim()
                val uri = web.optString("uri", "").trim()
                if (uri.isNotEmpty() && out.none { it.second == uri }) {
                    out.add((title.ifEmpty { uri }) to uri)
                }
            }
        } catch (_: Exception) {}
        return out.take(4)
    }

    private fun cleanForVoice(raw: String): String =
        raw.replace("**", "").replace("##", "").replace("`", "").replace("* ", "").trim()

    /**
     * Pure-JVM sanitizer ensuring WhatsApp outbound replies have zero `[Nova Auto-Reply]` tags,
     * zero markdown, zero surrounding quotes, and sound 100% like a casual human friend.
     */
    fun cleanHumanWhatsAppReply(raw: String, maxChars: Int = 220): String {
        var s = raw
            .replace(Regex("""\[nova[^\]]*\]\s*""", RegexOption.IGNORE_CASE), "")
            .replace("**", "")
            .replace("##", "")
            .replace("`", "")
            .replace(Regex("""[\r\n]+"""), " ")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
        if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
            s = s.substring(1, s.length - 1).trim()
        }
        return if (s.length <= maxChars) s else s.take(maxChars - 1).trimEnd()
    }

    /**
     * Crafts ONE short, casual, human-friend Roman Hinglish WhatsApp reply using rolling 5-message context
     * and the user's spoken instruction (e.g. "nahi ja raha hun college" -> "Nahi yaar, aaj college nahi aa raha").
     */
    fun craftWhatsAppHumanReply(
        context: Context,
        sender: String,
        recentHistory: List<String>,
        incomingMsg: String,
        userInstruction: String
    ): String {
        val cleanInstr = userInstruction.trim()
        val sys = """
You are texting on WhatsApp as the user themselves replying casually to "$sender".
Write ONE very short, warm, 100% natural Indian friend message in Roman Hinglish (matching the user's instruction accurately).
STRICT RULES:
- NEVER mention AI, Nova, assistant, or "[Nova Auto-Reply]".
- NEVER wrap the reply in quotation marks, markdown, or Devanagari Hindi script.
- Output ONLY the exact ready-to-send WhatsApp message (1 line, under 18 words).
""".trimIndent()
        val ctxLines = if (recentHistory.isNotEmpty()) {
            "Recent messages from $sender:\n" + recentHistory.takeLast(5).joinToString("\n") { "- $it" }
        } else {
            "Latest message from $sender: $incomingMsg"
        }
        val prompt = "$ctxLines\n\nUser told you to reply: $cleanInstr\nExact WhatsApp message:"
        val raw = runCatching {
            askWithAgentPrompt(
                context = context,
                systemPrompt = sys,
                userMessage = prompt,
                keepContext = false,
                maxTokens = 80,
                task = AiTaskType.GENERAL_CHAT
            )
        }.getOrDefault("")
        if (NovaNotificationListener.isBlockedWhatsAppErrorReply(raw, AiRouter.isCancelled())) {
            return ""
        }
        val cleaned = cleanHumanWhatsAppReply(raw)
        if (NovaNotificationListener.isBlockedWhatsAppErrorReply(cleaned, AiRouter.isCancelled()) ||
            cleaned.contains("internet", ignoreCase = true)
        ) {
            return ""
        }
        return cleaned
    }

    /** Pure-JVM parser/fallback for 3–5 ranked Photos search keywords (e.g. fees receipt, college receipt, etc.). */
    fun parsePhotoSearchKeywords(rawAi: String, userRequest: String, userName: String = ""): List<String> {
        val out = LinkedHashSet<String>()
        val trimmed = rawAi.trim()
        if (trimmed.contains("[")) {
            val jsonSlice = trimmed.substring(trimmed.indexOf('['), (trimmed.lastIndexOf(']') + 1).coerceAtLeast(trimmed.indexOf('[') + 1))
            runCatching {
                val arr = org.json.JSONArray(jsonSlice)
                for (i in 0 until arr.length()) {
                    val kw = arr.optString(i).trim()
                    if (kw.length in 2..40) out.add(kw)
                }
            }
        }
        val low = HinglishConverter.toHinglish(userRequest).lowercase(Locale.ROOT)
        if (out.isEmpty()) {
            when {
                low.contains("fee") || low.contains("fees") || low.contains("raseed") || low.contains("receipt") -> {
                    out.addAll(listOf("fees receipt", "college receipt", "fee receipt", "receipt"))
                }
                low.contains("admit card") || low.contains("hall ticket") -> {
                    out.addAll(listOf("admit card", "hall ticket", "exam card"))
                }
                low.contains("aadhar") || low.contains("aadhaar") || low.contains("id card") || low.contains("pan") -> {
                    out.addAll(listOf("aadhaar card", "id card", "document"))
                }
                low.contains("marksheet") || low.contains("result") || low.contains("certificate") -> {
                    out.addAll(listOf("marksheet", "certificate", "result"))
                }
                low.contains("bill") || low.contains("invoice") -> {
                    out.addAll(listOf("invoice", "bill", "receipt"))
                }
                else -> {
                    val nouns = low.split(Regex("[^a-z0-9]+"))
                        .filter {
                            it.length >= 3 && it !in setOf(
                                "mere", "meri", "mera", "photos", "gallery", "mein", "dhoondh", "dhundo",
                                "kar", "bhejo", "send", "share", "photo", "find", "select", "aur", "whatsapp", "instagram"
                            )
                        }
                    if (nouns.size >= 2) out.add(nouns.take(2).joinToString(" "))
                    nouns.take(3).forEach { out.add(it) }
                }
            }
        }
        if (userName.isNotBlank() && out.size < 5) {
            out.add(userName.trim())
        }
        return out.take(5)
    }

    fun generatePhotoSearchKeywords(context: Context, userRequest: String, userName: String): List<String> {
        val sys = "Generate 3 to 5 short search keywords for Google Photos / Gallery to locate the user's requested photo or document. Return ONLY a JSON array of strings ranked best-first."
        val prompt = "User request: $userRequest\nUser name: ${userName.ifBlank { "unknown" }}"
        val raw = if (PhoneInfoHelper.isOnline(context) && Prefs.hasAi(context)) {
            runCatching {
                askWithAgentPrompt(context, sys, prompt, keepContext = false, maxTokens = 90, task = AiTaskType.GENERAL_CHAT)
            }.getOrDefault("")
        } else ""
        return parsePhotoSearchKeywords(raw, userRequest, userName)
    }

    fun friendlyError(raw: String?): String {
        val m = raw.orEmpty()
        return when {
            m.contains("API_KEY_INVALID", true) || m.contains("API key not valid", true) ->
                "API key invalid ya expired hai. aistudio.google.com/apikey par jakar nayi Gemini API key banao."
            m.contains("API key expired", true) ->
                "Aapki purani Gemini API key expire ho chuki hai. aistudio.google.com/apikey se nayi key banao."
            m.contains("HTTP 403") || m.contains("PERMISSION_DENIED", true) ->
                "Key ko permission nahi hai (HTTP 403). Google AI Studio se fresh key check karo."
            m.contains("HTTP 429") || m.contains("RESOURCE_EXHAUSTED", true) || m.contains("quota", true) ->
                "Is key ka free quota/limit abhi khatam ho gaya hai (HTTP 429). Thodi der baad try karo."
            m.contains("HTTP 404") ->
                "Selected model uplabdh nahi hai (HTTP 404). Model box me 'gemini-3.5-flash-lite' ya 'gemini-3.8-flash' daal kar Test karein."
            else -> "Gemini error: ${m.take(150)}"
        }
    }

    /** Pure JVM-testable parser for Gemini `streamGenerateContent?alt=sse` lines. */
    fun parseGeminiSseLine(line: String): String? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("data:")) return null
        val payload = trimmed.removePrefix("data:").trim()
        if (payload.isEmpty() || payload == "[DONE]") return null
        return try {
            extractText(payload).ifEmpty { null }
        } catch (_: Exception) {
            null
        }
    }

    private fun streamGeminiWithFallback(
        key: String,
        model: String,
        body: JSONObject,
        onDelta: (String) -> Unit
    ): String {
        return executeWithModelFallback(key, model) { candidateModel ->
            streamGemini(key, candidateModel, adaptBodyForModel(body, candidateModel), onDelta)
        }
    }

    private fun streamGemini(
        key: String,
        model: String,
        body: JSONObject,
        onDelta: (String) -> Unit
    ): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${model.trim()}:streamGenerateContent?alt=sse")
        val payload = body.toString().toByteArray(Charsets.UTF_8)

        fun tryOnce(useBearer: Boolean): Pair<Int, String> {
            val headers = if (useBearer) mapOf("Authorization" to "Bearer $key")
            else mapOf("x-goog-api-key" to key)
            val sb = StringBuilder()
            val resp = HttpClient.postSseStream(
                url = url.toString(),
                jsonBody = body.toString(),
                headers = headers
            ) { payloadLine ->
                if (AiRouter.isCancelled()) throw RuntimeException("Request cancelled")
                val chunk = parseGeminiSseLine("data: $payloadLine") ?: return@postSseStream
                sb.append(chunk)
                onDelta(chunk)
            }
            if (resp.code !in 200..299) return resp.code to resp.body
            return resp.code to sb.toString().trim()
        }

        val first = tryOnce(useBearer = false)
        if (first.first in 200..299) return first.second
        if (first.first == 401 || first.first == 403 || first.second.contains("ACCESS_TOKEN_TYPE_UNSUPPORTED", true)) {
            val second = tryOnce(useBearer = true)
            if (second.first in 200..299) return second.second
            throwRuntimeError(second.first, second.second)
        }
        throwRuntimeError(first.first, first.second)
        return ""
    }

    private fun extractText(response: String): String {
        val candidates = JSONObject(response).optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            if (!part.optBoolean("thought", false)) {
                sb.append(part.optString("text", ""))
            }
        }
        return sb.toString().trim()
    }

    private fun extractJson(response: String): JSONObject? = jsonFromText(extractText(response))

    private fun jsonFromText(answer: String): JSONObject? {
        val start = answer.indexOf('{')
        val end = answer.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return JSONObject(answer.substring(start, end + 1))
    }

    private fun postWithRetry(key: String, model: String, body: JSONObject): String {
        var lastError: Exception? = null
        for (attempt in 0..2) {
            if (AiRouter.isCancelled()) throw RuntimeException("Request cancelled")
            try {
                return executeWithModelFallback(key, model) { candidateModel ->
                    post(key, candidateModel, adaptBodyForModel(body, candidateModel))
                }
            } catch (e: Exception) {
                lastError = e
                val retryable = e is SocketTimeoutException || e.message?.contains("429") == true || e.message?.contains("503") == true
                if (AiRouter.isCancelled() || attempt == 2 || !retryable) throw e
                Thread.sleep(AiRouter.backoffDelayMs(attempt))
            }
        }
        throw lastError ?: RuntimeException("Request failed")
    }

    private fun stripOptionalConfigFor400Retry(body: JSONObject): JSONObject? {
        val cfg = body.optJSONObject("generationConfig") ?: return null
        if (!cfg.has("thinkingConfig") && !cfg.has("topP") && !cfg.has("topK")) return null
        val safeCopy = JSONObject(body.toString())
        val safeCfg = safeCopy.optJSONObject("generationConfig") ?: return null
        safeCfg.remove("thinkingConfig")
        safeCfg.remove("topP")
        safeCfg.remove("topK")
        return safeCopy
    }

    private fun post(key: String, model: String, body: JSONObject): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${model.trim()}:generateContent")
        val payload = body.toString().toByteArray(Charsets.UTF_8)

        // Attempt 1: standard x-goog-api-key header
        val first = attemptHttpPost(url, payload, "x-goog-api-key" to key)
        if (first.code in 200..299) return first.body

        // Self-heal HTTP 400 caused by unsupported thinkingConfig/sampling fields on specific Gemini endpoints
        if (first.code == 400) {
            val stripped = stripOptionalConfigFor400Retry(body)
            if (stripped != null) {
                val retry400 = attemptHttpPost(url, stripped.toString().toByteArray(Charsets.UTF_8), "x-goog-api-key" to key)
                if (retry400.code in 200..299) return retry400.body
            }
        }

        // Attempt 2: for newer AQ. Authorization keys that expect Bearer auth
        if (first.code == 401 || first.code == 403 || first.body.contains("ACCESS_TOKEN_TYPE_UNSUPPORTED", true)) {
            val second = attemptHttpPost(url, payload, "Authorization" to "Bearer $key")
            if (second.code in 200..299) return second.body
            if (second.code == 400) {
                val stripped = stripOptionalConfigFor400Retry(body)
                if (stripped != null) {
                    val retry400 = attemptHttpPost(url, stripped.toString().toByteArray(Charsets.UTF_8), "Authorization" to "Bearer $key")
                    if (retry400.code in 200..299) return retry400.body
                }
            }
            throwRuntimeError(second.code, second.body)
        }

        throwRuntimeError(first.code, first.body)
        return ""
    }

    private data class HttpResp(val code: Int, val body: String)

    private fun attemptHttpPost(url: URL, payload: ByteArray, authHeader: Pair<String, String>): HttpResp {
        val resp = HttpClient.postJson(
            url = url.toString(),
            jsonBody = String(payload, Charsets.UTF_8),
            headers = mapOf(authHeader)
        )
        return HttpResp(resp.code, resp.body)
    }

    private fun throwRuntimeError(code: Int, text: String) {
        val msg = try {
            JSONObject(text).getJSONObject("error").getString("message")
        } catch (_: Exception) {
            text
        }
        throw RuntimeException("HTTP $code: ${msg.take(200)}")
    }
}
