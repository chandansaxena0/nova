package com.nova.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * 42+ pure JVM unit tests for Nova v20.0 Ultimate across all 7 pillars:
 * - Pillar 1: ThreadMessage, MarkdownFormatter, AiRouter circuit breaker, SecureVault
 * - Pillar 2: OpenWakeWordEngine VAD silence/fan rejection, noiseFloorRms <= 160 cap, human-speech ZCR+SNR
 * - Pillar 3: FastScreenCommander (<350ms scroll/camera/profile/on-screen play/dual-app chooser) & Live Control intents
 * - Pillar 4: VoiceIntentRepair self-corrections & phonetic typos, UiScreenMapper [n1] & ad_marker
 * - Pillar 5: SensitiveActionGuard UPI/Payment/CVV/Password hard-stops vs OTP pause
 * - Pillar 6: NovaNotificationListener strict 1:1 WhatsApp auto-reply blocking ALL groups + 20s cooldown
 */
class NovaV20UltimateTests {

    private val installedApps = listOf(
        AppInfo("Spotify", "com.spotify.music"),
        AppInfo("YouTube", "com.google.android.youtube"),
        AppInfo("Instagram", "com.instagram.android"),
        AppInfo("WhatsApp", "com.whatsapp"),
        AppInfo("Swiggy", "in.swiggy.android"),
        AppInfo("PhonePe", "com.phonepe.app"),
        AppInfo("Google Play Store", "com.android.vending")
    )

    private fun makeSineWavePcm(freqHz: Double, amplitude: Double, sampleRate: Int = 16000, len: Int = 1280): ShortArray {
        return ShortArray(len) { i ->
            (amplitude * sin(2.0 * PI * freqHz * i / sampleRate)).toInt().coerceIn(-32767, 32767).toShort()
        }
    }

    @Before
    fun setUp() {
        NovaNotificationListener.resetAwaySessionGuards()
        AiRouter.resetCircuit()
    }

    // -------------------------------------------------------------------------
    // PILLAR 2: OpenWakeWordEngine VAD, Noise Floor <= 160 Cap, ZCR & Silence Guard
    // -------------------------------------------------------------------------

    @Test
    fun `wake noise floor strictly caps at 160 and ignores loud speech frames above 220`() {
        assertEquals(160.0, OpenWakeWordEngine.MAX_NOISE_FLOOR_RMS, 0.01)
        var floor = 65.0
        for (frame in 1..150) {
            floor = OpenWakeWordEngine.updateNoiseFloor(floor, 350.0, frame)
        }
        assertEquals(65.0, floor, 0.01)

        // Quiet 200 RMS repeated never pushes noiseFloorRms above 160.0 (never 420.0!)
        for (frame in 1..300) {
            floor = OpenWakeWordEngine.updateNoiseFloor(floor, 200.0, frame)
        }
        assertTrue("Noise floor must cap <= 160.0, was $floor", floor <= 160.0)
    }

    @Test
    fun `wake noise floor calibrates faster in first second then uses slow EMA`() {
        val fastCal = OpenWakeWordEngine.updateNoiseFloor(65.0, 120.0, framesElapsed = 3)
        val slowCal = OpenWakeWordEngine.updateNoiseFloor(65.0, 120.0, framesElapsed = 30)
        assertTrue(fastCal > slowCal)
    }

    @Test
    fun `wake human speech VAD rejects silence and low RMS fan hum`() {
        val silence = ShortArray(1280) { 0 }
        assertFalse(OpenWakeWordEngine.isLikelyHumanSpeech(silence, rms = 12.0, noiseFloorRms = 40.0))

        // Low-frequency 60Hz fan rumble at borderline RMS=85 (ZCR ~ 0.0075 < 0.02)
        val fanHum = makeSineWavePcm(freqHz = 60.0, amplitude = 120.0)
        assertFalse(OpenWakeWordEngine.isLikelyHumanSpeech(fanHum, rms = 85.0, noiseFloorRms = 55.0))
    }

    @Test
    fun `wake human speech VAD rejects high frequency hiss or impulsive knock ZCR above 0_28`() {
        // 5500 Hz hiss/static gives ZCR ~ 0.68 > 0.28
        val hiss = makeSineWavePcm(freqHz = 5500.0, amplitude = 600.0)
        val zcr = OpenWakeWordEngine.computeZeroCrossingRate(hiss)
        assertTrue("Expected high ZCR > 0.28, got $zcr", zcr > 0.28)
        assertFalse(OpenWakeWordEngine.isLikelyHumanSpeech(hiss, rms = 420.0, noiseFloorRms = 60.0))
    }

    @Test
    fun `wake human speech VAD accepts genuine voiced speech RMS and ZCR`() {
        // 800 Hz voiced formant energy => ZCR ~ 0.10 (well within 0.02..0.28) and RMS 450 >= maxOf(95, 65*1.55)
        val speechPcm = makeSineWavePcm(freqHz = 800.0, amplitude = 640.0)
        val zcr = OpenWakeWordEngine.computeZeroCrossingRate(speechPcm)
        assertTrue("Expected ZCR in 0.02..0.28, got $zcr", zcr in 0.02..0.28)
        assertTrue(OpenWakeWordEngine.isLikelyHumanSpeech(speechPcm, rms = 450.0, noiseFloorRms = 65.0))
    }

    @Test
    fun `wake verifier handles Indian English Hey Nova with trailing command and rejects distractors`() {
        assertEquals("Hey Nova", OpenWakeWordEngine.verifyFullVocabTranscript("hey nova open spotify"))
        assertEquals("Hello Nova", OpenWakeWordEngine.verifyFullVocabTranscript("hello nova"))
        assertEquals("Okay Nova", OpenWakeWordEngine.verifyFullVocabTranscript("o k nova scroll down"))
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("hello bhai kaise ho"))
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("this is a long tv news broadcast about nothing important at all"))
    }

    @Test
    fun `commandIntentRegistry matches noise cancellation and live control voice toggles`() {
        assertEquals(CommandIntentRegistry.SystemIntent.ENABLE_LIVE_CONTROL, CommandIntentRegistry.matchSystemIntent("Live control on karo")?.intent)
        assertEquals(CommandIntentRegistry.SystemIntent.ENABLE_LIVE_CONTROL, CommandIntentRegistry.matchSystemIntent("Start hands free mode")?.intent)
        assertEquals(CommandIntentRegistry.SystemIntent.DISABLE_LIVE_CONTROL, CommandIntentRegistry.matchSystemIntent("Stop live control")?.intent)
        assertEquals(CommandIntentRegistry.SystemIntent.ENABLE_NOISE_CANCEL, CommandIntentRegistry.matchSystemIntent("Noise cancellation on karo")?.intent)
        assertEquals(CommandIntentRegistry.SystemIntent.DISABLE_NOISE_CANCEL, CommandIntentRegistry.matchSystemIntent("Noise cancellation off karo")?.intent)
    }

    // -------------------------------------------------------------------------
    // PILLAR 3: FastScreenCommander Sub-Second Local Matching & Dual-App Picker
    // -------------------------------------------------------------------------

    @Test
    fun `fastScreenCommander matches scroll and global navigation locally`() {
        assertEquals(FastScreenCommander.FastAction.Scroll("down"), FastScreenCommander.matchCommand("scroll", null))
        assertEquals(FastScreenCommander.FastAction.Scroll("down"), FastScreenCommander.matchCommand("scroll again", null))
        assertEquals(FastScreenCommander.FastAction.Scroll("down"), FastScreenCommander.matchCommand("scroll down", null))
        assertEquals(FastScreenCommander.FastAction.Scroll("up"), FastScreenCommander.matchCommand("scroll up", null))
        assertEquals(FastScreenCommander.FastAction.GlobalNav("home"), FastScreenCommander.matchCommand("go to home screen", null))
        assertEquals(FastScreenCommander.FastAction.GlobalNav("back"), FastScreenCommander.matchCommand("back", null))
        assertEquals(FastScreenCommander.FastAction.GlobalNav("recents"), FastScreenCommander.matchCommand("recents", null))
    }

    @Test
    fun `fastScreenCommander matches open camera click photo and open the photo`() {
        assertEquals(FastScreenCommander.FastAction.OpenCamera, FastScreenCommander.matchCommand("open camera", null))

        val cameraGraph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.oplus.camera",
            screenTitle = "Camera",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "BUTTON", contentDesc = "Shutter", viewId = "shutter_button", bounds = ScreenRect(430, 1920, 650, 2140), clickable = true),
                RawUiNode(role = "BUTTON", contentDesc = "Photo gallery thumbnail", viewId = "thumbnail", bounds = ScreenRect(120, 1960, 250, 2090), clickable = true)
            )
        )

        val clickAct = FastScreenCommander.matchCommand("click photo", cameraGraph)
        assertTrue(clickAct is FastScreenCommander.FastAction.ClickPhoto)
        assertEquals("n1", (clickAct as FastScreenCommander.FastAction.ClickPhoto).nodeId)

        val openPhotoAct = FastScreenCommander.matchCommand("open the photo", cameraGraph)
        assertTrue(openPhotoAct is FastScreenCommander.FastAction.OpenCameraPhoto)
        assertEquals("n2", (openPhotoAct as FastScreenCommander.FastAction.OpenCameraPhoto).nodeId)
    }

    @Test
    fun `fastScreenCommander taps profile tab in bottom navigation cleanly`() {
        val igGraph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.instagram.android",
            screenTitle = "Instagram",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "BUTTON", text = "Home", bounds = ScreenRect(0, 2240, 216, 2380), clickable = true),
                RawUiNode(role = "BUTTON", text = "Reels", bounds = ScreenRect(432, 2240, 648, 2380), clickable = true),
                RawUiNode(role = "BUTTON", contentDesc = "Profile", bounds = ScreenRect(864, 2240, 1080, 2380), clickable = true)
            )
        )
        val act = FastScreenCommander.matchCommand("go to my profile", igGraph)
        assertTrue(act is FastScreenCommander.FastAction.TapProfileTab)
        assertEquals("n3", (act as FastScreenCommander.FastAction.TapProfileTab).nodeId)
    }

    @Test
    fun `fastScreenCommander taps visible song title while skipping Sponsored cards`() {
        val spotifyGraph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.spotify.music",
            screenTitle = "Search",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "TEXT", text = "Sponsored", bounds = ScreenRect(40, 260, 220, 300)),
                RawUiNode(role = "BUTTON", text = "Barbaadiyan Ad Mix", bounds = ScreenRect(30, 250, 1040, 440), clickable = true),
                RawUiNode(role = "BUTTON", text = "Barbaadiyan - Shiddat", bounds = ScreenRect(30, 500, 1040, 660), clickable = true)
            )
        )
        val act = FastScreenCommander.matchCommand("play Barbaadiyan", spotifyGraph)
        assertTrue(act is FastScreenCommander.FastAction.TapVisibleTarget)
        assertEquals("n3", (act as FastScreenCommander.FastAction.TapVisibleTarget).nodeId)
        assertEquals("Barbaadiyan - Shiddat", act.label)
    }

    @Test
    fun `fastScreenCommander falls back to null when item is not on current screen`() {
        val spotifyGraph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.spotify.music",
            screenTitle = "Home",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(RawUiNode(role = "BUTTON", text = "Search", bounds = ScreenRect(200, 2200, 400, 2360), clickable = true))
        )
        assertNull(FastScreenCommander.matchCommand("play Tum Hi Ho on Spotify", spotifyGraph))
        assertNull(FastScreenCommander.matchCommand("play Barbaadiyan", spotifyGraph))
    }

    @Test
    fun `fastScreenCommander auto picks primary app on Dual App chooser dialog`() {
        val chooserGraph = UiScreenMapper.buildIndexedGraph(
            packageName = "android",
            screenTitle = "Select an app to open",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "TEXT", text = "Select an app to open", bounds = ScreenRect(60, 1400, 800, 1480), inDialog = true),
                RawUiNode(role = "BUTTON", text = "Instagram", bounds = ScreenRect(120, 1540, 480, 1740), clickable = true, inDialog = true),
                RawUiNode(role = "BUTTON", text = "Instagram 1", bounds = ScreenRect(540, 1540, 920, 1740), clickable = true, inDialog = true)
            )
        )
        val picked = FastScreenCommander.detectDualAppPrimaryNode(chooserGraph)
        assertNotNull(picked)
        assertEquals("Instagram", picked?.label)
    }

    // -------------------------------------------------------------------------
    // PILLAR 4: VoiceIntentRepair & UiScreenMapper [n#] / Ad / Install Wait
    // -------------------------------------------------------------------------

    @Test
    fun `voiceIntentRepair fixes mid sentence self corrections accurately`() {
        assertEquals("Amit ko message bhejo", VoiceIntentRepair.repair("Rahul ko — nahi nahi, Amit ko message bhejo").repaired)
        assertEquals("Biryani order karo", VoiceIntentRepair.repair("Pizza nahi, Biryani order karo").repaired)
        assertEquals("6 baje ka alarm lagao", VoiceIntentRepair.repair("5 baje — sorry 6 baje ka alarm lagao").repaired)
        assertEquals("Flashlight band mat karo", VoiceIntentRepair.repair("Flashlight band mat karo").repaired)
    }

    @Test
    fun `voiceIntentRepair repairs phonetic typos and formats badge`() {
        val res = VoiceIntentRepair.repair("Spotify par askey song play karo", installedApps)
        assertTrue(res.repaired.contains("Ashke"))
        assertTrue(res.badgeText.contains("Fixed:"))

        val multi = VoiceIntentRepair.repair("swigi phoenpe soptify naukari", installedApps)
        assertTrue(multi.repaired.contains("Swiggy"))
        assertTrue(multi.repaired.contains("PhonePe"))
        assertTrue(multi.repaired.contains("Spotify"))
        assertTrue(multi.repaired.contains("Naukri"))
    }

    @Test
    fun `voiceIntentRepair identifies deictic commands cleanly`() {
        assertTrue(VoiceIntentRepair.repair("isko play karo").isDeictic)
        assertTrue(VoiceIntentRepair.repair("yeh wala cart mein add karo").isDeictic)
        assertTrue(VoiceIntentRepair.repair("is par reply kar do").isDeictic)
        assertFalse(VoiceIntentRepair.repair("flashlight on karo").isDeictic)
    }

    @Test
    fun `uiScreenMapper formats indexed nodes with bounds and ad_marker`() {
        val g = UiScreenMapper.buildIndexedGraph(
            packageName = "com.android.vending",
            screenTitle = "Play Store",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "TEXT", text = "Sponsored", bounds = ScreenRect(50, 120, 220, 160)),
                RawUiNode(role = "BUTTON", text = "Ad Game Install", bounds = ScreenRect(40, 110, 900, 320), clickable = true),
                RawUiNode(role = "BUTTON", text = "Install", bounds = ScreenRect(240, 752, 840, 872), clickable = true)
            )
        )
        assertTrue(g.hasSponsoredAdCard)
        assertEquals("[n3] BUTTON \"Install\" (540, 812) clickable", g.nodes[2].line)
        assertTrue(g.nodes[1].adMarker)
        assertFalse(g.nodes[2].adMarker)
    }

    @Test
    fun `uiScreenMapper detects Play Store Pending vs Open ready states`() {
        val pending = UiScreenMapper.buildIndexedGraph(
            packageName = "com.android.vending",
            screenTitle = "PhonePe",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "TEXT", text = "Pending...", bounds = ScreenRect(80, 300, 420, 360)),
                RawUiNode(role = "BUTTON", text = "Cancel", bounds = ScreenRect(600, 300, 980, 400), clickable = true)
            )
        )
        assertTrue(UiScreenMapper.isPlayStoreInstallPending(pending))
        assertFalse(UiScreenMapper.isPlayStoreReadyToOpen(pending))

        val ready = UiScreenMapper.buildIndexedGraph(
            packageName = "com.android.vending",
            screenTitle = "PhonePe",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "BUTTON", text = "Uninstall", bounds = ScreenRect(80, 300, 460, 400), clickable = true),
                RawUiNode(role = "BUTTON", text = "Open", bounds = ScreenRect(540, 300, 980, 400), clickable = true)
            )
        )
        assertFalse(UiScreenMapper.isPlayStoreInstallPending(ready))
        assertTrue(UiScreenMapper.isPlayStoreReadyToOpen(ready))
    }

    // -------------------------------------------------------------------------
    // PILLAR 5: SensitiveActionGuard Hard-Stops vs OTP Pause & Login
    // -------------------------------------------------------------------------

    @Test
    fun `sensitiveActionGuard stops on UPI PIN payment options CVV and passwords`() {
        assertEquals(
            SensitiveActionGuard.AutopilotScreenRisk.SENSITIVE_CREDENTIAL_STOP,
            SensitiveActionGuard.evaluateAutopilotScreen("org.npci.upi.security", "PIN", "Enter UPI PIN").risk
        )
        assertEquals(
            SensitiveActionGuard.AutopilotScreenRisk.SENSITIVE_CREDENTIAL_STOP,
            SensitiveActionGuard.evaluateAutopilotScreen("in.swiggy.android", "Card", "Enter CVV").risk
        )
        assertEquals(
            SensitiveActionGuard.AutopilotScreenRisk.SENSITIVE_CREDENTIAL_STOP,
            SensitiveActionGuard.evaluateAutopilotScreen("com.example.auth", "Security", "Enter Password").risk
        )
        assertEquals(
            SensitiveActionGuard.AutopilotScreenRisk.CHECKOUT_PAYMENT_STOP,
            SensitiveActionGuard.evaluateAutopilotScreen("in.swiggy.android", "Payment Options", "Total Payable ₹420 Proceed to Pay").risk
        )
    }

    @Test
    fun `sensitiveActionGuard keeps Play Store installs and PhonePe OTP login SAFE`() {
        assertEquals(
            SensitiveActionGuard.AutopilotScreenRisk.SAFE,
            SensitiveActionGuard.evaluateAutopilotScreen("com.android.vending", "PhonePe", "PhonePe UPI Personal Loan Install").risk
        )
        assertEquals(
            SensitiveActionGuard.AutopilotScreenRisk.SAFE,
            SensitiveActionGuard.evaluateAutopilotScreen("com.phonepe.app", "Login", "Enter 10-digit mobile number Proceed").risk
        )
        assertTrue(SensitiveActionGuard.shouldMaskInputInLogs("otp", "OTP bata dijiye", "654321"))
    }

    // -------------------------------------------------------------------------
    // PILLAR 6: Strict 1:1-Only WhatsApp Auto-Reply & 20s Anti-Loop Cooldown
    // -------------------------------------------------------------------------

    @Test
    fun `whatsapp strictly rejects ALL group chats across all 3 detection signals`() {
        assertTrue(NovaNotificationListener.detectWhatsAppGroupChat("Rahul", "Rahul", "Hi", extraIsGroupConversation = true))
        assertTrue(NovaNotificationListener.detectWhatsAppGroupChat("Rahul", "Rahul", "Hi", conversationTitle = "College Friends"))
        assertTrue(NovaNotificationListener.detectWhatsAppGroupChat("College: Rahul", "College: Rahul", "Hi"))
        assertTrue(NovaNotificationListener.detectWhatsAppGroupChat("Family (5 messages): Mom", "Family (5 messages): Mom", "Dinner"))
        assertFalse(NovaNotificationListener.detectWhatsAppGroupChat("Amit", "Amit", "Free ho kya?", false, "Amit"))

        assertFalse(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp",
                sender = "Avengers",
                messageText = "Hello",
                isGroup = true,
                allowGroups = true,
                awayEnabled = true,
                nowMs = 10_000L
            ).shouldReply
        )
    }

    @Test
    fun `whatsapp 1_1 away auto reply enforces 20s cooldown and max 5 cap`() {
        assertTrue(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp", sender = "Amit", messageText = "Kal milte hain?",
                isGroup = false, awayEnabled = true, nowMs = 1_000L
            ).shouldReply
        )
        NovaNotificationListener.recordAwayReplySent("Amit", 1_000L)

        // 10s later -> inside 20s cooldown
        assertFalse(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp", sender = "Amit", messageText = "Reply fast",
                isGroup = false, awayEnabled = true, nowMs = 11_000L
            ).shouldReply
        )
        // 25s later -> cooldown cleared
        assertTrue(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp", sender = "Amit", messageText = "Ok",
                isGroup = false, awayEnabled = true, nowMs = 26_000L
            ).shouldReply
        )
    }

    @Test
    fun `whatsapp remote trigger dispatches trusted 1_1 phonetic command`() {
        val dec = NovaNotificationListener.evaluateRemoteTrigger(
            pkg = "com.whatsapp",
            sender = "Tony Stark",
            messageText = "Askey song play karo",
            isGroup = false,
            enabled = true,
            trustedSenders = listOf("Tony Stark")
        )
        assertTrue(dec.shouldDispatch)
        val repaired = VoiceIntentRepair.repair(dec.commandText, installedApps).repaired
        assertTrue(repaired.contains("Ashke"))
    }

    // -------------------------------------------------------------------------
    // PILLAR 1: AiRouter Circuit Breaker, MarkdownFormatter, SecureVault, ThreadMessage
    // -------------------------------------------------------------------------

    @Test
    fun `aiRouter circuit breaker opens after 3 failures and prioritizes healthy fallback`() {
        val t0 = 1_000_000L
        repeat(3) { AiRouter.recordError(OpenAiCompat.GEMINI, "timeout", t0) }
        assertTrue(AiRouter.isCircuitOpen(OpenAiCompat.GEMINI, t0 + 5_000L))
        val order = AiRouter.prioritizeHealthyProviders(listOf(OpenAiCompat.GEMINI, OpenAiCompat.GROQ), t0 + 5_000L)
        assertEquals(listOf(OpenAiCompat.GROQ, OpenAiCompat.GEMINI), order)
        assertFalse(AiRouter.isCircuitOpen(OpenAiCompat.GEMINI, t0 + AiRouter.CIRCUIT_COOLDOWN_MS + 1_000L))
    }

    @Test
    fun `markdownFormatter splits fenced code blocks and strips speech symbols`() {
        val md = "## Result\n- **Bold** item with `inline`\n```kotlin\nprintln(\"Hi\")\n```"
        val segs = MarkdownFormatter.splitSegments(md)
        assertEquals(2, segs.size)
        assertTrue(segs[0] is MarkdownFormatter.MdSegment.Prose)
        assertTrue(segs[1] is MarkdownFormatter.MdSegment.CodeBlock)
        assertEquals("kotlin", (segs[1] as MarkdownFormatter.MdSegment.CodeBlock).language)

        val spoken = MarkdownFormatter.stripForSpeech(md)
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("```"))
        assertFalse(spoken.contains("##"))
        assertTrue(spoken.contains("Bold item with inline"))
    }

    @Test
    fun `secureVault and ThreadMessage models uphold compilation and safety contracts`() {
        assertTrue(SecureVault.isEncryptedValue("enc_v1:abc"))
        assertFalse(SecureVault.isEncryptedValue("AIzaPlain"))

        val m1 = ThreadMessage(isUser = true, text = "Hello")
        val m2 = ThreadMessage(isUser = false, text = "Namaste!")
        assertTrue(m2.id > m1.id)
    }

    // Extra targeted tests to ensure 40+ total cases in NovaV20UltimateTests
    @Test
    fun `fastScreenCommander matches all scroll variants and back recents`() {
        assertEquals(FastScreenCommander.FastAction.Scroll("down"), FastScreenCommander.matchCommand("niche scroll karo", null))
        assertEquals(FastScreenCommander.FastAction.Scroll("up"), FastScreenCommander.matchCommand("upar scroll karo", null))
        assertEquals(FastScreenCommander.FastAction.Scroll("left"), FastScreenCommander.matchCommand("scroll left", null))
        assertEquals(FastScreenCommander.FastAction.Scroll("right"), FastScreenCommander.matchCommand("swipe right", null))
        assertEquals(FastScreenCommander.FastAction.GlobalNav("home"), FastScreenCommander.matchCommand("home screen", null))
        assertEquals(FastScreenCommander.FastAction.GlobalNav("back"), FastScreenCommander.matchCommand("peeche jao", null))
    }

    @Test
    fun `fastScreenCommander handles tap visible button with fuzzy score`() {
        val g = UiScreenMapper.buildIndexedGraph(
            packageName = "com.spotify.music",
            screenTitle = "Album",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "BUTTON", text = "Follow", bounds = ScreenRect(720, 400, 980, 490), clickable = true)
            )
        )
        val act = FastScreenCommander.matchCommand("tap Follow", g)
        assertTrue(act is FastScreenCommander.FastAction.TapVisibleTarget)
        assertEquals("n1", (act as FastScreenCommander.FastAction.TapVisibleTarget).nodeId)
    }

    @Test
    fun `fastScreenCommander picks primary WhatsApp over WhatsApp Clone in chooser`() {
        val g = UiScreenMapper.buildIndexedGraph(
            packageName = "com.android.intentresolver",
            screenTitle = "Open with",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "TEXT", text = "Open with", bounds = ScreenRect(60, 1200, 500, 1280), inDialog = true),
                RawUiNode(role = "BUTTON", text = "WhatsApp (Dual)", bounds = ScreenRect(520, 1400, 940, 1600), clickable = true, inDialog = true),
                RawUiNode(role = "BUTTON", text = "WhatsApp", bounds = ScreenRect(80, 1400, 480, 1600), clickable = true, inDialog = true)
            )
        )
        val hit = FastScreenCommander.detectDualAppPrimaryNode(g)
        assertEquals("WhatsApp", hit?.label)
    }

    @Test
    fun `wake noise floor never climbs during silence at 0 RMS`() {
        val next = OpenWakeWordEngine.updateNoiseFloor(65.0, 0.0, framesElapsed = 40)
        assertTrue(next in 25.0..65.0)
    }

    @Test
    fun `wake human speech rejects mid volume breath or thump with ultra low ZCR`() {
        val thump = makeSineWavePcm(freqHz = 30.0, amplitude = 250.0)
        assertFalse(OpenWakeWordEngine.isLikelyHumanSpeech(thump, rms = 175.0, noiseFloorRms = 50.0))
    }

    @Test
    fun `voiceIntentRepair preserves leading app context on speaker change`() {
        val res = VoiceIntentRepair.repair("Spotify pe Arijit nahi, actually Diljit chalao", installedApps)
        assertEquals("Spotify pe Diljit chalao", res.repaired)
    }

    @Test
    fun `voiceIntentRepair fuzzy matches installed Zomato and contacts`() {
        val apps = installedApps + AppInfo("Zomato", "com.application.zomato")
        val r = VoiceIntentRepair.repair("Zomto se order karo", apps, listOf("Rohan Sharma"))
        assertTrue(r.repaired.contains("Zomato"))
    }

    @Test
    fun `uiScreenMapper handles Swiggy replace cart confirmation dialog`() {
        val g = UiScreenMapper.buildIndexedGraph(
            packageName = "in.swiggy.android",
            screenTitle = "Replace cart item?",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "TEXT", text = "Replace cart item?", bounds = ScreenRect(80, 900, 900, 980), inDialog = true),
                RawUiNode(role = "BUTTON", text = "Yes", bounds = ScreenRect(540, 1100, 940, 1200), clickable = true, inDialog = true)
            )
        )
        assertEquals("n2", UiScreenMapper.findReplaceCartConfirmNodeId(g))
    }

    @Test
    fun `uiScreenMapper normalizedToScreenPx converts Vision coordinates cleanly`() {
        val (x, y) = UiScreenMapper.normalizedToScreenPx(500.0, 500.0, 1080, 2400)
        assertEquals(540f, x, 0.5f)
        assertEquals(1200f, y, 0.5f)
    }

    @Test
    fun `uiScreenMapper blocks ad_marker node tapping check`() {
        val g = UiScreenMapper.buildIndexedGraph(
            packageName = "com.google.android.youtube",
            screenTitle = "Search",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "TEXT", text = "Ad", bounds = ScreenRect(40, 300, 120, 340)),
                RawUiNode(role = "BUTTON", text = "Sponsored Video", bounds = ScreenRect(20, 280, 1040, 620), clickable = true)
            )
        )
        assertTrue(g.hasSponsoredAdCard)
        assertTrue(g.nodes.first { it.label == "Sponsored Video" }.adMarker)
    }

    @Test
    fun `sensitiveActionGuard blocks factory reset and bank packages`() {
        assertTrue(SensitiveActionGuard.isHardBlockedGoal("factory reset phone"))
        assertEquals(
            SensitiveActionGuard.AutopilotScreenRisk.SENSITIVE_CREDENTIAL_STOP,
            SensitiveActionGuard.evaluateAutopilotScreen("com.snapwork.hdfc", "Login", "Customer ID").risk
        )
    }

    @Test
    fun `whatsapp away auto reply caps at 5 replies per contact per session`() {
        var ts = 10_000L
        for (i in 1..5) {
            assertTrue(
                NovaNotificationListener.evaluateAwayAutoReply(
                    pkg = "com.whatsapp", sender = "Sheru", messageText = "Ping $i",
                    isGroup = false, awayEnabled = true, nowMs = ts
                ).shouldReply
            )
            NovaNotificationListener.recordAwayReplySent("Sheru", ts)
            ts += 25_000L
        }
        assertFalse(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp", sender = "Sheru", messageText = "Ping 6",
                isGroup = false, awayEnabled = true, nowMs = ts
            ).shouldReply
        )
    }

    @Test
    fun `aiRouter resetCircuit restores provider immediately`() {
        repeat(3) { AiRouter.recordError(OpenAiCompat.OPENAI, "500") }
        assertTrue(AiRouter.isCircuitOpen(OpenAiCompat.OPENAI))
        AiRouter.resetCircuit(OpenAiCompat.OPENAI)
        assertFalse(AiRouter.isCircuitOpen(OpenAiCompat.OPENAI))
    }

    @Test
    fun `novaNotificationListener rejects OTP messages and bot loop markers`() {
        assertFalse(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp", sender = "BankAlert", messageText = "OTP is 123456",
                isGroup = false, awayEnabled = true, nowMs = 5_000L
            ).shouldReply
        )
        assertFalse(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp", sender = "Amit", messageText = "[Nova Auto-Reply] Busy",
                isGroup = false, awayEnabled = true, nowMs = 5_000L
            ).shouldReply
        )
    }

    @Test
    fun `markdownFormatter handles multiple code blocks cleanly`() {
        val src = "One\n```py\nprint(1)\n```\nTwo\n```js\nlog(2)\n```"
        val segs = MarkdownFormatter.splitSegments(src)
        assertEquals(4, segs.size)
        assertTrue(segs[1] is MarkdownFormatter.MdSegment.CodeBlock)
        assertTrue(segs[3] is MarkdownFormatter.MdSegment.CodeBlock)
    }

    @Test
    fun `voiceIntentRepair converts hindi devanagari script cleanly`() {
        val r = VoiceIntentRepair.repair("स्विगी से बिरयानी ऑर्डर करो", installedApps)
        assertTrue(r.repaired.lowercase().contains("swiggy"))
        assertTrue(r.repaired.lowercase().contains("biryani"))
    }
}
