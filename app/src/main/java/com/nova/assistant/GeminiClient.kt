package com.nova.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * Gemini AI client for Nova v7.0.
 * - Preserves working 3.x-first fallback (`gemini-3.5-flash-lite`, `gemini-3.8-flash`, `gemini-3.6-flash`,
 *   `gemini-2.5-flash-lite`, `gemini-2.5-flash`) and dual auth (`x-goog-api-key` + `Authorization: Bearer`)
 *   for both `AQ...` and `AIza...` Google AI Studio keys.
 * - Supports Multi-Agent system prompts, Google Search Grounding with source links, and Multimodal Vision.
 */
object GeminiClient {

    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
    private val FALLBACK_MODELS = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash",
        "gemini-3.6-flash",
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash"
    )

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

    private fun generationConfig(model: String, temp: Double, maxTokens: Int, jsonMode: Boolean = false): JSONObject {
        val cfg = JSONObject()
            .put("temperature", temp)
            .put("maxOutputTokens", if (model.contains("2.5")) maxTokens else maxOf(maxTokens, 1024))
        if (jsonMode) cfg.put("responseMimeType", "application/json")
        if (model.contains("2.5")) {
            cfg.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
        }
        return cfg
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

    private val AGENT_PROMPT = """
You are Nova's Cross-App Screen Automation Agent on Android. You control the live UI carefully like a human using numbered nodes `[idx]` with `(cx,cy)` screen coordinates, text, hints, and descriptions.

Always reply with ONE valid JSON object ONLY:
{"action":"click|tap_xy|long_press|type|scroll_down|scroll_up|enter|back|home|open_app|open_url|share_last_image|wait|skip_ad|ask_confirm|done|fail","index":-1,"x":0,"y":0,"text":"","url":"","submit":false,"waitMs":1800,"bubble":"short Hinglish live step","reason":"short reason","proof":"verified visible proof on screen"}

Core Rules:
1. JUDGE OUTCOME FIRST: Inspect Current Screen + Previous Steps before acting. Never assume the previous click or type worked unless the screen reflects it!
2. AD / POPUP BYPASS: If an Ad, Interstitial, Cookie Consent, Rate/Update prompt, or "Not now / No thanks / Close / Skip Ad" popup blocks your path, immediately use `skip_ad` or click the close/skip control, then resume your goal.
3. ASYNC GENERATION & LOADING: If an app/AI tool is still generating an image, loading, or sending ("Generating...", spinner, disabled button), return `wait` (`waitMs`: 2500-3500) instead of failing prematurely.
4. PRE-RESOLVED CONTACTS & PROFILE: Use any email/phone/app names provided in Context rather than guessing. Remember Outlook/Gmail often require tapping a suggestion chip after typing an email address, and WhatsApp/Meta AI chats start from Search / New Chat / Meta AI button.
5. TYPE ACCURATELY: Put target editable element in `index` (or -1 for focused field), clean natural text in `text`. Set `submit:true` ONLY for search queries or non-final chat prompts.
6. FINAL SEND SAFETY (`AUTO_SEND` flag):
   - NEVER enter passwords, PINs, OTPs, CVVs, or interact with banking/UPI/payment/purchase/delete confirmations -> return `fail`.
   - When `AUTO_SEND=false` and all fields/recipients/attachments are verified ready, DO NOT tap the final Send/Post/Publish button yourself: return `ask_confirm` with `index` pointing to the Send button and a clear `bubble` ("Adarsh ko mail ready hai, Send kar doon?").
   - When `AUTO_SEND=true`, tap the final non-payment Send button, verify delivery on the next screen, and then return `done`.
7. AI IMAGE / CONTENT APPS (Gemini, Meta AI, WhatsApp Meta AI, ChatGPT, Grok, Canva):
   - Focus the chat/prompt field (`Ask Gemini`, `Ask Meta AI`, `Message ChatGPT`, `Ask anything`), type the exact `AUTO-GENERATED PROMPT` from Pre-resolved Context with `submit:true` (or tap Send/Arrow button immediately after typing). Submitting a generation prompt is NOT sending to a person, so do NOT ask confirmation just to generate the image!
   - Wait patiently with `wait` (`waitMs`: 3000-4000) while `"Generating"`, `"Creating"`, spinner, or loading is visible.
   - If the goal also asks to send to a contact (e.g. WhatsApp/Telegram/Instagram), save/download the generated image (`Download`/`Save`) or `long_press` it to Share/Forward, or use `share_last_image` with `text` = destination app, select recipient, and follow Rule 6 (`AUTO_SEND`) before final Send!
8. PROOF BEFORE DONE: Only return `done` when the latest screen clearly confirms completion, and fill `proof` + `bubble` in friendly Hinglish/English.
Output ONLY JSON, zero markdown fences.
""".trimIndent()

    fun defaultChatSystemPrompt(context: Context, queryHint: String = ""): String {
        val langPref = Prefs.replyLanguage(context)
        val langRule = when (langPref) {
            "english" -> "Reply in clear, warm, concise Indian English."
            "hindi" -> "Reply in natural spoken Hinglish (Roman script, easy to read and speak aloud)."
            else -> "Reply in natural, friendly Roman Hinglish (no Devanagari script, no markdown symbols like ** or ##)."
        }
        val mem = SmartMemory.relevantMemorySummary(context, queryHint)
        return """
You are Nova, an intelligent, warm personal AI voice assistant on an Android phone in India.
$langRule
Remember previous turns in this conversation so follow-up questions work seamlessly.
Keep replies concise (2 to 4 short sentences) unless the user asks for a story, detailed explanation, study notes, or step-by-step math.
Do NOT use markdown stars, hashtags, or bullet symbols because your reply is read aloud by Text-to-Speech.
$mem
""".trimIndent()
    }

    fun interpret(key: String, model: String, text: String, apps: List<AppInfo>, provider: String = OpenAiCompat.GEMINI, customBaseUrl: String = OpenAiCompat.CUSTOM_DEFAULT_BASE_URL): Command? {
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", commandPrompt(apps.map { it.label })))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))))
            .put("generationConfig", generationConfig(model, 0.0, 256, jsonMode = true))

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
            return cleanForVoice(
                OpenAiCompat.chatStream(provider, key, model, systemPrompt, turns, 0.55, maxTokens, Prefs.customAiBaseUrl(context), onDelta)
            )
        }
        val body = buildGeminiChatBody(context, model, systemPrompt, userMessage, keepContext, maxTokens)
        return cleanForVoice(streamGeminiWithFallback(key, model, body, onDelta))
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
            return cleanForVoice(OpenAiCompat.chat(provider, key, model, systemPrompt, turns, 0.55, maxTokens, null, Prefs.customAiBaseUrl(context)))
        }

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

        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", contents)
            .put("generationConfig", generationConfig(model, 0.55, maxTokens))

        return cleanForVoice(extractText(postWithRetry(key, model, body)))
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
                    cleanForVoice(
                        OpenAiCompat.chat(
                            provider, key, model, defaultChatSystemPrompt(context),
                            listOf("user" to prompt), 0.35, 700, "data:$mimeType;base64,$base64Data", Prefs.customAiBaseUrl(context)
                        )
                    )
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
        maxSteps: Int = 25
    ): JSONObject? {
        val user = buildString {
            append("Goal: ").append(goal)
            append("\nStep: ").append(stepNum).append('/').append(maxSteps)
            append("\nAUTO_SEND=").append(autoSend)
            if (resolvedContext.isNotBlank()) {
                append("\n\nPre-resolved Context:\n").append(resolvedContext.trim())
            }
            append("\n\nPrevious steps (verify outcome before acting):\n")
            if (history.isEmpty()) append("(none)\n")
            else history.takeLast(10).forEach { append("- ").append(it).append('\n') }
            append("\nCurrent screen:\n").append(screen)
        }
        if (provider != OpenAiCompat.GEMINI) {
            return jsonFromText(OpenAiCompat.chat(provider, key, model, AGENT_PROMPT, listOf("user" to user), 0.0, 440, null, customBaseUrl))
        }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", AGENT_PROMPT))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", user)))))
            .put("generationConfig", generationConfig(model, 0.0, 420, jsonMode = true))
        return extractJson(postWithRetry(key, model, body))
    }

    fun testAndResolveModel(rawKey: String, preferredModel: String): TestOutcome {
        val key = rawKey.trim().replace("\"", "").replace("'", "").replace("\\s+".toRegex(), "")
        if (key.isEmpty()) return TestOutcome(false, preferredModel, "API key khali hai.")

        val candidates = (listOf(preferredModel.trim().ifEmpty { DEFAULT_MODEL }) + FALLBACK_MODELS).distinct()
        var lastErr = ""

        for (m in candidates) {
            try {
                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "Say OK")))))
                    .put("generationConfig", generationConfig(m, 0.0, 64))
                val resp = post(key, m, body)
                val txt = extractText(resp)
                if (txt.isNotBlank()) {
                    return TestOutcome(true, m, "Connected! Gemini ($m) theek kaam kar raha hai.")
                }
            } catch (_: UnknownHostException) {
                return TestOutcome(false, preferredModel, "Internet band hai. Network check karo.")
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                lastErr = msg
                if (!msg.contains("HTTP 404")) {
                    return TestOutcome(false, preferredModel, friendlyError(msg))
                }
            }
        }
        return TestOutcome(false, preferredModel, friendlyError(lastErr))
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

    private fun friendlyError(raw: String?): String {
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
                "Selected model uplabdh nahi hai (HTTP 404). Model box me 'gemini-3.5-flash-lite' likhkar save karo."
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
        return try {
            streamGemini(key, model, body, onDelta)
        } catch (e: Exception) {
            if (e.message?.contains("HTTP 404") != true) throw e
            var found: String? = null
            for (m in FALLBACK_MODELS) {
                if (m == model.trim()) continue
                try {
                    found = streamGemini(key, m, body, onDelta)
                    break
                } catch (e2: Exception) {
                    if (e2.message?.contains("HTTP 404") != true) throw e2
                }
            }
            found ?: throw e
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
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 45000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "text/event-stream")
                if (useBearer) setRequestProperty("Authorization", "Bearer $key")
                else setRequestProperty("x-goog-api-key", key)
            }
            AiRouter.registerActiveConnection(conn)
            try {
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    return code to err
                }
                val sb = StringBuilder()
                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                    while (true) {
                        if (AiRouter.isCancelled()) throw RuntimeException("Request cancelled")
                        val line = reader.readLine() ?: break
                        val chunk = parseGeminiSseLine(line) ?: continue
                        sb.append(chunk)
                        onDelta(chunk)
                    }
                }
                return code to sb.toString().trim()
            } finally {
                AiRouter.clearActiveConnection(conn)
                conn.disconnect()
            }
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
                return try {
                    post(key, model, body)
                } catch (e: Exception) {
                    if (e.message?.contains("HTTP 404") != true) throw e
                    var found: String? = null
                    for (m in FALLBACK_MODELS) {
                        if (m == model.trim()) continue
                        try { found = post(key, m, body); break } catch (e2: Exception) {
                            if (e2.message?.contains("HTTP 404") != true) throw e2
                        }
                    }
                    found ?: throw e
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

    private fun post(key: String, model: String, body: JSONObject): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${model.trim()}:generateContent")
        val payload = body.toString().toByteArray(Charsets.UTF_8)

        // Attempt 1: standard x-goog-api-key header
        val first = attemptHttpPost(url, payload) { conn ->
            conn.setRequestProperty("x-goog-api-key", key)
        }
        if (first.code in 200..299) return first.body

        // Attempt 2: for newer AQ. Authorization keys that expect Bearer auth
        if (first.code == 401 || first.code == 403 || first.body.contains("ACCESS_TOKEN_TYPE_UNSUPPORTED", true)) {
            val second = attemptHttpPost(url, payload) { conn ->
                conn.setRequestProperty("Authorization", "Bearer $key")
            }
            if (second.code in 200..299) return second.body
            throwRuntimeError(second.code, second.body)
        }

        throwRuntimeError(first.code, first.body)
        return ""
    }

    private data class HttpResp(val code: Int, val body: String)

    private fun attemptHttpPost(url: URL, payload: ByteArray, configureAuth: (HttpURLConnection) -> Unit): HttpResp {
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10000
            readTimeout = 25000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            configureAuth(this)
        }
        AiRouter.registerActiveConnection(conn)
        try {
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return HttpResp(code, text)
        } finally {
            AiRouter.clearActiveConnection(conn)
            conn.disconnect()
        }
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
