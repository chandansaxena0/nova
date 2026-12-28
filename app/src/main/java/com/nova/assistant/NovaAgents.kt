package com.nova.assistant

import android.content.Context
import android.content.Intent

enum class AgentType(val displayName: String) {
    MAIN_ASSISTANT("Conversational & Creative Studio Agent"),
    PHONE("Phone Control Agent"),
    SCREEN_UI("Universal Screen UI Agent"),
    VISION("Camera Lens & Vision Agent"),
    RESEARCH("Live Web Research Agent"),
    STUDY("Study, Exam & Career Coach Agent"),
    TRAVEL("Smart Travel & Railways Agent"),
    FILE("Document AI & RAG Vault Agent"),
    MEMORY("Memory & Personal Life OS Agent"),
    ECOSYSTEM("Smart TV, Earbuds & Gaming Agent"),
    COMMUNICATION("Smart Communications & Safety Agent"),
    AUTOMATION("Workflow, Focus & Guardian Agent"),
    WEB("Autonomous Web Agent"),
    IMAGE("AI Image Studio Agent"),
    VIDEO("AI Video Studio Agent"),
    CODING("Coding & GitHub Agent")
}

/**
 * 12-Agent Autonomous Orchestrator for Nova v15.0 Ultra:
 * MainAssistantAgent classifies every command and delegates to the right specialized agent,
 * updating NovaState.activeAgent and supporting sentence-by-sentence voice streaming.
 */
object MainAssistantAgent {

    private val screenDeviceQueries = setOf(
        "type_text", "fill_field", "screen_search_type", "screen_copy", "screen_paste",
        "screen_select_all", "screen_elements", "next_page", "scroll_down", "scroll_up",
        "tap_text", "back", "home", "recents", "notifications", "quick_settings"
    )

    fun selectAgent(c: Command): AgentType = when (c.kind) {
        Kind.SCREEN_ANALYZE, Kind.SCREEN_TRANSLATE, Kind.SCREEN_REPLY, Kind.AGENT -> AgentType.SCREEN_UI
        Kind.DEVICE_ACTION -> if (c.query in screenDeviceQueries) AgentType.SCREEN_UI else AgentType.PHONE

        Kind.CAMERA_LENS -> AgentType.VISION

        Kind.OPEN, Kind.SEARCH, Kind.PLAY, Kind.FLASHLIGHT, Kind.OPEN_SETTINGS,
        Kind.PHONE_INFO, Kind.CLIPBOARD, Kind.CONNECTIVITY -> AgentType.PHONE

        Kind.CALL, Kind.MESSAGE, Kind.REPLY, Kind.READ_WHATSAPP, Kind.SUMMARIZE_NOTIFICATIONS,
        Kind.CALL_CONTROL, Kind.UNREAD_DIGEST, Kind.EMERGENCY, Kind.MISSED_CALL -> AgentType.COMMUNICATION

        Kind.SMART_TV, Kind.ROBLOX, Kind.MUSIC_CONTROL -> AgentType.ECOSYSTEM

        Kind.WEB_RESEARCH, Kind.DEEP_RESEARCH -> AgentType.RESEARCH

        Kind.IMAGE_GEN -> AgentType.IMAGE
        Kind.VIDEO_STUDIO -> AgentType.VIDEO
        Kind.WEB_AUTOMATE -> AgentType.WEB
        Kind.CODING -> AgentType.CODING

        Kind.STUDY, Kind.TRANSLATE, Kind.VOICE_FLASHCARD, Kind.VIVA_INTERVIEW,
        Kind.STUDY_PROGRESS, Kind.EXAM_SYLLABUS -> AgentType.STUDY

        Kind.TRAIN_STATUS, Kind.TRAVEL_CHECKLIST, Kind.NEARBY, Kind.WEATHER,
        Kind.NAVIGATE, Kind.TRAVEL_PLAN, Kind.ROUTE_NOTE -> AgentType.TRAVEL

        Kind.FILE_ANALYZE, Kind.KB_SAVE, Kind.KB_QUERY, Kind.KB_LIST,
        Kind.KB_COMPARE, Kind.KB_FLASHCARDS, Kind.DOC_GENERATE -> AgentType.FILE

        Kind.MEMORY_SAVE, Kind.MEMORY_LIST, Kind.MEMORY_SEARCH, Kind.NOTE,
        Kind.TIMER, Kind.REMINDER, Kind.ALARM, Kind.DAILY_BRIEFING,
        Kind.DATE_TIME, Kind.TASK_MANAGE, Kind.CALENDAR,
        Kind.EXPENSE, Kind.SHOPPING_LIST, Kind.HABIT_TRACKER -> AgentType.MEMORY

        Kind.MACRO_SAVE, Kind.WORKFLOW_HISTORY, Kind.ROUTINE_RUN,
        Kind.FOCUS_MODE, Kind.PRIVACY_PAUSE -> AgentType.AUTOMATION

        Kind.STORY, Kind.JOKE, Kind.SHAYARI, Kind.UTILITY, Kind.CURRENCY_CONVERT,
        Kind.OFFLINE_LLM, Kind.CHAT, Kind.CLARIFY, Kind.UNKNOWN -> AgentType.MAIN_ASSISTANT
    }

    fun dispatch(context: Context, index: AppIndex, c: Command, phoneExecutor: (Command) -> String): String {
        val agent = selectAgent(c)
        NovaState.update(activeAgent = agent.displayName)
        val reply = when (agent) {
            AgentType.MAIN_ASSISTANT -> handleMain(context, c)
            AgentType.PHONE -> PhoneAgent.handle(context, index, c, phoneExecutor)
            AgentType.SCREEN_UI -> ScreenUiAgent.handle(context, index, c, phoneExecutor)
            AgentType.VISION -> VisionAgent.handle(context, c)
            AgentType.RESEARCH -> ResearchAgent.handle(context, c)
            AgentType.STUDY -> StudyAgent.handle(context, c)
            AgentType.TRAVEL -> TravelAgent.handle(context, c)
            AgentType.FILE -> FileAgent.handle(context, c)
            AgentType.MEMORY -> MemoryLifeOsAgent.handle(context, c, phoneExecutor)
            AgentType.ECOSYSTEM -> EcosystemAgent.handle(context, index, c, phoneExecutor)
            AgentType.COMMUNICATION -> CommunicationAgent.handle(context, c, phoneExecutor)
            AgentType.AUTOMATION -> AutomationGuardianAgent.handle(context, index, c, phoneExecutor)
            AgentType.WEB -> WebAgentHandler.handle(context, c)
            AgentType.IMAGE -> ImageAgentHandler.handle(context, c)
            AgentType.VIDEO -> VideoAgentHandler.handle(context, c)
            AgentType.CODING -> CodingAgentHandler.handle(context, c)
        }
        val status = NovaOrchestrator.classifyOutcome(reply)
        NovaState.recordAgentStep(agent.displayName, c.kind.name, status.name, reply.take(140))
        return reply
    }

    /** True for conversational AI commands that benefit from immediate sentence-by-sentence streaming TTS. */
    fun supportsVoiceStreaming(context: Context, c: Command): Boolean {
        if (!PhoneInfoHelper.isOnline(context) || !Prefs.hasAi(context)) return false
        return when (c.kind) {
            Kind.CHAT, Kind.STORY, Kind.JOKE, Kind.SHAYARI, Kind.TRANSLATE -> true
            Kind.STUDY -> MathEvaluator.trySolve(c.query.ifEmpty { c.heard }) == null &&
                ExamSyllabusStore.lookupFormula(c.query.ifEmpty { c.heard }) == null
            else -> false
        }
    }

    fun dispatchStreaming(
        context: Context,
        c: Command,
        onTokenDelta: (String) -> Unit,
        onSentence: (String) -> Unit
    ): String {
        val agent = selectAgent(c)
        NovaState.update(activeAgent = agent.displayName)

        val q = c.query.ifEmpty { c.heard }
        val (sys, prompt, task, maxTok) = when (c.kind) {
            Kind.STORY -> Quad(CreativeContentHelper.storyPrompt(context), "Narrate a story for: $q", AiTaskType.GENERAL_CHAT, 700)
            Kind.JOKE -> Quad(CreativeContentHelper.jokePrompt(context), "Tell a joke for: $q", AiTaskType.GENERAL_CHAT, 300)
            Kind.SHAYARI -> Quad(CreativeContentHelper.shayariPrompt(context), "Write shayari/poem for: $q", AiTaskType.GENERAL_CHAT, 300)
            Kind.TRANSLATE -> Quad(
                "You are Nova's Study & Language Agent. Translate, rewrite, or correct grammar clearly in Hindi/Hinglish/English (no markdown).",
                q,
                AiTaskType.GENERAL_CHAT,
                500
            )
            Kind.STUDY -> Quad(
                StudyAgent.STUDY_SYSTEM_PROMPT,
                q,
                AiTaskType.REASONING,
                800
            )
            else -> Quad(
                GeminiClient.defaultChatSystemPrompt(context, q),
                q,
                AiTaskType.GENERAL_CHAT,
                700
            )
        }

        val sb = StringBuilder()
        val sentenceBuf = SentenceStreamBuffer { sentence ->
            onSentence(sentence)
        }
        val keepCtx = c.kind != Kind.TRANSLATE && !Prefs.privacyPaused(context)
        val full = GeminiClient.askWithAgentPromptStreaming(
            context = context,
            systemPrompt = sys,
            userMessage = prompt,
            task = task,
            keepContext = keepCtx,
            maxTokens = maxTok
        ) { delta ->
            sb.append(delta)
            onTokenDelta(sb.toString())
            sentenceBuf.append(delta)
        }
        val flushed = sentenceBuf.flush()
        return full.ifBlank { flushed }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun handleMain(context: Context, c: Command): String = when (c.kind) {
        Kind.STORY -> CreativeContentHelper.tellStory(context, c.query.ifEmpty { c.heard })
        Kind.JOKE -> CreativeContentHelper.tellJoke(context, c.query.ifEmpty { c.heard })
        Kind.SHAYARI -> CreativeContentHelper.tellShayari(context, c.query.ifEmpty { c.heard })
        Kind.UTILITY -> UltimatePowerHelper.handleUtility(c.query, c.body.ifEmpty { c.heard })
        Kind.CURRENCY_CONVERT -> UltimatePowerHelper.convertCurrency(context, c.query.ifEmpty { c.heard })
        Kind.OFFLINE_LLM -> OfflineModelManager.runOfflineQuery(context, c.query.ifEmpty { c.heard })
        Kind.CLARIFY -> c.body.ifBlank { "Mujhe ye command clear nahi hua. Thoda aur detail me bolo." }
        Kind.CHAT -> GeminiClient.ask(context, c.query.ifEmpty { c.heard }, keepContext = !Prefs.privacyPaused(context))
        else -> "Mujhe ye command clear nahi hua. Bolo jaise: 'kahani sunao', 'battery kitni hai', ya '10 minute ka timer lagao'."
    }
}

object PhoneAgent {
    fun handle(context: Context, index: AppIndex, c: Command, phoneExecutor: (Command) -> String): String = when (c.kind) {
        Kind.CONNECTIVITY -> when (c.query) {
            "wifi_connect" -> ConnectivityControlHelper.connectWifi(context, c.body)
            "bluetooth_connect" -> ConnectivityControlHelper.connectBluetooth(context, c.body)
            else -> {
                val desiredOn = when (c.body) {
                    "on" -> true
                    "off" -> false
                    else -> null
                }
                ConnectivityControlHelper.toggle(context, c.query, desiredOn)
            }
        }
        Kind.DEVICE_ACTION -> UltimatePowerHelper.executeDeviceAction(context, index, c.query, c.body)
        Kind.FLASHLIGHT -> PhoneControlHelper.setFlashlight(context, c.query != "off")
        Kind.OPEN_SETTINGS -> PhoneControlHelper.openSettingsPage(context, c.query)
        else -> phoneExecutor(c)
    }
}

object ScreenUiAgent {
    fun handle(context: Context, index: AppIndex, c: Command, phoneExecutor: (Command) -> String): String = when (c.kind) {
        Kind.SCREEN_ANALYZE -> ScreenAnalyzer.analyzeCurrentScreen(context, c.query.ifEmpty { c.heard })
        Kind.SCREEN_TRANSLATE -> ScreenAnalyzer.translateCurrentScreen(context, c.query.ifEmpty { c.heard })
        Kind.SCREEN_REPLY -> ScreenAnalyzer.draftReplyForCurrentScreen(context, c.query.ifEmpty { c.heard })
        Kind.DEVICE_ACTION -> UltimatePowerHelper.executeDeviceAction(context, index, c.query, c.body)
        else -> phoneExecutor(c)
    }
}

object VisionAgent {
    fun handle(context: Context, c: Command): String {
        val i = Intent(context, CameraLensActivity::class.java).apply {
            putExtra(CameraLensActivity.EXTRA_PROMPT, c.query.ifEmpty { c.heard })
            putExtra(CameraLensActivity.EXTRA_USE_FRONT, c.body == "front")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(i) }
        return "Nova Lens khol diya hai — photo click karo, main turant explain karunga."
    }
}

object ResearchAgent {
    fun handle(context: Context, c: Command): String {
        if (c.kind == Kind.DEEP_RESEARCH) {
            val wantPdf = c.body == "pdf"
            val (report, doc) = WebResearchHelper.deepResearchReport(context, c.query.ifEmpty { c.heard }, createPdf = wantPdf)
            return if (doc != null) {
                "Deep Research PDF Report saved: ${doc.file.name} (${(doc.bytesCount / 1024).coerceAtLeast(1)} KB).\n\n$report"
            } else report
        }
        return WebResearchHelper.research(context, c.query.ifEmpty { c.heard })
    }
}

object StudyAgent {
    val STUDY_SYSTEM_PROMPT = """
You are Nova's Study & Exam Coach Agent for Indian students (supports Hindi-medium Hinglish & English-medium).
Explain concepts step by step in simple language, show math steps clearly, and give concise revision takeaways.
Do NOT use markdown stars or hashtags because replies are read aloud.
""".trimIndent()

    fun handle(context: Context, c: Command): String = when (c.kind) {
        Kind.VOICE_FLASHCARD -> VoiceFlashcardManager.startSession(context, c.query.ifEmpty { c.heard })
        Kind.VIVA_INTERVIEW -> InterviewVivaManager.startSession(context, c.query.ifEmpty { c.heard })
        Kind.STUDY_PROGRESS -> StudyProgressStore.buildProgressSummary(context)
        Kind.EXAM_SYLLABUS -> ExamSyllabusStore.handleVoice(context, c.query.ifEmpty { c.heard })
        Kind.TRANSLATE -> GeminiClient.askWithAgentPrompt(
            context,
            "You are Nova's Study & Language Agent. Translate, rewrite, or correct grammar clearly in Hindi/Hinglish/English (no markdown).",
            c.query.ifEmpty { c.heard },
            keepContext = false,
            maxTokens = 500
        )
        else -> {
            val q = c.query.ifEmpty { c.heard }
            MathEvaluator.trySolve(q)?.let { ans -> return "Iska answer hai: $ans." }
            ExamSyllabusStore.lookupFormula(q)?.let { return it }
            GeminiClient.askWithAgentPrompt(context, STUDY_SYSTEM_PROMPT, q, keepContext = !Prefs.privacyPaused(context), maxTokens = 800, task = AiTaskType.REASONING)
        }
    }
}

object TravelAgent {
    fun handle(context: Context, c: Command): String = when (c.kind) {
        Kind.TRAIN_STATUS -> RailRadarHelper.getLiveTrainStatusVoice(context, c.query.ifEmpty { c.heard })
            .also { GeminiClient.rememberExchange(context, c.heard.ifEmpty { c.query }, it) }
        Kind.TRAVEL_CHECKLIST -> RailRadarHelper.handleChecklistVoice(context, c.query.ifEmpty { c.heard })
        Kind.TRAVEL_PLAN -> NovaOrchestrator.executeTravelPlanWorkflow(context, c.query, c.heard)
        Kind.ROUTE_NOTE -> RailRadarHelper.handleRouteNoteVoice(context, c.query.ifEmpty { c.heard })
        Kind.NAVIGATE -> UltimatePowerHelper.navigateToPlace(context, c.query)
        Kind.WEATHER -> NearbyPlacesHelper.fetchWeather(context)
        Kind.NEARBY -> {
            val place = NearbyPlacesHelper.detectPlaceType(c.query.ifEmpty { c.heard })
                ?: NearbyPlacesHelper.PlaceType("Petrol Pump", "\"amenity\"=\"fuel\"", "petrol pump near me")
            NearbyPlacesHelper.findNearestAndOpenMaps(context, place)
        }
        else -> "Travel request samajh nahi aaya."
    }
}

object FileAgent {
    fun handle(context: Context, c: Command): String = when (c.kind) {
        Kind.KB_SAVE -> KnowledgeBaseStore.saveCurrentLoadedDoc(context)
        Kind.KB_LIST -> KnowledgeBaseStore.listDocsSummary(context)
        Kind.KB_QUERY -> KnowledgeBaseStore.queryVault(context, c.query.ifEmpty { c.heard })
        Kind.KB_COMPARE -> KnowledgeBaseStore.compareVaultDocs(context, c.query.ifEmpty { c.heard })
        Kind.KB_FLASHCARDS -> KnowledgeBaseStore.generateFlashcardsFromDoc(context, c.query.ifEmpty { c.heard })
        Kind.DOC_GENERATE -> {
            val raw = c.query.ifEmpty { c.heard }
            val fmt = DocumentGenerator.detectFormat(raw)
            val title = raw.replace(Regex("(?i)\\b(create|generate|banao|export|save|pdf|docx|xlsx|pptx|markdown|txt|file|on|for|about)\\b"), " ")
                .replace(Regex("\\s+"), " ").trim().ifEmpty { "Nova Document" }
            val gen = DocumentGenerator.generateFromTopicOrBody(context, title, raw, fmt, useAiToExpand = true)
            "Generated ${gen.format.label} file '${gen.file.name}' (${(gen.bytesCount / 1024).coerceAtLeast(1)} KB). Power Hubs -> Document Generator me jakar preview ya share kar sakte ho.\n\nPreview:\n${gen.preview}"
        }
        else -> FileAssistant.answerQuestion(context, c.query.ifEmpty { c.heard })
    }
}

object MemoryLifeOsAgent {
    fun handle(context: Context, c: Command, fallbackExecutor: (Command) -> String): String = when (c.kind) {
        Kind.MEMORY_SAVE -> {
            if (c.body.isBlank()) {
                "Kya yaad rakhna hai? Bolo: yaad rakho mera favourite app Spotify hai."
            } else if (SmartMemory.isSensitive(c.body)) {
                "Security ke liye main passwords, OTP, PIN ya sensitive ID numbers bina permission ke memory me save nahi karta."
            } else {
                SmartMemory.addMemory(context, c.body)
                "Yaad rakh liya: \"${c.body}\"."
            }
        }
        Kind.NOTE -> UltimatePowerHelper.handleNotes(context, c.query, c.body)
        Kind.MEMORY_SEARCH -> {
            val hits = SmartMemory.searchMemories(context, c.query)
            if (hits.isEmpty()) "'${c.query}' se milti-julti koi memory nahi mili."
            else "Matching memories: " + hits.take(5).joinToString("; ") { "[${it.category}] ${it.text}" }
        }
        Kind.MEMORY_LIST -> {
            val list = SmartMemory.getMemories(context)
            if (list.isEmpty()) "Abhi koi saved memory nahi hai."
            else "Aapki saved memories: " + list.take(5).joinToString("; ") { it.text }
        }
        Kind.TIMER -> TimerManager.handleVoiceCommand(context, c.query.ifEmpty { c.heard }, c.extraMinutes)
        Kind.EXPENSE -> ExpenseTrackerStore.handleVoice(context, c.query, c.body.ifEmpty { c.heard })
        Kind.SHOPPING_LIST -> ProductivityStore.handleShoppingVoice(context, c.query.ifEmpty { c.heard })
        Kind.HABIT_TRACKER -> ProductivityStore.handleHabitVoice(context, c.query.ifEmpty { c.heard })
        Kind.TASK_MANAGE -> DailyPlannerStore.handleTaskVoice(context, c.query.ifEmpty { c.heard }, c.body)
        Kind.CALENDAR -> DailyPlannerStore.handleCalendarVoice(context, c.query.ifEmpty { c.heard }, c.body)
        Kind.DAILY_BRIEFING -> {
            val idx = AppIndex(context).apply { refresh() }
            val base = NearbyPlacesHelper.dailyBriefing(context, idx)
            val tasks = DailyPlannerStore.getTasks(context).count { !it.done }
            val timers = TimerManager.activeTimers(context).size
            val cal = DailyPlannerStore.upcomingCalendarSummary(context)
            val thermal = FocusGuardianHelper.checkThermalAndBatteryWarning(context)?.let { " $it" }.orEmpty()
            "$base Active timers: $timers. Pending tasks: $tasks. $cal$thermal".trim()
        }
        else -> fallbackExecutor(c)
    }
}

object EcosystemAgent {
    fun handle(context: Context, index: AppIndex, c: Command, phoneExecutor: (Command) -> String): String = when (c.kind) {
        Kind.SMART_TV -> SmartTvController.handleVoiceCommand(context, c.query, c.body)
        else -> phoneExecutor(c)
    }
}

object CommunicationAgent {
    fun handle(context: Context, c: Command, phoneExecutor: (Command) -> String): String = when (c.kind) {
        Kind.SUMMARIZE_NOTIFICATIONS -> NovaNotificationListener.summarizeAllNotifications(context)
        Kind.CALL_CONTROL -> if (c.query == "answer") CallControlHelper.answerIncomingCall(context) else CallControlHelper.rejectOrEndCall(context)
        Kind.UNREAD_DIGEST -> NovaNotificationListener.buildUnreadDigest(context)
        Kind.MISSED_CALL -> CallerAnnounceReceiver.handleMissedCallVoice(context, c.query == "callback")
        else -> phoneExecutor(c)
    }
}

object AutomationGuardianAgent {
    fun handle(context: Context, index: AppIndex, c: Command, phoneExecutor: (Command) -> String): String = when (c.kind) {
        Kind.MACRO_SAVE -> {
            if (MacroStore.save(context, c.query, c.body)) {
                "Voice shortcut save kar diya! Ab '${c.query}' bolne par '${c.body}' chalega."
            } else {
                "Shortcut save nahi hua. Bolo jaise: 'Shortcut banao: raat ka mode matlab wifi off karo aur silent mode'."
            }
        }
        Kind.WORKFLOW_HISTORY -> MacroStore.recentRunsSummary(context)
        Kind.ROUTINE_RUN -> {
            val q = c.query
            when {
                q.startsWith("dynamic_skill:") -> {
                    val skillId = q.removePrefix("dynamic_skill:")
                    val skill = DynamicSkillStore.get(context).getById(skillId)
                    if (skill != null) DynamicSkillRunner.runSkillBlocking(context, index, skill)
                    else "Custom skill '$skillId' nahi mila."
                }
                q.startsWith("dynamic_skill_manage:") -> {
                    DynamicSkillTools.handleVoiceOrChatManagement(context, c.body.ifBlank { c.heard })
                }
                q == "nova_self_update_check" -> {
                    NovaSelfUpdater.checkAndPromptForUpdate(context)
                }
                q.startsWith("nova_self_code:") -> {
                    val rawReq = c.body.ifBlank { c.heard }.trim()
                    val title = rawReq.take(60)
                    NovaSelfCodeTool.requestFromContext(context, title = title, spec = rawReq, confirmed = false)
                }
                else -> DailyPlannerStore.runRoutine(context, index, q.ifEmpty { c.heard })
            }
        }
        Kind.FOCUS_MODE -> if (c.query == "off") FocusGuardianHelper.stopFocusSession(context) else FocusGuardianHelper.startFocusSession(context, c.extraMinutes)
        else -> phoneExecutor(c)
    }
}

object WebAgentHandler {
    fun handle(context: Context, c: Command): String {
        val raw = c.query.ifEmpty { c.heard }
        val url = NovaOrchestrator.extractWebsiteTarget(raw)
        val i = Intent(context, WebAgentActivity::class.java).apply {
            if (url.isNotEmpty()) putExtra(WebAgentActivity.EXTRA_URL, url)
            putExtra(WebAgentActivity.EXTRA_GOAL, raw)
            ImageStudioManager.lastGeneratedFile?.takeIf { it.exists() }?.let {
                putExtra(WebAgentActivity.EXTRA_UPLOAD_FILE, it.absolutePath)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(i) }
        return if (url.isNotEmpty()) "Autonomous Web Agent khol diya hai ($url)."
        else "Autonomous Web Agent khol diya hai."
    }
}

object ImageAgentHandler {
    fun handle(context: Context, c: Command): String {
        val raw = c.query.ifEmpty { c.heard }
        val l = raw.lowercase()
        if (l.contains("open image studio") || l.contains("image studio kholo")) {
            runCatching {
                context.startActivity(Intent(context, ImageStudioActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return "AI Image Studio khol diya hai."
        }
        val preset = NovaOrchestrator.detectImagePreset(raw)
        val outcome = ImageStudioManager.generateImages(context, raw, preset, variations = 1)
        return if (outcome.ok && outcome.images.isNotEmpty()) {
            val f = outcome.images.first().file
            runCatching {
                context.startActivity(
                    Intent(context, ImageStudioActivity::class.java)
                        .putExtra(ImageStudioActivity.EXTRA_PROMPT, raw)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            "${outcome.message} Saved ${f.name} — Image Studio preview khol diya hai."
        } else {
            runCatching {
                context.startActivity(
                    Intent(context, ImageStudioActivity::class.java)
                        .putExtra(ImageStudioActivity.EXTRA_PROMPT, raw)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            "${outcome.message} Image Studio workspace khol diya hai."
        }
    }
}

object VideoAgentHandler {
    fun handle(context: Context, c: Command): String {
        val raw = c.query.ifEmpty { c.heard }
        val l = raw.lowercase()
        if (l.contains("script")) {
            val script = VideoStudioManager.generateVideoScript(context, raw, 30)
            if (l.contains("subtitle") || l.contains("caption") || l.contains("srt") || l.contains("vtt")) {
                val sub = VideoStudioManager.saveSubtitlesFile(context, "video_captions", script, vtt = l.contains("vtt"))
                return "Video script & ${sub.name} ready!\n\n$script"
            }
            return script
        }
        if (l.contains("subtitle") || l.contains("caption") || l.contains("srt") || l.contains("vtt")) {
            val sub = VideoStudioManager.saveSubtitlesFile(context, "captions", raw, vtt = l.contains("vtt"))
            return "Captions file saved: ${sub.name}."
        }
        runCatching {
            context.startActivity(
                Intent(context, VideoStudioActivity::class.java)
                    .putExtra(VideoStudioActivity.EXTRA_TOPIC, raw)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        return "AI Video Studio khol diya hai."
    }
}

object CodingAgentHandler {
    fun handle(context: Context, c: Command): String =
        CodingAgentHelper.handleCommand(context, c.query.ifEmpty { c.heard })
}
