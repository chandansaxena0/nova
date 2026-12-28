package com.nova.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Comprehensive v17.0 Ultra unit test suite covering:
 * - AiRouter Circuit Breaker & healthy provider prioritization
 * - GeminiClient verified model IDs & persistent chat context restoration
 * - MarkdownFormatter prose/code block segmentation & TTS speech stripping
 * - SensitiveActionGuard risk classification & blocked high-risk operations
 * - CommandIntentRegistry modular power-command routing
 * - SecureVault prefix/state checks
 * - MathEvaluator, HinglishConverter, and CommandParser edge cases
 */
class NovaV17UnitTests {

    private lateinit var index: AppIndex
    private lateinit var parser: CommandParser

    @Before
    fun setUp() {
        AiRouter.resetCircuit()
        GeminiClient.clearChatHistory()
        index = AppIndex(null)
        index.setAppsForTest(
            listOf(
                AppInfo("WhatsApp", "com.whatsapp"),
                AppInfo("YouTube", "com.google.android.youtube"),
                AppInfo("Spotify", "com.spotify.music"),
                AppInfo("Settings", "com.android.settings"),
                AppInfo("Chrome", "com.android.chrome")
            )
        )
        parser = CommandParser(index)
    }

    // --- 1. AiRouter Circuit Breaker ---

    @Test
    fun testCircuitBreakerStaysClosedBelowThreshold() {
        val t0 = 1_000_000L
        AiRouter.recordError(OpenAiCompat.GEMINI, "timeout 1", nowMs = t0)
        AiRouter.recordError(OpenAiCompat.GEMINI, "timeout 2", nowMs = t0 + 1000)
        assertFalse(AiRouter.isCircuitOpen(OpenAiCompat.GEMINI, nowMs = t0 + 2000))
    }

    @Test
    fun testCircuitBreakerOpensAtThreshold() {
        val t0 = 1_000_000L
        repeat(AiRouter.CIRCUIT_FAILURE_THRESHOLD) { i ->
            AiRouter.recordError(OpenAiCompat.GEMINI, "HTTP 503 #$i", nowMs = t0 + i * 100L)
        }
        assertTrue(AiRouter.isCircuitOpen(OpenAiCompat.GEMINI, nowMs = t0 + 1000L))
    }

    @Test
    fun testCircuitBreakerClosesAfterCooldown() {
        val t0 = 1_000_000L
        repeat(AiRouter.CIRCUIT_FAILURE_THRESHOLD) {
            AiRouter.recordError(OpenAiCompat.GROQ, "HTTP 429", nowMs = t0)
        }
        assertTrue(AiRouter.isCircuitOpen(OpenAiCompat.GROQ, nowMs = t0 + 60_000L))
        assertFalse(AiRouter.isCircuitOpen(OpenAiCompat.GROQ, nowMs = t0 + AiRouter.CIRCUIT_COOLDOWN_MS + 1L))
    }

    @Test
    fun testPrioritizeHealthyProvidersMovesTrippedToEnd() {
        val t0 = 2_000_000L
        repeat(AiRouter.CIRCUIT_FAILURE_THRESHOLD) {
            AiRouter.recordError(OpenAiCompat.GEMINI, "503", nowMs = t0)
        }
        val ordered = AiRouter.prioritizeHealthyProviders(
            listOf(OpenAiCompat.GEMINI, OpenAiCompat.GROQ, OpenAiCompat.OPENAI),
            nowMs = t0 + 5_000L
        )
        assertEquals(listOf(OpenAiCompat.GROQ, OpenAiCompat.OPENAI, OpenAiCompat.GEMINI), ordered)
    }

    @Test
    fun testResetCircuitClearsProviderState() {
        val t0 = 3_000_000L
        repeat(AiRouter.CIRCUIT_FAILURE_THRESHOLD) {
            AiRouter.recordError(OpenAiCompat.CLAUDE, "500", nowMs = t0)
        }
        assertTrue(AiRouter.isCircuitOpen(OpenAiCompat.CLAUDE, nowMs = t0 + 1000L))
        AiRouter.resetCircuit(OpenAiCompat.CLAUDE)
        assertFalse(AiRouter.isCircuitOpen(OpenAiCompat.CLAUDE, nowMs = t0 + 1000L))
    }

    @Test
    fun testPrioritizeHealthyProvidersSingleItemUnchanged() {
        val ordered = AiRouter.prioritizeHealthyProviders(listOf(OpenAiCompat.GEMINI))
        assertEquals(listOf(OpenAiCompat.GEMINI), ordered)
    }

    // --- 2. GeminiClient Models & Persistent Context Restore ---

    @Test
    fun testGeminiDefaultModelLockedTo35FlashLiteWithFastFallbackChain() {
        assertEquals("gemini-3.5-flash-lite", GeminiClient.DEFAULT_MODEL)
        assertEquals("gemini-3.5-flash-lite", GeminiClient.FAST_MODEL)
        assertEquals(
            listOf("gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-3.5-flash"),
            GeminiClient.FALLBACK_MODELS.take(3)
        )
        assertTrue(GeminiClient.FALLBACK_MODELS.contains("gemini-4-argon"))
        assertTrue(GeminiClient.FALLBACK_MODELS.contains("gemini-4-hydrogen"))
    }

    @Test
    fun testGemini35FlashLiteSetsZeroThinkingBudgetAndJsonMode() {
        val cfg = GeminiClient.buildGenerationConfig("gemini-3.5-flash-lite", 0.0, 512, jsonMode = true, thinkingLevel = "LOW")
        assertEquals(0, cfg.getJSONObject("thinkingConfig").getInt("thinkingBudget"))
        assertEquals("application/json", cfg.getString("responseMimeType"))
        assertEquals(512, cfg.getInt("maxOutputTokens"))
    }

    @Test
    fun testAiRouterKeepsGemini35FlashLiteAndExposesGroqKeyUrl() {
        assertEquals(
            "gemini-3.5-flash-lite",
            AiRouter.resolveModelForTask(OpenAiCompat.GEMINI, "gemini-3.5-flash-lite", AiTaskType.REASONING)
        )
        assertEquals(
            "gemini-3.5-flash-lite",
            AiRouter.resolveModelForTask(OpenAiCompat.GEMINI, "gemini-4-hydrogen", AiTaskType.GENERAL_CHAT)
        )
        assertEquals(
            "https://console.groq.com/keys",
            OpenAiCompat.apiKeyPageUrl(OpenAiCompat.GROQ)
        )
    }

    @Test
    fun testUiScreenMapperFiltersGiantUnlabeledShellAndExposesInstagramButtonId() {
        val graph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.instagram.android",
            screenTitle = "Reels",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "VIEW", bounds = ScreenRect(0, 0, 1080, 2300), clickable = true),
                RawUiNode(role = "BUTTON", viewId = "com.instagram.android:id/row_feed_button_like", bounds = ScreenRect(940, 1400, 1040, 1500), clickable = true)
            )
        )
        assertEquals(1, graph.nodes.size)
        assertTrue(graph.promptText.contains("id=row_feed_button_like"))
    }

    @Test
    fun testGeminiRestoreChatHistoryPopulatesPairs() {
        GeminiClient.restoreChatHistory(
            listOf(
                "Hello Nova" to "Namaste! Kaise madad karun?",
                "Weather kaisa hai" to "Jaipur me 24C clear sky hai."
            )
        )
        assertEquals(4, GeminiClient.chatHistorySize())
    }

    @Test
    fun testGeminiRestoreChatHistoryCapsAt14Turns() {
        val exchanges = (1..12).map { "Question $it" to "Answer $it" }
        GeminiClient.restoreChatHistory(exchanges)
        assertEquals(14, GeminiClient.chatHistorySize())
    }

    @Test
    fun testGeminiRestoreChatHistorySkipsBlankTurns() {
        GeminiClient.restoreChatHistory(listOf("" to "ignored", "valid" to "", "ok" to "reply"))
        assertEquals(2, GeminiClient.chatHistorySize())
    }

    // --- 3. MarkdownFormatter ---

    @Test
    fun testMarkdownSplitsProseAndCodeBlock() {
        val md = "Here is Kotlin:\n```kotlin\nfun hi() = println(\"Hi\")\n```\nDone!"
        val segs = MarkdownFormatter.splitSegments(md)
        assertEquals(3, segs.size)
        assertTrue(segs[0] is MarkdownFormatter.MdSegment.Prose)
        val code = segs[1] as MarkdownFormatter.MdSegment.CodeBlock
        assertEquals("kotlin", code.language)
        assertTrue(code.code.contains("fun hi()"))
        assertTrue(segs[2] is MarkdownFormatter.MdSegment.Prose)
    }

    @Test
    fun testMarkdownHandlesMultipleCodeBlocks() {
        val md = "```bash\nls -la\n```\nNext:\n```json\n{\"ok\":true}\n```"
        val segs = MarkdownFormatter.splitSegments(md)
        assertEquals(3, segs.size)
        assertEquals("bash", (segs[0] as MarkdownFormatter.MdSegment.CodeBlock).language)
        assertEquals("json", (segs[2] as MarkdownFormatter.MdSegment.CodeBlock).language)
    }

    @Test
    fun testMarkdownPlainProseSingleSegment() {
        val segs = MarkdownFormatter.splitSegments("Simple plain answer with **bold** text.")
        assertEquals(1, segs.size)
        assertTrue(segs[0] is MarkdownFormatter.MdSegment.Prose)
    }

    @Test
    fun testMarkdownEmptyInputReturnsEmptyList() {
        assertTrue(MarkdownFormatter.splitSegments("").isEmpty())
    }

    @Test
    fun testMarkdownStripForSpeechRemovesSymbols() {
        val raw = "### Title\n- **Important** `code` and *italic*\n```python\nprint(1)\n```"
        val spoken = MarkdownFormatter.stripForSpeech(raw)
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("```"))
        assertFalse(spoken.contains("###"))
        assertTrue(spoken.contains("Important"))
        assertTrue(spoken.contains("Code block in python."))
    }

    // --- 4. SensitiveActionGuard ---

    @Test
    fun testGuardBlocksOtpAndBankingKeywords() {
        val res1 = SensitiveActionGuard.evaluate("message", "Unknown", "Mera OTP 482910 hai")
        assertEquals(SensitiveActionGuard.RiskLevel.ALWAYS_BLOCKED, res1.risk)

        val res2 = SensitiveActionGuard.evaluate("chat", "", "send money 5000 via UPI PIN")
        assertEquals(SensitiveActionGuard.RiskLevel.ALWAYS_BLOCKED, res2.risk)

        val res3 = SensitiveActionGuard.evaluate("device_action", "", "factory reset phone")
        assertEquals(SensitiveActionGuard.RiskLevel.ALWAYS_BLOCKED, res3.risk)
    }

    @Test
    fun testGuardRequiresConfirmationForCallWhenEnabled() {
        val res = SensitiveActionGuard.evaluate("call", "Rahul", "", guardEnabled = true)
        assertEquals(SensitiveActionGuard.RiskLevel.CONFIRM_REQUIRED, res.risk)
        assertTrue(res.confirmationPrompt.contains("Rahul"))
    }

    @Test
    fun testGuardRequiresConfirmationForMessageWhenEnabled() {
        val res = SensitiveActionGuard.evaluate("message", "Mom", "Main pahunch gaya", guardEnabled = true)
        assertEquals(SensitiveActionGuard.RiskLevel.CONFIRM_REQUIRED, res.risk)
        assertTrue(res.confirmationPrompt.contains("Mom"))
    }

    @Test
    fun testGuardAllowsCallWhenGuardDisabled() {
        val res = SensitiveActionGuard.evaluate("call", "Rahul", "", guardEnabled = false)
        assertEquals(SensitiveActionGuard.RiskLevel.SAFE, res.risk)
    }

    @Test
    fun testGuardStillBlocksOtpEvenWhenGuardDisabled() {
        val res = SensitiveActionGuard.evaluate("message", "Stranger", "My CVV is 123", guardEnabled = false)
        assertEquals(SensitiveActionGuard.RiskLevel.ALWAYS_BLOCKED, res.risk)
    }

    @Test
    fun testGuardAllowsSafeReadOnlyActions() {
        assertEquals(SensitiveActionGuard.RiskLevel.SAFE, SensitiveActionGuard.evaluate("weather", "", "Jaipur").risk)
        assertEquals(SensitiveActionGuard.RiskLevel.SAFE, SensitiveActionGuard.evaluate("timer", "", "5 min").risk)
    }

    // --- 5. CommandIntentRegistry ---

    @Test
    fun testRegistryMatchesCircuitReset() {
        val m = CommandIntentRegistry.matchSystemIntent("reset ai circuit")
        assertNotNull(m)
        assertEquals(CommandIntentRegistry.SystemIntent.RESET_AI_CIRCUIT, m?.intent)
    }

    @Test
    fun testRegistryMatchesBatterySaverToggle() {
        assertEquals(
            CommandIntentRegistry.SystemIntent.ENABLE_BATTERY_SAVER,
            CommandIntentRegistry.matchSystemIntent("enable screen off battery saver")?.intent
        )
        assertEquals(
            CommandIntentRegistry.SystemIntent.DISABLE_BATTERY_SAVER,
            CommandIntentRegistry.matchSystemIntent("disable battery saver")?.intent
        )
    }

    @Test
    fun testRegistryMatchesActionGuardToggle() {
        assertEquals(
            CommandIntentRegistry.SystemIntent.ENABLE_ACTION_GUARD,
            CommandIntentRegistry.matchSystemIntent("enable sensitive action guard")?.intent
        )
        assertEquals(
            CommandIntentRegistry.SystemIntent.DISABLE_ACTION_GUARD,
            CommandIntentRegistry.matchSystemIntent("off action guard")?.intent
        )
    }

    @Test
    fun testRegistryMatchesAiHealthReport() {
        assertEquals(
            CommandIntentRegistry.SystemIntent.AI_HEALTH_REPORT,
            CommandIntentRegistry.matchSystemIntent("check ai health")?.intent
        )
    }

    @Test
    fun testRegistryReturnsNullForNormalChat() {
        assertNull(CommandIntentRegistry.matchSystemIntent("aaj ka mausam kaisa hai"))
    }

    // --- 6. SecureVault, ChatMessage, MathEvaluator & HinglishConverter ---

    @Test
    fun testSecureVaultPrefixDetection() {
        assertTrue(SecureVault.isEncryptedValue("enc_v1:YWJjZGVm"))
        assertFalse(SecureVault.isEncryptedValue("AIzaSyPlaintextKey"))
        assertFalse(SecureVault.isEncryptedValue(""))
        assertFalse(SecureVault.isEncryptedValue(null))
    }

    @Test
    fun testThreadMessageGeneratesUniqueMonotonicIds() {
        val m1 = ThreadMessage(isUser = true, text = "Hi")
        val m2 = ThreadMessage(isUser = false, text = "Hello")
        assertTrue(m2.id > m1.id)
    }

    @Test
    fun testMathEvaluatorComplexExpressions() {
        val r1 = MathEvaluator.trySolve("25 * 4 + 10")
        assertNotNull(r1)
        assertTrue(r1!!.contains("110"))
    }

    @Test
    fun testHinglishConverterPreservesCleanRoman() {
        val out = HinglishConverter.toHinglish("WhatsApp par Rahul ko message bhejo")
        assertTrue(out.contains("WhatsApp"))
        assertTrue(out.contains("Rahul"))
    }

    @Test
    fun testCommandParserOpenAndFlashlight() {
        val openCmd = parser.parse("YouTube kholo")
        assertEquals(Kind.OPEN, openCmd.kind)
        assertEquals("com.google.android.youtube", openCmd.app?.pkg)

        val torchCmd = parser.parse("flashlight on karo")
        assertEquals(Kind.FLASHLIGHT, torchCmd.kind)
    }

    @Test
    fun testCommandParserTimerAndWeather() {
        val timerCmd = parser.parse("5 minute ka timer lagao")
        assertEquals(Kind.TIMER, timerCmd.kind)

        val weatherCmd = parser.parse("aaj ka weather batao")
        assertEquals(Kind.WEATHER, weatherCmd.kind)
    }

    @Test
    fun testWakeStopDetectorConfirmations() {
        assertEquals(WakeStopDetector.ConfirmAnswer.YES, WakeStopDetector.parseConfirmation("haan kar do"))
        assertEquals(WakeStopDetector.ConfirmAnswer.NO, WakeStopDetector.parseConfirmation("nahi cancel karo"))
    }

    @Test
    fun testSentenceStreamBufferSplitsSentences() {
        val out = ArrayList<String>()
        val buf = SentenceStreamBuffer { out.add(it) }
        buf.append("Namaste! Main Nova hoon. ")
        buf.append("Aaj kya help karun?")
        buf.flush()
        assertTrue(out.size >= 2)
    }

    @Test
    fun testBackoffDelayCapsAt8Seconds() {
        assertEquals(8000L, AiRouter.backoffDelayMs(3))
        assertEquals(8000L, AiRouter.backoffDelayMs(10))
    }

    @Test
    fun testOpenAiCompatAllProviderBaseUrlsHttps() {
        listOf(
            OpenAiCompat.GROK,
            OpenAiCompat.OPENAI,
            OpenAiCompat.GROQ,
            OpenAiCompat.CLAUDE,
            OpenAiCompat.OPENROUTER
        ).forEach { p ->
            assertTrue(OpenAiCompat.resolveBaseUrl(p).startsWith("https://"))
        }
    }

    @Test
    fun testImageStudioPresetPromptPrefix() {
        val p = ImageStudioManager.buildPromptWithPreset("Nova AI icon", ImageStudioManager.StudioPreset.LOGO, 1)
        assertTrue(p.contains("minimalist vector brand logo"))
        assertTrue(p.contains("alternative angle"))
    }

    @Test
    fun testCommandParserPrivacyPause() {
        val cmd = parser.parse("privacy mode on karo")
        assertEquals(Kind.PRIVACY_PAUSE, cmd.kind)
    }

    @Test
    fun testSingleLineSubtitleSplitterSplitsLongParagraph() {
        val chunks = SingleLineSubtitleSplitter.splitIntoLines(
            "Aaj Jaipur me mausam bilkul saaf hai. Temperature lagbhag 23 degree rahega aur shaam ko thandi hawa chal sakti hai.",
            maxCharsPerLine = 34
        )
        assertTrue(chunks.size >= 3)
        chunks.forEach { chunk ->
            assertTrue(chunk.text.isNotBlank())
            assertTrue(chunk.text.length <= 34)
            assertFalse(chunk.text.contains("\n"))
            assertTrue(chunk.durationMs in 1500L..2400L)
        }
    }

    @Test
    fun testSingleLineSubtitleSplitterStripsMarkdownAndEmptyInput() {
        assertTrue(SingleLineSubtitleSplitter.splitIntoLines("   ").isEmpty())
        val chunks = SingleLineSubtitleSplitter.splitIntoLines("**YouTube** khol diya `#music`")
        assertEquals(1, chunks.size)
        assertFalse(chunks[0].text.contains("**"))
        assertFalse(chunks[0].text.contains("`"))
    }

    @Test
    fun testVoiceIntentRepairRepairsYusufFollowAndMrBeastToYoutubeCommentIntent() {
        val raw = "Yusuf follow Aur MrBeast ke latest video par comment karo"
        val res = VoiceIntentRepair.repair(raw, index.apps)
        assertTrue("Expected YouTube kholo in: ${res.repaired}", res.repaired.contains("YouTube kholo", ignoreCase = true))
        assertTrue("Expected MrBeast in: ${res.repaired}", res.repaired.contains("MrBeast"))
        assertTrue("Expected comment karo in: ${res.repaired}", res.repaired.contains("comment karo", ignoreCase = true))

        val parsed = parser.parse(res.repaired)
        assertTrue(NovaOrchestrator.isUnifiedAutopilotSentence(res.repaired.lowercase()))
        assertTrue(Resolver.isComplexOrAutopilotIntent(res.repaired, parsed, index.apps))

        val plan = NovaOrchestrator.buildHeuristicAutopilotPlan(res.repaired, index.apps)
        assertNotNull(plan)
        assertEquals("ui_autopilot", plan?.mode)
        assertEquals("YouTube", plan?.targetApp)
    }

    @Test
    fun testVoiceIntentRepairHandlesIndianEnglishAppAndCreatorPhonetics() {
        val apps = index.apps + AppInfo("Instagram", "com.instagram.android")
        val yt = VoiceIntentRepair.repair("u tube follow aur mister beast search karo", apps)
        assertTrue(yt.repaired.contains("YouTube kholo", ignoreCase = true))
        assertTrue(yt.repaired.contains("MrBeast"))

        val ig = VoiceIntentRepair.repair("insta gram follow aur reel like karo", apps)
        assertTrue(ig.repaired.contains("Instagram kholo", ignoreCase = true))

        val wa1 = VoiceIntentRepair.repair("whats app kholo", apps)
        assertEquals("WhatsApp kholo", wa1.repaired)

        val wa2 = VoiceIntentRepair.repair("what's up kholo", apps)
        assertEquals("WhatsApp kholo", wa2.repaired)

        val yt2 = VoiceIntentRepair.repair("you tube par mr beast video chalao", apps)
        assertTrue(yt2.repaired.contains("YouTube"))
        assertTrue(yt2.repaired.contains("MrBeast"))
    }

    @Test
    fun testResolverBlocksFalseRefusalsAndRoutesYouTubeCommentGoalToAutopilot() {
        val prompt = "Open YouTube and comment hi on MrBeast latest video"
        val parsed = parser.parse(prompt)
        assertTrue(Resolver.isUiAutopilotGoal(prompt, parsed, index.apps))
        assertTrue(
            Resolver.isRefusalOrRedundantAppOffer(
                "I can't automatically post comments on YouTube. Do you want me to open YouTube for you?",
                "com.google.android.youtube"
            )
        )
        assertFalse(
            Resolver.isRefusalOrRedundantAppOffer("Aaj Jaipur mein mausam 24 degree aur saaf hai.")
        )
        val plan = NovaOrchestrator.buildHeuristicAutopilotPlan(prompt, index.apps)
        assertNotNull(plan)
        assertEquals("ui_autopilot", plan?.mode)
        assertEquals("YouTube", plan?.targetApp)
    }

    @Test
    fun testUiScreenMapperFlagsFocusedEditTextAndLoopGuardDetectsSearchRepeat() {
        val graph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.google.android.youtube",
            screenTitle = "YouTube",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = true,
            rawNodes = listOf(
                RawUiNode(
                    role = "EDIT",
                    hint = "Search YouTube",
                    viewId = "com.google.android.youtube:id/search_edit_text",
                    bounds = ScreenRect(120, 90, 900, 180),
                    clickable = true,
                    editable = true,
                    focused = true
                ),
                RawUiNode(
                    role = "BUTTON",
                    contentDesc = "Search",
                    viewId = "com.google.android.youtube:id/search_button",
                    bounds = ScreenRect(920, 90, 1040, 180),
                    clickable = true
                )
            )
        )
        assertTrue(graph.promptText.contains("FOCUSED_EDIT_TEXT: [n1]"))
        assertTrue(graph.promptText.contains("editable=true focused=true id=search_edit_text"))

        val loopEdit = NovaAccessibility.detectRepeatedSearchLoop(
            action = "tap_node",
            targetNodeId = "n2",
            tapX = 980f,
            tapY = 135f,
            prevAction = "tap_node",
            prevNodeId = "n2",
            prevTapX = 980f,
            prevTapY = 135f,
            graph = graph
        )
        assertNotNull(loopEdit)
        assertEquals("n1", loopEdit?.id)
        assertEquals(
            "MrBeast",
            NovaAccessibility.extractSearchQueryForFocusedInput("Yusuf follow Aur MrBeast ke latest video par comment karo")
                ?.let { VoiceIntentRepair.repair(it, index.apps).repaired }
        )
        assertEquals(
            "MrBeast",
            NovaAccessibility.extractSearchQueryForFocusedInput("Open YouTube and comment hi on MrBeast latest video")
        )
    }

    @Test
    fun testSubtitleNoiseFilterAndCursorAutoHideWatchdog() {
        assertNull(SingleLineSubtitleSplitter.sanitizeSubtitleLine("Autopilot Update"))
        assertNull(SingleLineSubtitleSplitter.sanitizeSubtitleLine("Thinking..."))
        assertNull(SingleLineSubtitleSplitter.sanitizeSubtitleLine("Tap n4..."))
        assertNull(SingleLineSubtitleSplitter.sanitizeSubtitleLine("Fixed: \"yusuf\" -> \"YouTube\""))
        assertEquals(
            "MrBeast search kar raha hoon",
            SingleLineSubtitleSplitter.sanitizeSubtitleLine("Thinking: **MrBeast search kar raha hoon**")
        )
        assertEquals(500L, VirtualCursorOverlay.AUTO_HIDE_AFTER_ACTION_MS)
    }

    @Test
    fun testHttpClientTransientStreamErrorDetection() {
        assertTrue(HttpClient.isTransientStreamError(java.io.IOException("stream was reset: CANCEL")))
        assertTrue(HttpClient.isTransientStreamError(java.io.IOException("unexpected end of stream on Connection")))
        assertTrue(HttpClient.isTransientStreamError(java.io.IOException("Connection reset by peer")))
        assertFalse(HttpClient.isTransientStreamError(java.io.IOException("HTTP 401 Unauthorized")))
    }

    @Test
    fun testHinglishRepairsYusufTechnoGamerzAndMrBeast() {
        val index = AppIndex(null).apply {
            setAppsForTest(
                listOf(
                    AppInfo("YouTube", "com.google.android.youtube"),
                    AppInfo("Instagram", "com.instagram.android"),
                    AppInfo("WhatsApp", "com.whatsapp")
                )
            )
        }
        val ytRepair = VoiceIntentRepair.repair("Yusuf follow Aur MrBeast ke latest video par comment karo", index.apps)
        assertEquals("YouTube kholo Aur MrBeast ke latest video par comment karo", ytRepair.repaired)

        val technoRepair = VoiceIntentRepair.repair("YouTube par tecno camon ke video chalao", index.apps)
        assertTrue("Expected Techno Gamerz repair, got: ${technoRepair.repaired}", technoRepair.repaired.contains("Techno Gamerz"))

        val gamerRepair = VoiceIntentRepair.repair("techno gamer ka latest video chalao", index.apps)
        assertTrue("Expected Techno Gamerz repair, got: ${gamerRepair.repaired}", gamerRepair.repaired.contains("Techno Gamerz"))
    }

    @Test
    fun testYouTubeFastPathQueryExtraction() {
        assertEquals(
            "MrBeast",
            NovaAccessibility.extractYouTubeFastPathQuery("Open YouTube and comment hi on MrBeast latest video")
        )
        assertEquals(
            "Techno Gamerz",
            NovaAccessibility.extractYouTubeFastPathQuery("YouTube par Techno Gamerz chalao")
        )
        assertNull(NovaAccessibility.extractYouTubeFastPathQuery("Spotify par Arijit Singh chalao"))
    }

    @Test
    fun testUiScreenMapperFocusedInputPrioritizedSocialIdsAndScreenReadSummary() {
        val graph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.google.android.youtube",
            screenTitle = "YouTube",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = true,
            rawNodes = listOf(
                RawUiNode(role = "EDIT", hint = "Search YouTube", viewId = "com.google.android.youtube:id/search_edit_text", bounds = ScreenRect(140, 90, 900, 180), editable = true, focused = true),
                RawUiNode(role = "BUTTON", viewId = "com.google.android.youtube:id/like_button", bounds = ScreenRect(60, 900, 180, 990), clickable = true),
                RawUiNode(role = "BUTTON", viewId = "com.google.android.youtube:id/comment_button", bounds = ScreenRect(220, 900, 340, 990), clickable = true),
                RawUiNode(role = "BUTTON", viewId = "com.google.android.youtube:id/subscribe_button", bounds = ScreenRect(760, 900, 1020, 990), clickable = true),
                RawUiNode(role = "BUTTON", viewId = "com.instagram.android:id/row_feed_button_save", bounds = ScreenRect(900, 1200, 1020, 1300), clickable = true)
            )
        )
        assertTrue(graph.promptText.contains("focusedInput=\"[n1] Search YouTube\""))
        assertTrue(graph.promptText.contains("id=like_button"))
        assertTrue(graph.promptText.contains("id=comment_button"))
        assertTrue(graph.promptText.contains("id=subscribe_button"))
        assertTrue(graph.promptText.contains("id=row_feed_button_save"))
        val summary = UiScreenMapper.readVisibleScreenSummary(graph)
        assertTrue(summary.contains("YouTube"))
        assertTrue(UiScreenMapper.shouldUseVisionForScreenRead("yeh photo kya hai", graph))
        assertTrue(UiScreenMapper.shouldUseVisionForScreenRead("screen read karo", graph)) // < 6 readable text nodes -> Vision enabled
    }

    @Test
    fun testWhatsApp1To1Rolling5MessageBufferGroupBlockAndCleanReply() {
        NovaState.clearWhatsAppHistory()
        for (i in 1..7) {
            NovaState.recordWhatsAppIncoming("Rahul", "Msg $i")
        }
        val hist = NovaState.getWhatsAppHistory("rahul")
        assertEquals(listOf("Msg 3", "Msg 4", "Msg 5", "Msg 6", "Msg 7"), hist)

        assertTrue(
            NovaNotificationListener.detectWhatsAppGroupChat(
                title = "College Friends (4 messages)",
                sender = "Rahul",
                messageText = "Aaj class hai?",
                extraIsGroupConversation = true
            )
        )
        assertEquals(
            "Nahi yaar, aaj college nahi aa raha",
            GeminiClient.cleanHumanWhatsAppReply("[Nova Auto-Reply] \"Nahi yaar, aaj college nahi aa raha\"")
        )
        assertTrue(NovaNotificationListener.isWhatsAppCancelCommand("mat bhejo"))
        assertTrue(NovaNotificationListener.isWhatsAppCancelCommand("chhodo skip"))
        assertFalse(NovaNotificationListener.isWhatsAppCancelCommand("nahi ja raha hun college"))
    }

    @Test
    fun testDeviceControlScreenReadWifiBtCameraPhotoAndSmartTvCommands() {
        val index = AppIndex(null).apply {
            setAppsForTest(
                listOf(
                    AppInfo("YouTube", "com.google.android.youtube"),
                    AppInfo("Gallery", "com.vivo.gallery"),
                    AppInfo("Camera", "com.android.camera")
                )
            )
        }
        val parser = CommandParser(index)

        assertEquals(Kind.SCREEN_ANALYZE, parser.parse("screen read karo").kind)
        assertEquals(Kind.SCREEN_ANALYZE, parser.parse("read my screen").kind)
        assertEquals(Kind.SCREEN_ANALYZE, parser.parse("screen par kya likha hai").kind)
        assertEquals(Kind.SCREEN_ANALYZE, parser.parse("screen par kya hai").kind)
        assertEquals(Kind.SCREEN_ANALYZE, parser.parse("screen padho").kind)
        assertEquals(Kind.SCREEN_ANALYZE, parser.parse("yeh photo kya hai").kind)
        assertEquals(Kind.SCREEN_ANALYZE, parser.parse("screen dekho").kind)

        val wifiCmd = parser.parse("Wi-Fi Airtel_5G se connect karo")
        assertEquals(Kind.CONNECTIVITY, wifiCmd.kind)
        assertEquals("wifi_connect", wifiCmd.query)
        assertEquals("Airtel_5G", wifiCmd.body)

        val btCmd = parser.parse("mere earbuds se connect karo")
        assertEquals(Kind.CONNECTIVITY, btCmd.kind)
        assertEquals("bluetooth_connect", btCmd.query)

        assertEquals("camera_photo", parser.parse("photo khicho").query)
        assertEquals("camera_selfie", parser.parse("selfie lo").query)
        assertEquals("camera_photo", parser.parse("camera se photo click karo").query)

        val galleryShare = parser.parse("kal ki photo select karo aur Rahul ko WhatsApp par bhejo")
        assertEquals(Kind.DEVICE_ACTION, galleryShare.kind)
        assertEquals("photo_find_share", galleryShare.query)
        assertTrue(Resolver.isComplexOrAutopilotIntent("kal ki photo select karo aur Rahul ko WhatsApp par bhejo", galleryShare, index.apps))

        val tvMic = parser.parse("TV voice search kholo")
        assertEquals(Kind.SMART_TV, tvMic.kind)
        assertEquals("voice_search", tvMic.query)
        assertTrue(SmartTvController.isValidPairingCode("482910"))
        assertFalse(SmartTvController.isValidPairingCode("12345"))
    }

    @Test
    fun testBatch1WhatsAppCancelErrorBlockingAndCustomRouting() {
        val cancelSamples = listOf(
            "nahi", "no", "nope", "mat", "stop", "band", "ruk", "ruko", "chup",
            "skip", "cancel", "ignore", "chhodo", "rehne do", "baad mein",
            "mat bhejo", "mat karo", "nahi bhejna", "nahi karna", "nahi dena",
            "reply mat", "reply nahi", "band karo", "band ho ja", "stop listening"
        )
        for (phrase in cancelSamples) {
            assertTrue("Expected cancel match for: $phrase", NovaNotificationListener.isWhatsAppCancelCommand(phrase))
        }
        assertFalse(NovaNotificationListener.isWhatsAppCancelCommand("nahi ja raha hun college"))

        val blockedErrors = listOf(
            "",
            "   ",
            "Request cancelled",
            "Gemini error: HTTP 404 not found",
            "OpenRouter error: stream was reset",
            "OpenAI error: HTTP 429 rate limit",
            "Claude error: timeout",
            "Custom error: connection refused",
            "No AI key configured",
            "API key is invalid or expired"
        )
        for (err in blockedErrors) {
            assertTrue("Expected blocked error for: $err", NovaNotificationListener.isBlockedWhatsAppErrorReply(err, isCancelled = false))
        }
        assertTrue(NovaNotificationListener.isBlockedWhatsAppErrorReply("Haan aa raha hoon", isCancelled = true))
        assertFalse(NovaNotificationListener.isBlockedWhatsAppErrorReply("Haan bhai aa raha hoon 5 min mein", isCancelled = false))

        // Keyless Custom endpoint allowed in 3-tier chain
        val customChain = AiRouter.selectProviders(
            primary = OpenAiCompat.CUSTOM,
            secondary = OpenAiCompat.OPENROUTER,
            tertiary = "none",
            hasPrimaryKey = true,
            hasSecondaryKey = true,
            hasTertiaryKey = false
        )
        assertEquals(listOf(OpenAiCompat.CUSTOM, OpenAiCompat.OPENROUTER), customChain)
    }

    @Test
    fun testBatch2WorkflowsReelsGridAutoScrollAndDownloadChain() {
        val index = AppIndex(null).apply {
            setAppsForTest(
                listOf(
                    AppInfo("YouTube", "com.google.android.youtube"),
                    AppInfo("Instagram", "com.instagram.android"),
                    AppInfo("WhatsApp", "com.whatsapp"),
                    AppInfo("Chrome", "com.android.chrome")
                )
            )
        }
        val parser = CommandParser(index)

        // Voice Grid & Auto-Scroll & Reels commands
        assertEquals("voice_grid_show", parser.parse("Number grid dikhao").query)
        assertEquals("voice_grid_show", parser.parse("Voice grid on").query)
        assertEquals("voice_grid_hide", parser.parse("Number grid hatao").query)
        assertEquals("voice_grid_hide", parser.parse("Voice grid off").query)
        val tapNum = parser.parse("Number 7 dabao")
        assertEquals("voice_grid_tap", tapNum.query)
        assertEquals("7", tapNum.body)

        assertEquals("auto_scroll_start", parser.parse("Dheere scroll chalu karo").query)
        assertEquals("auto_scroll_stop", parser.parse("Scroll roko").query)

        assertEquals("reel_open", parser.parse("Reel kholo").query)
        assertEquals("reel_next", parser.parse("Agli reel").query)
        assertEquals("reel_like", parser.parse("Like karo").query)
        val reelComment = parser.parse("Is reel par comment karo Bahut badhiya video")
        assertEquals("reel_comment", reelComment.query)
        assertEquals("Bahut badhiya video", reelComment.body)

        // Multi-app YouTube -> Website -> Download -> WhatsApp Share chaining
        val chainPrompt = "Is YouTube video ko y2mate.com se download karke Rahul ko WhatsApp par bhejo"
        val spec = NovaOrchestrator.extractDownloadChainSpec(chainPrompt)
        assertNotNull(spec)
        assertEquals("https://y2mate.com", spec!!.website)
        assertEquals("WhatsApp", spec.destApp)
        assertEquals("Rahul", spec.destContact)
        val altChainSpec = NovaOrchestrator.extractDownloadChainSpec(
            "Is YouTube video ka link copy karo, y2mate.com par paste karke download karo aur WhatsApp par Priya ko bhejo"
        )
        assertEquals("WhatsApp", altChainSpec?.destApp)
        assertEquals("Priya", altChainSpec?.destContact)
        val plan = NovaOrchestrator.detectMultiStepPlan(chainPrompt, index.apps)
        assertEquals(1, plan.size)
        assertEquals("youtube_web_download_share", plan[0].action)

        // DownloadCompletionWatcher extension filter
        assertTrue(FileAssistant.DownloadCompletionWatcher.isSupportedMediaDownloadName("mrbeast_video.mp4"))
        assertTrue(FileAssistant.DownloadCompletionWatcher.isSupportedMediaDownloadName("song.mp3"))
        assertTrue(FileAssistant.DownloadCompletionWatcher.isSupportedMediaDownloadName("movie.mkv"))
        assertFalse(FileAssistant.DownloadCompletionWatcher.isSupportedMediaDownloadName("video.mp4.crdownload"))

        // YouTube URL & CAPTCHA detection
        assertTrue(NovaAccessibility.hasValidYouTubeClipboardUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertTrue(NovaAccessibility.hasValidYouTubeClipboardUrl("https://www.youtube.com/watch?v=abc123"))
        assertFalse(NovaAccessibility.hasValidYouTubeClipboardUrl("https://example.com"))
        assertTrue(NovaAccessibility.isCaptchaText("Please verify you are human - Cloudflare"))
        assertFalse(NovaAccessibility.isCaptchaText("Download MP4 720p ready"))

        // Smart Photos prompt trigger & ranked keyword generator fallback
        val receiptCmd = parser.parse("Photos me meri college fees jama karwane wali raseed dhundh kar Rahul ko bhejo")
        assertEquals(Kind.DEVICE_ACTION, receiptCmd.kind)
        assertEquals("photo_find_share", receiptCmd.query)
        val keywords = GeminiClient.parsePhotoSearchKeywords(
            rawAi = "",
            userRequest = "Mere college ki fees jama karwane wali raseed Photos mein dhoondh kar Rahul ko bhejo",
            userName = "Chandan"
        )
        assertTrue(keywords.size in 3..5)
        assertTrue(keywords.any { it.contains("fee", ignoreCase = true) })
        assertTrue(keywords.contains("Chandan"))
    }

    @Test
    fun testBatch3MultiProfileApiMacrosEarbudsPdfAndVoiceSos() {
        // 1. Custom API Profiles JSON round-trip & authHeader normalization
        val profiles = listOf(
            Prefs.CustomApiProfile("p1", "Apinex Free", "https://apinex.example/v1/", "key1", "qwen:free", "Bearer"),
            Prefs.CustomApiProfile("p2", "Ollama Local", "http://127.0.0.1:11434/v1", "", "llama3.2", "x-api-key")
        )
        val encoded = Prefs.encodeCustomProfilesJson(profiles)
        val decoded = Prefs.parseCustomProfilesJson(encoded)
        assertEquals(2, decoded.size)
        assertEquals("https://apinex.example/v1", decoded[0].baseUrl)
        assertEquals("x-api-key", decoded[1].authHeader)

        // 2. 429 Rate-Limit Failover & detection
        assertTrue(OpenAiCompat.isRateLimitError("HTTP 429: Rate limit exceeded"))
        val next = AiRouter.nextProfileOnRateLimit(decoded, "p1")
        assertNotNull(next)
        assertEquals("p2", next!!.id)
        assertEquals("p1", AiRouter.nextProfileOnRateLimit(decoded, "p2")!!.id)

        // 3. Teach-by-Voice & PDF Notice filters & Voice SOS/Earbuds commands
        assertTrue(MacroStore.isTeachCommand("Naya command sikho"))
        assertTrue(MacroStore.isTeachCommand("Teach new command"))
        assertTrue(FileAssistant.isReadableNoticeFileName("college_notice_2026.pdf"))
        assertFalse(FileAssistant.isReadableNoticeFileName("photo.jpg"))

        val index = AppIndex(null).apply { setAppsForTest(emptyList()) }
        val parser = CommandParser(index)
        assertEquals("private_earbuds_on", parser.parse("Private earbuds mode on karo").query)
        assertEquals("private_earbuds_off", parser.parse("Private earbuds mode off karo").query)
        assertEquals("read_local_pdf", parser.parse("Downloads se college notice pdf padho").query)
        assertEquals("teach_macro_start", parser.parse("Naya command sikho").query)
        val sos = parser.parse("Nova emergency SOS")
        assertEquals(Kind.EMERGENCY, sos.kind)
        assertEquals("voice_sos", sos.query)
    }

    @Test
    fun testStartupLayoutIdsFontsThemesAndViewsValid() {
        val cwd = java.io.File(System.getProperty("user.dir") ?: ".")
        val appDir = listOf(cwd, java.io.File(cwd, "app")).first {
            java.io.File(it, "src/main/AndroidManifest.xml").exists()
        }
        val resDir = java.io.File(appDir, "src/main/res")
        val mainActivityText = java.io.File(
            appDir,
            "src/main/java/com/nova/assistant/MainActivity.kt"
        ).readText()
        val activityMainFile = java.io.File(resDir, "layout/activity_main.xml")
        assertTrue(activityMainFile.exists())

        val docBuilder = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }.newDocumentBuilder()
        val xmlDoc = docBuilder.parse(activityMainFile)
        val xmlIdToTag = mutableMapOf<String, String>()
        val allNodes = xmlDoc.getElementsByTagName("*")
        for (i in 0 until allNodes.length) {
            val el = allNodes.item(i) as? org.w3c.dom.Element ?: continue
            val idAttr = el.getAttribute("android:id")
            if (idAttr.startsWith("@+id/")) {
                xmlIdToTag[idAttr.removePrefix("@+id/")] = el.tagName
            }
        }
        assertTrue("activity_main.xml should define MainActivity views", xmlIdToTag.size > 100)

        val extraLayoutIds = mutableSetOf<String>()
        java.io.File(resDir, "layout").listFiles()?.forEach { f ->
            if (f.name.endsWith(".xml") && f.name != "activity_main.xml") {
                Regex("""android:id="@\+id/([A-Za-z0-9_]+)"""").findAll(f.readText()).forEach {
                    extraLayoutIds += it.groupValues[1]
                }
            }
        }
        val missingIds = Regex("""R\.id\.([A-Za-z0-9_]+)""").findAll(mainActivityText)
            .map { it.groupValues[1] }
            .distinct()
            .filter { it !in xmlIdToTag && it !in extraLayoutIds }
            .toList()
        assertEquals("Missing R.id references in MainActivity.kt", emptyList<String>(), missingIds)

        // Ensure homeAcousticDial is AcousticDialView both in XML and Kotlin type expectations
        assertEquals("com.nova.assistant.AcousticDialView", xmlIdToTag["homeAcousticDial"])
        assertFalse(mainActivityText.contains("homeAcousticDial: ImageView"))
        assertFalse(mainActivityText.contains("findViewById<ImageView>(R.id.homeAcousticDial)"))
        assertTrue(
            "AcousticDialView must expose (Context, AttributeSet?, Int) constructor",
            AcousticDialView::class.java.constructors.any { c ->
                val p = c.parameterTypes
                p.size == 3 &&
                    p[0] == android.content.Context::class.java &&
                    p[1] == android.util.AttributeSet::class.java &&
                    p[2] == Int::class.javaPrimitiveType
            }
        )

        // Verify @font/*.xml families use distinct existing .ttf files (no duplicate-weight crash)
        val fontDir = java.io.File(resDir, "font")
        val fontXmls = fontDir.listFiles { _, name -> name.endsWith(".xml") }.orEmpty().toList()
        assertTrue("Expected font family XMLs", fontXmls.isNotEmpty())
        for (fx in fontXmls) {
            val fDoc = docBuilder.parse(fx)
            val fontNodes = fDoc.getElementsByTagName("font")
            val referencedFiles = mutableListOf<String>()
            for (i in 0 until fontNodes.length) {
                val el = fontNodes.item(i) as? org.w3c.dom.Element ?: continue
                val ref = el.getAttribute("app:font").ifBlank { el.getAttribute("android:font") }
                assertTrue("${fx.name} missing font reference", ref.startsWith("@font/"))
                val resName = ref.removePrefix("@font/")
                val ttf = java.io.File(fontDir, "$resName.ttf")
                assertTrue("${fx.name} references missing font file ${ttf.name}", ttf.exists() && ttf.length() > 1000L)
                referencedFiles += resName
            }
            assertEquals(
                "${fx.name} must not map multiple weights to the same TTF file",
                referencedFiles.size,
                referencedFiles.distinct().size
            )
        }

        // Verify light/night colors match and themes inherit Material3 DayNight NoActionBar
        fun colorNames(file: java.io.File): Set<String> =
            Regex("""<color\s+name="([^"]+)"""").findAll(file.readText()).map { it.groupValues[1] }.toSet()
        val lightColors = colorNames(java.io.File(resDir, "values/colors.xml"))
        val nightColors = colorNames(java.io.File(resDir, "values-night/colors.xml"))
        assertEquals("values/colors.xml and values-night/colors.xml keys must match", lightColors, nightColors)

        val lightThemes = java.io.File(resDir, "values/themes.xml").readText()
        val nightThemes = java.io.File(resDir, "values-night/themes.xml").readText()
        assertTrue(lightThemes.contains("Theme.Material3.DayNight.NoActionBar"))
        assertTrue(nightThemes.contains("Theme.Material3.DayNight.NoActionBar"))

        val manifest = java.io.File(appDir, "src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\".MainActivity\""))
        assertTrue(manifest.contains("android:theme=\"@style/Theme.Nova.Starting\""))
        assertTrue(manifest.contains("android:name=\".NovaApp\""))

        // Verify ListenService dynamic receivers specify RECEIVER_EXPORTED / NOT_EXPORTED for Android 14/15
        val listenText = java.io.File(appDir, "src/main/java/com/nova/assistant/ListenService.kt").readText()
        assertTrue(listenText.contains("ContextCompat.registerReceiver"))
        assertFalse(Regex("""\bregisterReceiver\s*\(\s*(batteryReceiver|hr)\b""").containsMatchIn(listenText))

        // Verify Zero-XML crash catcher & global uncaught exception handler are wired
        assertTrue(mainActivityText.contains("showStartupCrashScreen(t)"))
        assertTrue(mainActivityText.contains("StartupCrashGuard.readLastCrash"))
        val novaAppText = java.io.File(appDir, "src/main/java/com/nova/assistant/NovaApp.kt").readText()
        assertTrue(novaAppText.contains("StartupCrashGuard.installGlobalHandler"))
        val guardText = java.io.File(appDir, "src/main/java/com/nova/assistant/StartupCrashGuard.kt").readText()
        assertTrue(guardText.contains("Thread.setDefaultUncaughtExceptionHandler"))
        assertTrue(guardText.contains("last_crash.txt"))
        assertFalse(guardText.contains("LayoutInflater"))

        // Verify EVERY ScrollView / HorizontalScrollView / NestedScrollView across all layouts has exactly 1 direct child
        val scrollTags = setOf("ScrollView", "HorizontalScrollView", "androidx.core.widget.NestedScrollView")
        java.io.File(resDir, "layout").listFiles { _, name -> name.endsWith(".xml") }?.forEach { layoutFile ->
            val lDoc = docBuilder.parse(layoutFile)
            for (tag in scrollTags) {
                val nodes = lDoc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val sv = nodes.item(i)
                    var directElements = 0
                    val childNodes = sv.childNodes
                    for (j in 0 until childNodes.length) {
                        if (childNodes.item(j) is org.w3c.dom.Element) directElements++
                    }
                    assertEquals(
                        "${layoutFile.name} <$tag> must host exactly 1 direct child",
                        1,
                        directElements
                    )
                }
            }
        }
    }
}
