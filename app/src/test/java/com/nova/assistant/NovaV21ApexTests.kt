package com.nova.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM Test Suite for Nova v21.0 Apex (30 deterministic tests):
 * - Module 2: Zero-Obstruction Stealth Overlay Policy (no live bubbles, no top banners, 3dp glow, 600ms cursor fade)
 * - Module 3: Learned Playbook Cache normalization, fuzzy >= 0.82 matching, JSON roundtrip, and self-healing mismatch fallback
 * - Module 4: Neural TTS provider routing, offline/missing-key fallback, markdown speech stripping, media auto-mute
 * - Module 5: AppHealthTracker 3-failure Vision escalation + recovery reset, plus preserved v20 VAD/Repair/Safety/WhatsApp checks
 */
class NovaV21ApexTests {

    // ------------------------------------------------------------------ Module 2: Zero-Obstruction Stealth Overlay

    @Test
    fun `stealth policy disables live commentary bubbles during automation`() {
        assertFalse(StealthOverlayPolicy.shouldShowLiveBubbleCard())
    }

    @Test
    fun `stealth policy removes top status banners completely`() {
        assertFalse(StealthOverlayPolicy.shouldShowTopStatusBanner())
    }

    @Test
    fun `stealth policy enforces 3dp edge glow 600ms cursor idle fade and 28dp stop dot`() {
        assertEquals(3.0f, StealthOverlayPolicy.MAX_EDGE_GLOW_DP, 0.001f)
        assertEquals(600L, StealthOverlayPolicy.CURSOR_IDLE_FADE_MS)
        assertEquals(28, StealthOverlayPolicy.STOP_DOT_SIZE_DP)
    }

    @Test
    fun `stealth policy allows popups strictly for OTP_INPUT and PAYMENT_HARD_STOP`() {
        assertFalse(StealthOverlayPolicy.shouldShowModal(StealthOverlayPolicy.OverlayModalKind.NONE))
        assertTrue(StealthOverlayPolicy.shouldShowModal(StealthOverlayPolicy.OverlayModalKind.OTP_INPUT))
        assertTrue(StealthOverlayPolicy.shouldShowModal(StealthOverlayPolicy.OverlayModalKind.PAYMENT_HARD_STOP))
    }

    // ------------------------------------------------------------------ Module 3: Learned Playbook Cache

    @Test
    fun `playbook intent normalization strips Hinglish fillers cleanly`() {
        val k1 = PlaybookCacheStore.normalizeIntentKey("Please Nova zara Spotify open karo aur Liked Songs play kardo")
        val k2 = PlaybookCacheStore.normalizeIntentKey("Spotify open Liked Songs play")
        assertEquals(k2, k1)
    }

    @Test
    fun `playbook fuzzy matcher matches similar goals at or above 0_82`() {
        val pb = PlaybookEntry(
            id = 1L,
            intentKey = "spotify open liked songs play",
            rawGoal = "Open Spotify and play Liked Songs",
            targetPackage = "com.spotify.music",
            steps = listOf(RecordedPlaybookStep(action = "tap_node", nodeLabel = "Liked Songs")),
            successCount = 2,
            lastUsedMs = 1000L
        )
        val match = PlaybookCacheStore.findBestMatch("Please Spotify open liked songs play karo", listOf(pb))
        assertNotNull(match)
        assertTrue(match!!.similarity >= 0.82)
        assertEquals("com.spotify.music", match.entry.targetPackage)
    }

    @Test
    fun `playbook fuzzy matcher rejects unrelated goals below threshold`() {
        val pb = PlaybookEntry(
            id = 1L,
            intentKey = "swiggy order masala dosa",
            rawGoal = "Swiggy se masala dosa order karo",
            targetPackage = "in.swiggy.android",
            steps = listOf(RecordedPlaybookStep(action = "tap_node", nodeLabel = "Search")),
            successCount = 1,
            lastUsedMs = 1000L
        )
        val match = PlaybookCacheStore.findBestMatch("Open Instagram and comment on reel", listOf(pb))
        assertNull(match)
    }

    @Test
    fun `playbook steps JSON serialization roundtrips cleanly`() {
        val steps = listOf(
            RecordedPlaybookStep(action = "tap_node", nodeLabel = "Search", viewId = "search_bar", normX = 0.5, normY = 0.12),
            RecordedPlaybookStep(action = "type_text", nodeLabel = "Search input", viewId = "search_edit", text = "Gallan Goodiyaan", submit = true),
            RecordedPlaybookStep(action = "scroll", direction = "down")
        )
        val encoded = PlaybookCacheStore.stepsToJson(steps)
        val decoded = PlaybookCacheStore.stepsFromJson(encoded)
        assertEquals(3, decoded.size)
        assertEquals("tap_node", decoded[0].action)
        assertEquals("search_bar", decoded[0].viewId)
        assertEquals("Gallan Goodiyaan", decoded[1].text)
        assertTrue(decoded[1].submit)
        assertEquals("down", decoded[2].direction)
    }

    @Test
    fun `playbook verification matches live node by viewId or label`() {
        val graph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.spotify.music",
            screenTitle = "Home",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(
                    role = "BUTTON",
                    text = "Liked Songs",
                    viewId = "liked_songs_row",
                    bounds = ScreenRect(40, 300, 980, 420),
                    clickable = true
                )
            )
        )
        val step = RecordedPlaybookStep(action = "tap_node", nodeLabel = "Liked Songs", viewId = "liked_songs_row")
        val matched = PlaybookCacheStore.verifyStepTargetMatches(step, graph)
        assertNotNull(matched)
        assertEquals("n1", matched!!.id)
    }

    @Test
    fun `playbook verification returns null on UI mismatch to trigger self-healing AI fallback`() {
        val changedGraph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.spotify.music",
            screenTitle = "Home Redesigned",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(
                    role = "BUTTON",
                    text = "Discover Weekly",
                    viewId = "discover_card",
                    bounds = ScreenRect(40, 300, 980, 420),
                    clickable = true
                )
            )
        )
        val missingStep = RecordedPlaybookStep(action = "tap_node", nodeLabel = "Liked Songs", viewId = "liked_songs_row")
        assertNull(PlaybookCacheStore.verifyStepTargetMatches(missingStep, changedGraph))
    }

    @Test
    fun `playbook verification skips Sponsored ad-marked nodes`() {
        val graph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.google.android.youtube",
            screenTitle = "Results",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(
                    role = "BUTTON",
                    text = "Sponsored Play Video",
                    viewId = "ad_play_btn",
                    bounds = ScreenRect(40, 300, 980, 420),
                    clickable = true,
                    inAdCard = true
                )
            )
        )
        val step = RecordedPlaybookStep(action = "tap_node", nodeLabel = "Play Video", viewId = "ad_play_btn")
        assertNull(PlaybookCacheStore.verifyStepTargetMatches(step, graph))
    }

    // ------------------------------------------------------------------ Module 4: Neural TTS Voice Engine

    @Test
    fun `neural tts falls back to System TTS immediately when offline or missing key`() {
        assertEquals(
            NeuralTtsEngine.TtsBackend.SYSTEM,
            NeuralTtsEngine.resolveEffectiveBackend(NeuralTtsEngine.PROVIDER_OPENAI, isOnline = false, hasApiKey = true, hasCustomUrl = false)
        )
        assertEquals(
            NeuralTtsEngine.TtsBackend.SYSTEM,
            NeuralTtsEngine.resolveEffectiveBackend(NeuralTtsEngine.PROVIDER_OPENAI, isOnline = true, hasApiKey = false, hasCustomUrl = false)
        )
        assertEquals(
            NeuralTtsEngine.TtsBackend.SYSTEM,
            NeuralTtsEngine.resolveEffectiveBackend(NeuralTtsEngine.PROVIDER_ELEVENLABS, isOnline = true, hasApiKey = false, hasCustomUrl = false)
        )
        assertEquals(
            NeuralTtsEngine.TtsBackend.SYSTEM,
            NeuralTtsEngine.resolveEffectiveBackend(NeuralTtsEngine.PROVIDER_CUSTOM, isOnline = true, hasApiKey = true, hasCustomUrl = false)
        )
    }

    @Test
    fun `neural tts selects OpenAI ElevenLabs and Custom when online and configured`() {
        assertEquals(
            NeuralTtsEngine.TtsBackend.OPENAI,
            NeuralTtsEngine.resolveEffectiveBackend(NeuralTtsEngine.PROVIDER_OPENAI, isOnline = true, hasApiKey = true, hasCustomUrl = false)
        )
        assertEquals(
            NeuralTtsEngine.TtsBackend.ELEVENLABS,
            NeuralTtsEngine.resolveEffectiveBackend(NeuralTtsEngine.PROVIDER_ELEVENLABS, isOnline = true, hasApiKey = true, hasCustomUrl = false)
        )
        assertEquals(
            NeuralTtsEngine.TtsBackend.CUSTOM,
            NeuralTtsEngine.resolveEffectiveBackend(NeuralTtsEngine.PROVIDER_CUSTOM, isOnline = true, hasApiKey = false, hasCustomUrl = true)
        )
    }

    @Test
    fun `neural tts enforces 2500ms timeout constant and strips markdown cleanly`() {
        assertEquals(2500L, NeuralTtsEngine.MAX_NEURAL_LATENCY_MS)
        val clean = NeuralTtsEngine.sanitizeSpeech("**Spotify** khol diya hai! `Liked Songs` play ho raha hai.")
        assertFalse(clean.contains("**"))
        assertFalse(clean.contains("`"))
        assertTrue(clean.contains("Spotify"))
    }

    @Test
    fun `neural tts auto-mutes during active Spotify or YouTube music playback`() {
        assertTrue(NeuralTtsEngine.shouldAutoMuteForMedia(isMusicActive = true, foregroundPackage = "com.spotify.music", respectMedia = true))
        assertTrue(NeuralTtsEngine.shouldAutoMuteForMedia(isMusicActive = true, foregroundPackage = "com.google.android.youtube", respectMedia = true))
        assertFalse(NeuralTtsEngine.shouldAutoMuteForMedia(isMusicActive = false, foregroundPackage = "com.spotify.music", respectMedia = true))
        assertFalse(NeuralTtsEngine.shouldAutoMuteForMedia(isMusicActive = true, foregroundPackage = "com.spotify.music", respectMedia = false))
    }

    // ------------------------------------------------------------------ Module 5: AppHealthTracker Telemetry

    @Test
    fun `app health tracker stays in accessibility mode below 3 consecutive failures`() {
        val f1 = AppHealthTracker.applyOutcome(null, "in.swiggy.android", succeeded = false, nowMs = 1000L)
        assertEquals(1, f1.consecutiveFailures)
        assertFalse(AppHealthTracker.shouldPreferVision(f1))

        val f2 = AppHealthTracker.applyOutcome(f1, "in.swiggy.android", succeeded = false, nowMs = 2000L)
        assertEquals(2, f2.consecutiveFailures)
        assertFalse(AppHealthTracker.shouldPreferVision(f2))
    }

    @Test
    fun `app health tracker escalates to Vision-first on 3rd consecutive failure`() {
        var state: AppHealthRecord? = null
        repeat(3) { idx ->
            state = AppHealthTracker.applyOutcome(state, "com.instagram.android", succeeded = false, nowMs = 1000L + idx)
        }
        assertNotNull(state)
        assertEquals(3, state!!.consecutiveFailures)
        assertTrue(state!!.visionFirst)
        assertTrue(AppHealthTracker.shouldPreferVision(state))
    }

    @Test
    fun `app health tracker resets consecutive failures and visionFirst once Accessibility recovers`() {
        var state: AppHealthRecord? = null
        repeat(3) {
            state = AppHealthTracker.applyOutcome(state, "com.instagram.android", succeeded = false)
        }
        assertTrue(AppHealthTracker.shouldPreferVision(state))

        val recovered = AppHealthTracker.applyOutcome(state, "com.instagram.android", succeeded = true)
        assertEquals(0, recovered.consecutiveFailures)
        assertFalse(recovered.visionFirst)
        assertFalse(AppHealthTracker.shouldPreferVision(recovered))
        assertEquals(1, recovered.totalSuccesses)
        assertEquals(3, recovered.totalFailures)
    }

    // ------------------------------------------------------------------ Preserved v20 Regression Guards

    @Test
    fun `wake vad rejects flat silence and steady low fan noise while accepting speech`() {
        assertEquals(160.0, OpenWakeWordEngine.MAX_NOISE_FLOOR_RMS, 0.001)
        val silent = ShortArray(512)
        assertFalse(OpenWakeWordEngine.isLikelyHumanSpeech(silent, rms = 42.0, noiseFloorRms = 40.0))

        val speech = ShortArray(512) { i ->
            if ((i / 20) % 2 == 0) 600 else -600
        }
        assertTrue(OpenWakeWordEngine.isLikelyHumanSpeech(speech, rms = 600.0, noiseFloorRms = 75.0))
    }

    @Test
    fun `voice intent repair preserves mid-sentence Hinglish self-correction`() {
        val res = VoiceIntentRepair.repair("Rahul ko — nahi nahi, Amit ko message bhejo")
        assertTrue(res.repaired.contains("Amit"))
        assertFalse(res.repaired.contains("Rahul"))
    }

    @Test
    fun `voice intent repair fixes phonetic typo for Askey and Swigi`() {
        val apps = listOf(AppInfo("Swiggy", "in.swiggy.android"), AppInfo("Spotify", "com.spotify.music"))
        assertTrue(VoiceIntentRepair.repair("play askey song", apps).repaired.contains("Ashke"))
        assertTrue(VoiceIntentRepair.repair("swigi kholo", apps).repaired.contains("Swiggy"))
    }

    @Test
    fun `fast screen commander handles sub-second scroll and profile navigation`() {
        val scroll = FastScreenCommander.matchCommand("scroll again", null)
        assertTrue(scroll is FastScreenCommander.FastAction.Scroll)
        assertEquals("down", (scroll as FastScreenCommander.FastAction.Scroll).direction)

        val home = FastScreenCommander.matchCommand("go to home screen", null)
        assertTrue(home is FastScreenCommander.FastAction.GlobalNav)
    }

    @Test
    fun `sensitive action guard stops payments and masks OTPs`() {
        val safety = SensitiveActionGuard.evaluateAutopilotScreen("in.swiggy.android", "Payment", "Pay via UPI Google Pay PhonePe")
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.CHECKOUT_PAYMENT_STOP, safety.risk)
        assertTrue(SensitiveActionGuard.shouldMaskInputInLogs("otp", "Enter OTP", "482910"))
    }

    @Test
    fun `whatsapp away auto-reply strictly blocks group chats`() {
        assertTrue(
            NovaNotificationListener.detectWhatsAppGroupChat(
                title = "Weekend Trip Group (4 messages): Aman",
                sender = "Aman",
                messageText = "Hello",
                extraIsGroupConversation = false,
                conversationTitle = "Weekend Trip Group"
            )
        )
        assertFalse(
            NovaNotificationListener.detectWhatsAppGroupChat(
                title = "Aman Verma",
                sender = "Aman Verma",
                messageText = "Bhai free hai?",
                extraIsGroupConversation = false,
                conversationTitle = ""
            )
        )
    }

    @Test
    fun `command intent registry supports live control and ai health voice commands`() {
        assertEquals(
            CommandIntentRegistry.SystemIntent.ENABLE_LIVE_CONTROL,
            CommandIntentRegistry.matchSystemIntent("live control on karo")?.intent
        )
        assertEquals(
            CommandIntentRegistry.SystemIntent.AI_HEALTH_REPORT,
            CommandIntentRegistry.matchSystemIntent("check nova health")?.intent
        )
    }

    @Test
    fun `playbook type_text verification rejects non-editable node mismatch`() {
        val graph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.spotify.music",
            screenTitle = "Search",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(
                    role = "BUTTON",
                    text = "Search",
                    viewId = "search_btn",
                    bounds = ScreenRect(40, 140, 980, 240),
                    clickable = true,
                    editable = false
                )
            )
        )
        val step = RecordedPlaybookStep(action = "type_text", nodeLabel = "Search", viewId = "search_btn", text = "Lofi")
        assertNull(PlaybookCacheStore.verifyStepTargetMatches(step, graph))
    }

    @Test
    fun `playbook similarity handles empty inputs and structural steps pass verification`() {
        assertEquals("", PlaybookCacheStore.normalizeIntentKey("   "))
        assertEquals(0.0, PlaybookCacheStore.computeSimilarity("", "open youtube"), 0.001)

        val graph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.google.android.youtube",
            screenTitle = "Feed",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "TEXT", text = "Home", bounds = ScreenRect(20, 100, 300, 180))
            )
        )
        val scrollStep = RecordedPlaybookStep(action = "scroll", direction = "down")
        assertNotNull(PlaybookCacheStore.verifyStepTargetMatches(scrollStep, graph))
    }

    @Test
    fun `neural tts provider labels and sanitized speech handle code blocks`() {
        assertEquals("System Android TTS (Offline)", NeuralTtsEngine.providerLabel(NeuralTtsEngine.PROVIDER_SYSTEM))
        assertEquals("OpenAI Neural TTS", NeuralTtsEngine.providerLabel(NeuralTtsEngine.PROVIDER_OPENAI))
        val spoken = NeuralTtsEngine.sanitizeSpeech("Here is code:\n```kotlin\nprintln(1)\n```\nDone!")
        assertFalse(spoken.contains("```"))
        assertTrue(spoken.contains("Done!"))
    }

    @Test
    fun `offline math evaluator computes local arithmetic offline`() {
        val ans = MathEvaluator.trySolve("25 * 4 + 10")
        assertNotNull(ans)
        assertTrue(ans!!.contains("110"))
    }

    @Test
    fun `whatsapp away anti-loop constants and circuit breaker maintain strict bounds`() {
        assertEquals(20_000L, NovaNotificationListener.AWAY_COOLDOWN_MS)
        assertEquals(5, NovaNotificationListener.MAX_AWAY_REPLIES_PER_CONTACT)
        AiRouter.recordError(OpenAiCompat.OPENAI, "HTTP 503")
        AiRouter.resetCircuit()
        assertFalse(AiRouter.isCircuitOpen(OpenAiCompat.OPENAI))
    }

    @Test
    fun `command parser handles offline timer intent cleanly without network`() {
        val parser = CommandParser(AppIndex(null))
        val cmd = parser.parse("5 minute ka timer lagao")
        assertEquals(Kind.TIMER, cmd.kind)
    }
}
