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
    fun testGeminiDefaultModelUsesLatestHydrogenWithMultiGenerationFallbacks() {
        assertEquals("gemini-4-hydrogen", GeminiClient.DEFAULT_MODEL)
        assertTrue(GeminiClient.FALLBACK_MODELS.contains("gemini-4-hydrogen"))
        assertTrue(GeminiClient.FALLBACK_MODELS.contains("gemini-3.8-flash"))
        assertTrue(GeminiClient.FALLBACK_MODELS.contains("gemini-3.5-flash-lite"))
        assertTrue(GeminiClient.FALLBACK_MODELS.contains("gemini-2.5-flash"))
    }

    @Test
    fun testGemini4HydrogenConfigUsesThinkingLevelAndOmitsTemperature() {
        val cfg = GeminiClient.buildGenerationConfig("gemini-4-hydrogen", 0.5, 512, jsonMode = true, thinkingLevel = "HIGH")
        assertFalse(cfg.has("temperature"))
        assertEquals("HIGH", cfg.getJSONObject("thinkingConfig").getString("thinkingLevel"))
        assertTrue(cfg.getInt("maxOutputTokens") >= 2048)
        assertEquals("application/json", cfg.getString("responseMimeType"))
    }

    @Test
    fun testAiRouterUpgradesGeminiFlashLiteToHydrogenAndExposesGroqKeyUrl() {
        assertEquals(
            "gemini-4-hydrogen",
            AiRouter.resolveModelForTask(OpenAiCompat.GEMINI, "gemini-3.5-flash-lite", AiTaskType.REASONING)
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
        assertEquals(650L, VirtualCursorOverlay.AUTO_HIDE_AFTER_ACTION_MS)
    }
}
