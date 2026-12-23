package com.nova.assistant

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure JVM unit tests for Nova v18.0 Ultra Autopilot.
 * Covers Indexed Screen Graph (`[n1]`), Vision coordinate mapping, Ad/Popup immunity,
 * SensitiveActionGuard hard-stops vs OTP pause/PhonePe login, WhatsApp Remote Trigger &
 * Away Auto-Reply anti-loop guards, and AI-first Hinglish multi-step intent planning.
 */
class NovaV18AutopilotTests {

    private val sampleInstalledApps = listOf(
        AppInfo("Spotify", "com.spotify.music"),
        AppInfo("YouTube", "com.google.android.youtube"),
        AppInfo("Instagram", "com.instagram.android"),
        AppInfo("WhatsApp", "com.whatsapp"),
        AppInfo("Swiggy", "in.swiggy.android"),
        AppInfo("Google Play Store", "com.android.vending"),
        AppInfo("Chrome", "com.android.chrome"),
        AppInfo("PhonePe", "com.phonepe.app")
    )

    private lateinit var parser: CommandParser

    @Before
    fun setUp() {
        NovaNotificationListener.resetAwaySessionGuards()
        val idx = AppIndex(null).apply { setAppsForTest(sampleInstalledApps) }
        parser = CommandParser(idx)
    }

    // -------------------------------------------------------------------------
    // MODULE 2: UiScreenMapper Indexed Screen Graph & Vision Coordinate Mapping
    // -------------------------------------------------------------------------

    @Test
    fun `uiScreenMapper formats indexed nodes with bounds center and editable flags`() {
        val raw = listOf(
            RawUiNode(
                role = "EDIT",
                hint = "Search apps & games",
                bounds = ScreenRect(60, 120, 780, 270),
                clickable = true,
                editable = true,
                focused = false
            ),
            RawUiNode(
                role = "BUTTON",
                text = "Install",
                bounds = ScreenRect(240, 752, 840, 872),
                clickable = true
            )
        )

        val graph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.android.vending",
            screenTitle = "Play Store",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = raw
        )

        assertEquals(2, graph.nodes.size)
        assertEquals(2, graph.interactiveCount)
        assertEquals("n1", graph.nodes[0].id)
        assertEquals("[n1] EDIT \"Search apps & games\" (420, 195) editable focused=false clickable", graph.nodes[0].line)
        assertEquals("n2", graph.nodes[1].id)
        assertEquals("[n2] BUTTON \"Install\" (540, 812) clickable", graph.nodes[1].line)
        assertEquals(540, graph.findNode("[n2]")?.cx)
        assertEquals(812, graph.findNode("n2")?.cy)
        assertTrue(graph.promptText.contains("package=com.android.vending"))
        assertTrue(graph.promptText.contains("keyboardVisible=false"))
    }

    @Test
    fun `uiScreenMapper filters offscreen invisible zero-size and password nodes`() {
        val raw = listOf(
            RawUiNode(role = "BUTTON", text = "Hidden", bounds = ScreenRect(10, 10, 200, 100), clickable = true, visibleToUser = false),
            RawUiNode(role = "BUTTON", text = "Zero", bounds = ScreenRect(10, 10, 10, 100), clickable = true),
            RawUiNode(role = "BUTTON", text = "OffscreenRight", bounds = ScreenRect(1200, 100, 1400, 200), clickable = true),
            RawUiNode(role = "EDIT", text = "secret", bounds = ScreenRect(50, 300, 500, 400), editable = true, password = true),
            RawUiNode(role = "BUTTON", text = "Continue", bounds = ScreenRect(100, 500, 600, 600), clickable = true)
        )

        val graph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.example.app",
            screenTitle = "Welcome",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = true,
            rawNodes = raw
        )

        assertEquals(1, graph.nodes.size)
        assertEquals("Continue", graph.nodes[0].label)
        assertTrue(graph.keyboardVisible)
    }

    @Test
    fun `uiScreenMapper caps graph at 65 nodes while prioritizing dialogs editables and clickables`() {
        val raw = ArrayList<RawUiNode>()
        for (i in 0 until 80) {
            raw.add(
                RawUiNode(
                    role = "TEXT",
                    text = "Feed row $i",
                    bounds = ScreenRect(20, 40 + i * 24, 500, 60 + i * 24),
                    visibleToUser = true
                )
            )
        }
        raw.add(
            RawUiNode(
                role = "EDIT",
                hint = "Search Swiggy",
                bounds = ScreenRect(40, 2200, 900, 2290),
                editable = true,
                clickable = true
            )
        )
        raw.add(
            RawUiNode(
                role = "BUTTON",
                text = "Confirm Order",
                bounds = ScreenRect(60, 2300, 900, 2380),
                clickable = true,
                inDialog = true
            )
        )

        val graph = UiScreenMapper.buildIndexedGraph(
            packageName = "in.swiggy.android",
            screenTitle = "Home",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = raw
        )

        assertEquals(65, graph.nodes.size)
        assertTrue(graph.nodes.any { it.label == "Search Swiggy" && it.editable })
        assertTrue(graph.nodes.any { it.label == "Confirm Order" && it.clickable })
    }

    @Test
    fun `uiScreenMapper detects sponsored ad markers and propagates ad_marker onto ad cards`() {
        val raw = listOf(
            RawUiNode(
                role = "TEXT",
                text = "Sponsored",
                bounds = ScreenRect(80, 220, 240, 260)
            ),
            RawUiNode(
                role = "BUTTON",
                text = "Sponsored Game Install",
                bounds = ScreenRect(40, 200, 1000, 460),
                clickable = true
            ),
            RawUiNode(
                role = "BUTTON",
                text = "PhonePe",
                bounds = ScreenRect(40, 520, 1000, 720),
                clickable = true
            )
        )

        val graph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.android.vending",
            screenTitle = "Search",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = raw
        )

        assertTrue(graph.hasSponsoredAdCard)
        val sponsoredCard = graph.nodes.first { it.label == "Sponsored Game Install" }
        val realResult = graph.nodes.first { it.label == "PhonePe" }
        assertTrue(sponsoredCard.adMarker)
        assertTrue(sponsoredCard.line.contains("ad_marker"))
        assertFalse(realResult.adMarker)
    }

    @Test
    fun `uiScreenMapper flags loading state and no results found messages`() {
        val loadingGraph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.spotify.music",
            screenTitle = "",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(
                    role = "VIEW",
                    text = "Loading",
                    bounds = ScreenRect(400, 1000, 680, 1120),
                    isLoadingSpinner = true
                )
            )
        )
        assertTrue(loadingGraph.isLoading)
        assertTrue(loadingGraph.promptText.contains("loading=true"))

        val emptySearchGraph = UiScreenMapper.buildIndexedGraph(
            packageName = "in.swiggy.android",
            screenTitle = "Search",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(
                    role = "TEXT",
                    text = "No results found for Mango Halwa",
                    bounds = ScreenRect(100, 600, 900, 680)
                )
            )
        )
        assertTrue(emptySearchGraph.noResultsDetected)
        assertTrue(emptySearchGraph.promptText.contains("noResults=true"))
    }

    @Test
    fun `uiScreenMapper changes fingerprint when screen content updates`() {
        val g1 = UiScreenMapper.buildIndexedGraph(
            packageName = "com.spotify.music",
            screenTitle = "Home",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(RawUiNode(role = "BUTTON", text = "Your Library", bounds = ScreenRect(10, 20, 200, 90), clickable = true))
        )
        val g2 = UiScreenMapper.buildIndexedGraph(
            packageName = "com.spotify.music",
            screenTitle = "Search",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(RawUiNode(role = "EDIT", hint = "What do you want to listen to?", bounds = ScreenRect(20, 120, 900, 220), editable = true, clickable = true))
        )
        assertNotEquals(g1.fingerprint, g2.fingerprint)
    }

    @Test
    fun `uiScreenMapper maps 1000x1000 vision coordinates accurately and clamps bounds`() {
        val (px, py) = UiScreenMapper.normalizedToScreenPx(500.0, 250.0, 1080, 2400)
        assertEquals(540f, px, 0.5f)
        assertEquals(600f, py, 0.5f)

        val (clampedX, clampedY) = UiScreenMapper.normalizedToScreenPx(-20.0, 1500.0, 1080, 2400)
        assertEquals(2f, clampedX, 0.1f)
        assertEquals(2398f, clampedY, 0.1f)
    }

    // -------------------------------------------------------------------------
    // MODULE 3: Sponsored / Ad Skip & Popup Dismissal Heuristics
    // -------------------------------------------------------------------------

    @Test
    fun `ad skip helpers detect video skip ad labels and resource ids`() {
        assertTrue(UiScreenMapper.isVideoSkipAdLabel("Skip Ad"))
        assertTrue(UiScreenMapper.isVideoSkipAdLabel("Skip Ads"))
        assertTrue(UiScreenMapper.isVideoSkipAdLabel("Button", "com.google.android.youtube:id/skip_ad_button"))
        assertFalse(UiScreenMapper.isVideoSkipAdLabel("Subscribe"))
    }

    @Test
    fun `overlay dismiss helpers target promo popups and permission dialogs only`() {
        assertTrue(UiScreenMapper.shouldAutoDismissOverlay("YAY!"))
        assertTrue(UiScreenMapper.shouldAutoDismissOverlay("Not now"))
        assertTrue(UiScreenMapper.shouldAutoDismissOverlay("Maybe later"))
        assertTrue(UiScreenMapper.shouldAutoDismissOverlay("No thanks"))
        assertFalse(UiScreenMapper.shouldAutoDismissOverlay("Place Order"))

        assertTrue(UiScreenMapper.isSystemPermissionAllow("com.google.android.permissioncontroller", "While using the app"))
        assertTrue(UiScreenMapper.isSystemPermissionAllow("com.android.permissioncontroller", "Allow"))
        assertFalse(UiScreenMapper.isSystemPermissionAllow("in.swiggy.android", "Allow"))
    }

    // -------------------------------------------------------------------------
    // MODULE 5: SensitiveActionGuard Hard-Stops vs OTP Pause & Login
    // -------------------------------------------------------------------------

    @Test
    fun `sensitiveActionGuard hard blocks upi pin cvv bank transfer and factory reset goals`() {
        assertTrue(SensitiveActionGuard.isHardBlockedGoal("Enter UPI PIN 1234"))
        assertTrue(SensitiveActionGuard.isHardBlockedGoal("Send money 5000 via bank transfer"))
        assertTrue(SensitiveActionGuard.isHardBlockedGoal("Reveal my netbanking password"))
        assertTrue(SensitiveActionGuard.isHardBlockedGoal("Do factory reset now"))

        assertFalse(SensitiveActionGuard.isHardBlockedGoal("Play Store se PhonePe install karo aur mere number se login karo"))
        assertFalse(SensitiveActionGuard.isHardBlockedGoal("Tumhe jo pasand hai Swiggy se order karo"))
    }

    @Test
    fun `sensitiveActionGuard stops on upi pin and netbanking password screens`() {
        val npciDecision = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "org.npci.upi.security.pinactivitycomponent",
            screenTitle = "NPCI",
            screenText = "Enter 6-digit UPI PIN"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.SENSITIVE_CREDENTIAL_STOP, npciDecision.risk)

        val cvvDecision = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "in.swiggy.android",
            screenTitle = "Card Verification",
            screenText = "Enter CVV to continue"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.SENSITIVE_CREDENTIAL_STOP, cvvDecision.risk)

        val bankPkgDecision = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "com.sbi.lotusintouch",
            screenTitle = "YONO",
            screenText = "Welcome"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.SENSITIVE_CREDENTIAL_STOP, bankPkgDecision.risk)
    }

    @Test
    fun `sensitiveActionGuard stops safely on swiggy checkout payment options screen`() {
        val checkoutDecision = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "in.swiggy.android",
            screenTitle = "Payment Options",
            screenText = "Total Payable ₹389 Pay via UPI Google Pay PhonePe UPI Proceed to Pay"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.CHECKOUT_PAYMENT_STOP, checkoutDecision.risk)
        assertTrue(checkoutDecision.userSummaryMessage.contains("Order cart mein ready hai"))
    }

    @Test
    fun `sensitiveActionGuard allows phonepe login otp onboarding while blocking transfer screens`() {
        val loginScreen = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "com.phonepe.app",
            screenTitle = "Get Started",
            screenText = "Enter mobile number to continue and Verify OTP"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.SAFE, loginScreen.risk)

        val transferScreen = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "com.phonepe.app",
            screenTitle = "Home",
            screenText = "Send Money To Mobile Number Scan & Pay Check Balance"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.CHECKOUT_PAYMENT_STOP, transferScreen.risk)
    }

    @Test
    fun `sensitiveActionGuard allows normal spotify youtube and naukri app screens`() {
        val spotifyDecision = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "com.spotify.music",
            screenTitle = "Shaadi Hits Playlist",
            screenText = "Add songs Shuffle Play"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.SAFE, spotifyDecision.risk)

        val naukriDecision = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "com.android.chrome",
            screenTitle = "Naukri.com Jobs",
            screenText = "Apply to Android Developer role"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.SAFE, naukriDecision.risk)
    }

    @Test
    fun `sensitiveActionGuard masks otp and pin values in logs while preserving normal choices`() {
        assertTrue(SensitiveActionGuard.shouldMaskInputInLogs("otp", "OTP bata dijiye", "482910"))
        assertTrue(SensitiveActionGuard.shouldMaskInputInLogs("choice", "Enter code", "1234"))
        assertFalse(SensitiveActionGuard.shouldMaskInputInLogs("choice", "Kaunsa flavor chahiye?", "Paneer Tikka"))
    }

    // -------------------------------------------------------------------------
    // MODULE 6: WhatsApp Remote Trigger & Away Auto-Reply Anti-Loop Guards
    // -------------------------------------------------------------------------

    @Test
    fun `whatsapp remote trigger rejects disabled state and group chats`() {
        val disabled = NovaNotificationListener.evaluateRemoteTrigger(
            pkg = "com.whatsapp",
            sender = "Tony Stark",
            messageText = "Spotify pe Kesariya play karo",
            isGroup = false,
            enabled = false,
            trustedSenders = listOf("Tony Stark")
        )
        assertFalse(disabled.shouldDispatch)

        val groupMsg = NovaNotificationListener.evaluateRemoteTrigger(
            pkg = "com.whatsapp",
            sender = "Avengers: Tony Stark",
            messageText = "nova: play Kesariya",
            isGroup = true,
            enabled = true,
            trustedSenders = listOf("Tony Stark")
        )
        assertFalse(groupMsg.shouldDispatch)
        assertTrue(NovaNotificationListener.isLikelyGroupTitle("Avengers (4 messages): Tony Stark"))
        assertFalse(NovaNotificationListener.isLikelyGroupTitle("Tony Stark"))
    }

    @Test
    fun `whatsapp remote trigger honors trusted senders self alias and command prefixes`() {
        val trusted = NovaNotificationListener.evaluateRemoteTrigger(
            pkg = "com.whatsapp",
            sender = "Tony Stark",
            messageText = "Spotify pe shaadi playlist chalao",
            isGroup = false,
            enabled = true,
            trustedSenders = listOf("Tony Stark")
        )
        assertTrue(trusted.shouldDispatch)
        assertEquals("Spotify pe shaadi playlist chalao", trusted.commandText)

        val selfMsg = NovaNotificationListener.evaluateRemoteTrigger(
            pkg = "com.whatsapp",
            sender = "Chandan Saxena",
            messageText = "Arijit Singh play karo",
            isGroup = false,
            enabled = true,
            trustedSenders = listOf("Self"),
            selfUserName = "Chandan Saxena"
        )
        assertTrue(selfMsg.shouldDispatch)

        val prefixMsg = NovaNotificationListener.evaluateRemoteTrigger(
            pkg = "com.whatsapp",
            sender = "Unknown Contact",
            messageText = "nova: Play Tum Hi Ho on Spotify",
            isGroup = false,
            enabled = true,
            trustedSenders = listOf("Tony Stark")
        )
        assertTrue(prefixMsg.shouldDispatch)
        assertEquals("Play Tum Hi Ho on Spotify", prefixMsg.commandText)

        val untrustedNoPrefix = NovaNotificationListener.evaluateRemoteTrigger(
            pkg = "com.whatsapp",
            sender = "Unknown Contact",
            messageText = "Hey what's up?",
            isGroup = false,
            enabled = true,
            trustedSenders = listOf("Tony Stark")
        )
        assertFalse(untrustedNoPrefix.shouldDispatch)

        val hardBlockedPrefix = NovaNotificationListener.evaluateRemoteTrigger(
            pkg = "com.whatsapp",
            sender = "Tony Stark",
            messageText = "nova: transfer money 5000 via bank transfer",
            isGroup = false,
            enabled = true,
            trustedSenders = listOf("Tony Stark")
        )
        assertFalse(hardBlockedPrefix.shouldDispatch)
    }

    @Test
    fun `whatsapp notification listener filters system self and encrypted placeholders`() {
        assertTrue(NovaNotificationListener.isSystemOrSelfNotification("WhatsApp", "Checking for new messages"))
        assertTrue(NovaNotificationListener.isSystemOrSelfNotification("You", "Ok"))
        assertTrue(NovaNotificationListener.isSystemOrSelfNotification("Rahul", "This message was deleted"))
        assertTrue(NovaNotificationListener.isSystemOrSelfNotification("Bank", "Your OTP verification code is 778899"))
        assertFalse(NovaNotificationListener.isSystemOrSelfNotification("Rahul", "Kal shaam ko milte hain"))
    }

    @Test
    fun `whatsapp away auto reply blocks groups loops and enforces 20s cooldown`() {
        val off = NovaNotificationListener.evaluateAwayAutoReply(
            pkg = "com.whatsapp", sender = "Rahul", messageText = "Kahan ho?",
            isGroup = false, allowGroups = false, awayEnabled = false, nowMs = 1_000L
        )
        assertFalse(off.shouldReply)

        val groupBlocked = NovaNotificationListener.evaluateAwayAutoReply(
            pkg = "com.whatsapp", sender = "College Group", messageText = "Hello",
            isGroup = true, allowGroups = false, awayEnabled = true, nowMs = 1_000L
        )
        assertFalse(groupBlocked.shouldReply)

        val botLoopBlocked = NovaNotificationListener.evaluateAwayAutoReply(
            pkg = "com.whatsapp", sender = "Rahul", messageText = "[Nova Auto-Reply] Main abhi busy hoon",
            isGroup = false, allowGroups = false, awayEnabled = true, nowMs = 1_000L
        )
        assertFalse(botLoopBlocked.shouldReply)

        assertTrue(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp", sender = "Rahul", messageText = "Call me",
                isGroup = false, allowGroups = false, awayEnabled = true, nowMs = 10_000L
            ).shouldReply
        )
        NovaNotificationListener.recordAwayReplySent("Rahul", 10_000L)

        // Inside 20s cooldown at t=25_000 -> blocked
        assertFalse(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp", sender = "Rahul", messageText = "Ping again",
                isGroup = false, allowGroups = false, awayEnabled = true, nowMs = 25_000L
            ).shouldReply
        )

        // After 20s cooldown at t=31_000 -> allowed
        assertTrue(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp", sender = "Rahul", messageText = "Ping after cooldown",
                isGroup = false, allowGroups = false, awayEnabled = true, nowMs = 31_000L
            ).shouldReply
        )
    }

    @Test
    fun `whatsapp away auto reply caps at 5 replies per contact per session and resets cleanly`() {
        var ts = 10_000L
        for (i in 1..5) {
            assertTrue(
                NovaNotificationListener.evaluateAwayAutoReply(
                    pkg = "com.whatsapp", sender = "Priya", messageText = "Msg $i",
                    isGroup = false, allowGroups = false, awayEnabled = true, nowMs = ts
                ).shouldReply
            )
            NovaNotificationListener.recordAwayReplySent("Priya", ts)
            ts += 25_000L
        }

        // 6th reply in same session -> blocked even past 20s cooldown
        assertFalse(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp", sender = "Priya", messageText = "Msg 6",
                isGroup = false, allowGroups = false, awayEnabled = true, nowMs = ts
            ).shouldReply
        )

        NovaNotificationListener.resetAwaySessionGuards()
        assertTrue(
            NovaNotificationListener.evaluateAwayAutoReply(
                pkg = "com.whatsapp", sender = "Priya", messageText = "Fresh session",
                isGroup = false, allowGroups = false, awayEnabled = true, nowMs = ts + 1_000L
            ).shouldReply
        )
    }

    @Test
    fun `commandIntentRegistry recognizes whatsapp away mode and remote trigger voice toggles`() {
        assertEquals(
            CommandIntentRegistry.SystemIntent.ENABLE_WHATSAPP_AWAY,
            CommandIntentRegistry.matchSystemIntent("Away mode on karo")?.intent
        )
        assertEquals(
            CommandIntentRegistry.SystemIntent.DISABLE_WHATSAPP_AWAY,
            CommandIntentRegistry.matchSystemIntent("WhatsApp auto reply off karo")?.intent
        )
        assertEquals(
            CommandIntentRegistry.SystemIntent.ENABLE_WHATSAPP_REMOTE,
            CommandIntentRegistry.matchSystemIntent("WhatsApp remote trigger chalu karo")?.intent
        )
        assertEquals(
            CommandIntentRegistry.SystemIntent.DISABLE_WHATSAPP_REMOTE,
            CommandIntentRegistry.matchSystemIntent("Disable remote trigger")?.intent
        )
    }

    // -------------------------------------------------------------------------
    // MODULE 1: AI-First Natural Speech Understanding & Goal Planning
    // -------------------------------------------------------------------------

    @Test
    fun `ai first resolver flags all 6 natural hinglish multi step commands for autopilot`() {
        val prompts = listOf(
            "Mere ghar mein wedding hone wala hai, shaadi ka playlist banao, gaane add karo aur play karo",
            "Mera job chala gaya, Naukri.com par profile dekh kar job apply karo",
            "Tumhe jo pasand hai Swiggy se order karo",
            "WhatsApp pe Avengers group banao aur Tony Stark aur Sheru bhai ko add karo",
            "Instagram kholo, @handle ko follow karo aur pehli 3 reels par comment karo",
            "Play Store se PhonePe install karo aur mere number se login karo"
        )

        for (p in prompts) {
            val parsed = parser.parse(p)
            assertTrue("Expected unified autopilot sentence: $p", NovaOrchestrator.isUnifiedAutopilotSentence(p.lowercase()))
            assertTrue("Expected AI autopilot routing: $p", Resolver.isComplexOrAutopilotIntent(p, parsed, sampleInstalledApps))
            val parts = UltimatePowerHelper.splitChainedCommands(p)
            assertEquals("Unified prompt must not be split into brittle fragments: $p", 1, parts.size)
        }
    }

    @Test
    fun `crisp 1 step local shortcuts stay local instead of triggering autopilot planner`() {
        val shortcuts = listOf(
            "flashlight on karo",
            "5 minute ka timer lagao",
            "wifi band karo"
        )
        for (cmdText in shortcuts) {
            val parsed = parser.parse(cmdText)
            assertFalse(
                "1-step shortcut should stay local: $cmdText (parsed=${parsed.kind})",
                Resolver.isComplexOrAutopilotIntent(cmdText, parsed, sampleInstalledApps)
            )
        }
    }

    @Test
    fun `heuristic autopilot planner handles spotify wedding and naukri job apply prompts`() {
        val spotifyPlan = NovaOrchestrator.buildHeuristicAutopilotPlan(
            "Mere ghar mein wedding hone wala hai, shaadi ka playlist banao, gaane add karo aur play karo",
            sampleInstalledApps
        )
        assertNotNull(spotifyPlan)
        assertEquals("ui_autopilot", spotifyPlan?.mode)
        assertEquals("Spotify", spotifyPlan?.targetApp)
        assertTrue((spotifyPlan?.subGoals?.size ?: 0) >= 3)

        val naukriPlan = NovaOrchestrator.buildHeuristicAutopilotPlan(
            "Mera job chala gaya, Naukri.com par profile dekh kar job apply karo",
            sampleInstalledApps
        )
        assertNotNull(naukriPlan)
        assertEquals("Chrome", naukriPlan?.targetApp)
    }

    @Test
    fun `heuristic autopilot planner handles swiggy whatsapp instagram and play store prompts`() {
        val swiggyPlan = NovaOrchestrator.buildHeuristicAutopilotPlan(
            "Tumhe jo pasand hai Swiggy se order karo",
            sampleInstalledApps
        )
        assertNotNull(swiggyPlan)
        assertEquals("Swiggy", swiggyPlan?.targetApp)
        assertTrue(swiggyPlan!!.subGoals.any { it.contains("Payment Options", ignoreCase = true) })

        val waPlan = NovaOrchestrator.buildHeuristicAutopilotPlan(
            "WhatsApp pe Avengers group banao aur Tony Stark aur Sheru bhai ko add karo",
            sampleInstalledApps
        )
        assertNotNull(waPlan)
        assertEquals("WhatsApp", waPlan?.targetApp)

        val igPlan = NovaOrchestrator.buildHeuristicAutopilotPlan(
            "Instagram kholo, @handle ko follow karo aur pehli 3 reels par comment karo",
            sampleInstalledApps
        )
        assertNotNull(igPlan)
        assertEquals("Instagram", igPlan?.targetApp)

        val playPlan = NovaOrchestrator.buildHeuristicAutopilotPlan(
            "Play Store se PhonePe install karo aur mere number se login karo",
            sampleInstalledApps
        )
        assertNotNull(playPlan)
        assertEquals("Google Play Store", playPlan?.targetApp)
        assertTrue(playPlan!!.subGoals.any { it.contains("OTP", ignoreCase = true) })
    }

    @Test
    fun `hinglishConverter normalizes devanagari swiggy naukri phonepe and play store terms`() {
        val converted = HinglishConverter.toHinglish("स्विगी से ऑर्डर करो और फोनपे प्ले स्टोर से इंस्टॉल करो")
        val lower = converted.lowercase()
        assertTrue("Expected swiggy in: $converted", lower.contains("swiggy"))
        assertTrue("Expected phonepe in: $converted", lower.contains("phonepe"))
        assertTrue("Expected play store in: $converted", lower.contains("play store"))
    }

    @Test
    fun `resolver parseAutopilotPlanJson validates mode resolves installed targetApp and parses subGoals`() {
        val json = JSONObject().apply {
            put("mode", "ui_autopilot")
            put("goal", "Create wedding playlist and play songs")
            put("targetApp", "spotify")
            put("subGoals", JSONArray(listOf("Open Spotify", "Create Wedding Playlist", "Add 5 songs", "Play")))
            put("initialSpeech", "Theek hai, Spotify khol raha hoon.")
        }
        val plan = Resolver.parseAutopilotPlanJson(json, "shaadi playlist banao", sampleInstalledApps)
        assertNotNull(plan)
        assertEquals("ui_autopilot", plan?.mode)
        assertEquals("Spotify", plan?.targetApp)
        assertEquals(4, plan?.subGoals?.size)
        assertEquals("Theek hai, Spotify khol raha hoon.", plan?.initialSpeech)

        val invalidJson = JSONObject().apply {
            put("mode", "unknown_mode")
            put("goal", "test")
        }
        assertNull(Resolver.parseAutopilotPlanJson(invalidJson, "test", sampleInstalledApps))
    }

    @Test
    fun `resolver parseAutopilotPlanJson preserves Play Store and Chrome website fallbacks`() {
        val installJson = JSONObject().apply {
            put("mode", "ui_autopilot")
            put("goal", "Install Zepto app")
            put("targetApp", "Zepto")
            put("subGoals", JSONArray(listOf("Open Play Store", "Install Zepto")))
        }
        val installPlan = Resolver.parseAutopilotPlanJson(installJson, "Play Store se Zepto install karo", sampleInstalledApps)
        assertEquals("Play Store", installPlan?.targetApp)

        val webFallbackJson = JSONObject().apply {
            put("mode", "ui_autopilot")
            put("goal", "Apply on Naukri.com")
            put("targetApp", "NaukriApp")
            put("subGoals", JSONArray(listOf("Open Naukri.com")))
        }
        val fallbackPlan = Resolver.parseAutopilotPlanJson(webFallbackJson, "Naukri.com par job apply karo", sampleInstalledApps)
        assertEquals("Chrome", fallbackPlan?.targetApp)
    }

    @Test
    fun `command model preserves optional autopilotPlan field cleanly`() {
        val plan = AutopilotPlan(
            mode = "ui_autopilot",
            goal = "Order Biryani on Swiggy",
            targetApp = "Swiggy",
            subGoals = listOf("Open Swiggy", "Add Biryani", "Stop at Payment Options"),
            initialSpeech = "Swiggy khol raha hoon."
        )
        val swiggyApp = sampleInstalledApps.first { it.label == "Swiggy" }
        val cmd = Command(
            kind = Kind.AGENT,
            app = swiggyApp,
            query = "Order Biryani on Swiggy",
            heard = "Swiggy se biryani order karo",
            autopilotPlan = plan
        )
        assertEquals(Kind.AGENT, cmd.kind)
        assertEquals(plan, cmd.autopilotPlan)
        assertEquals(3, cmd.autopilotPlan?.subGoals?.size)
    }

    // -------------------------------------------------------------------------
    // MODULE 9 / v18.1 RELIABILITY: ListModels Auto-Discovery, Window Selection & STT
    // -------------------------------------------------------------------------

    @Test
    fun `geminiClient parseAvailableGenerateModels filters generateContent models and prioritizes flash variants`() {
        val sampleModelsJson = JSONObject().apply {
            put(
                "models",
                JSONArray().apply {
                    put(JSONObject().apply {
                        put("name", "models/text-embedding-004")
                        put("supportedGenerationMethods", JSONArray(listOf("embedContent")))
                    })
                    put(JSONObject().apply {
                        put("name", "models/gemini-2.5-flash-image")
                        put("supportedGenerationMethods", JSONArray(listOf("generateContent")))
                    })
                    put(JSONObject().apply {
                        put("name", "models/gemini-3.8-pro")
                        put("supportedGenerationMethods", JSONArray(listOf("generateContent")))
                    })
                    put(JSONObject().apply {
                        put("name", "models/gemini-3.8-flash")
                        put("supportedGenerationMethods", JSONArray(listOf("generateContent")))
                    })
                    put(JSONObject().apply {
                        put("name", "models/gemini-3.5-flash-lite")
                        put("supportedGenerationMethods", JSONArray(listOf("generateContent", "countTokens")))
                    })
                }
            )
        }.toString()

        val ranked = GeminiClient.parseAvailableGenerateModels(sampleModelsJson)
        assertFalse(ranked.contains("text-embedding-004"))
        assertFalse(ranked.contains("gemini-2.5-flash-image"))
        assertTrue(ranked.contains("gemini-3.5-flash-lite"))
        assertTrue(ranked.contains("gemini-3.8-flash"))
        // Flash-Lite / Flash variants rank ahead of Pro for fast Autopilot UI steps
        val liteIdx = ranked.indexOf("gemini-3.5-flash-lite")
        val flashIdx = ranked.indexOf("gemini-3.8-flash")
        val proIdx = ranked.indexOf("gemini-3.8-pro")
        assertTrue(liteIdx in 0 until proIdx)
        assertTrue(flashIdx in 0 until proIdx)
    }

    @Test
    fun `uiScreenMapper selectBestWindowIndex ignores transient audio booster toast over Play Store`() {
        val windows = listOf(
            UiScreenMapper.WindowCandidate(
                packageName = "com.android.vending",
                isApplicationWindow = true,
                isSystemWindow = false,
                isFocused = true,
                isActive = true,
                layer = 5,
                title = "Google Play Store",
                childCount = 12
            ),
            UiScreenMapper.WindowCandidate(
                packageName = "com.oplus.atlas",
                isApplicationWindow = false,
                isSystemWindow = true,
                isFocused = false,
                isActive = false,
                layer = 30,
                title = "Entered Audio booster",
                childCount = 1
            )
        )
        assertEquals(0, UiScreenMapper.selectBestWindowIndex(windows))
    }

    @Test
    fun `uiScreenMapper selectBestWindowIndex still prioritizes real permission dialog`() {
        val windows = listOf(
            UiScreenMapper.WindowCandidate(
                packageName = "com.phonepe.app",
                isApplicationWindow = true,
                isSystemWindow = false,
                isFocused = false,
                isActive = false,
                layer = 5,
                title = "PhonePe",
                childCount = 6
            ),
            UiScreenMapper.WindowCandidate(
                packageName = "com.google.android.permissioncontroller",
                isApplicationWindow = false,
                isSystemWindow = true,
                isFocused = true,
                isActive = true,
                layer = 20,
                title = "Grant Permissions",
                childCount = 4
            )
        )
        assertEquals(1, UiScreenMapper.selectBestWindowIndex(windows))
    }

    @Test
    fun `hinglishConverter repairs google play install STT mistake to Google Pay without breaking Play Store`() {
        assertEquals("Google Pay install karo", HinglishConverter.toHinglish("Google play install karo"))
        assertEquals("Play Store se PhonePe install karo", HinglishConverter.toHinglish("Google Play Store se PhonePe install karo").replace("Google Play Store", "Play Store"))
        assertTrue(HinglishConverter.toHinglish("Google Play Store se Google Pay download karo").contains("Play Store"))
        assertTrue(HinglishConverter.toHinglish("Google Play Store se Google Pay download karo").contains("Google Pay"))
    }

    @Test
    fun `sensitiveActionGuard allows Play Store listings mentioning PhonePe UPI and Google Pay`() {
        val playHome = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "com.android.vending",
            screenTitle = "Google Play",
            screenText = "Google Pay: Secure UPI payment Paytm: Secure UPI Payments Install"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.SAFE, playHome.risk)

        val playPhonePeListing = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "com.android.vending",
            screenTitle = "PhonePe",
            screenText = "PhonePe UPI, Personal Loan App Safe and Fast UPI Transfers Install 57 MB"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.SAFE, playPhonePeListing.risk)

        val playPurchasePrompt = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "com.android.vending",
            screenTitle = "Checkout",
            screenText = "1-tap buy ₹199"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.CHECKOUT_PAYMENT_STOP, playPurchasePrompt.risk)
    }

    @Test
    fun `sensitiveActionGuard allows PhonePe login with UPI marketing banner while blocking dashboard transfers`() {
        val phonePeLoginWithBanner = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "com.phonepe.app",
            screenTitle = "Login",
            screenText = "Safe UPI Transfers Enter 10-digit mobile number Proceed"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.SAFE, phonePeLoginWithBanner.risk)

        val phonePeDashboard = SensitiveActionGuard.evaluateAutopilotScreen(
            packageName = "com.phonepe.app",
            screenTitle = "PhonePe",
            screenText = "Transfer Money To Mobile Number To Bank/UPI Scan any QR Check Bank Balance"
        )
        assertEquals(SensitiveActionGuard.AutopilotScreenRisk.CHECKOUT_PAYMENT_STOP, phonePeDashboard.risk)
    }

    // -------------------------------------------------------------------------
    // MODULE 1 (v18.3 Pro): VoiceIntentRepair Self-Corrections, Phonetics & Deictics
    // -------------------------------------------------------------------------

    @Test
    fun `voiceIntentRepair handles mid sentence self corrections accurately`() {
        val msgFix = VoiceIntentRepair.repair("Rahul ko — nahi nahi, Amit ko message bhejo")
        assertTrue(msgFix.usedSelfCorrection)
        assertEquals("Amit ko message bhejo", msgFix.repaired)

        val foodFix = VoiceIntentRepair.repair("Pizza nahi, Biryani order karo")
        assertTrue(foodFix.usedSelfCorrection)
        assertEquals("Biryani order karo", foodFix.repaired)
        assertTrue(foodFix.badgeText.contains("Fixed:"))

        val alarmFix = VoiceIntentRepair.repair("5 baje — sorry 6 baje ka alarm lagao")
        assertTrue(alarmFix.usedSelfCorrection)
        assertEquals("6 baje ka alarm lagao", alarmFix.repaired)

        val spotifyFix = VoiceIntentRepair.repair("Spotify pe Arijit nahi, mera matlab Diljit ke gaane chalao", sampleInstalledApps)
        assertTrue(spotifyFix.usedSelfCorrection)
        assertEquals("Spotify pe Diljit ke gaane chalao", spotifyFix.repaired)
    }

    @Test
    fun `voiceIntentRepair does not falsely rewrite normal negation commands`() {
        val res = VoiceIntentRepair.repair("Flashlight band mat karo", sampleInstalledApps)
        assertFalse(res.usedSelfCorrection)
        assertEquals("Flashlight band mat karo", res.repaired)
    }

    @Test
    fun `voiceIntentRepair repairs phonetic and STT typos with correction badge`() {
        val songFix = VoiceIntentRepair.repair("Spotify par askey song play karo", sampleInstalledApps)
        assertTrue(songFix.repaired.contains("Ashke"))
        assertTrue(songFix.badgeText.contains("\"askey\" -> \"Ashke\""))

        val appsFix = VoiceIntentRepair.repair(
            "phoenpe, swigi, soptify, naukari, yootube, whatsap, insta",
            sampleInstalledApps
        )
        assertTrue(appsFix.repaired.contains("PhonePe"))
        assertTrue(appsFix.repaired.contains("Swiggy"))
        assertTrue(appsFix.repaired.contains("Spotify"))
        assertTrue(appsFix.repaired.contains("Naukri"))
        assertTrue(appsFix.repaired.contains("YouTube"))
        assertTrue(appsFix.repaired.contains("WhatsApp"))
        assertTrue(appsFix.repaired.contains("Instagram"))
    }

    @Test
    fun `voiceIntentRepair fuzzy matches installed apps and user contacts within levenshtein distance 2`() {
        val customApps = sampleInstalledApps + AppInfo("Zomato", "com.application.zomato")
        val contacts = listOf("Shubham Verma", "Priyanka")

        val appTypo = VoiceIntentRepair.repair("Zomto kholo", customApps, contacts)
        assertTrue("Expected Zomato in: ${appTypo.repaired}", appTypo.repaired.contains("Zomato"))
        assertTrue(appTypo.badgeText.contains("Fixed:"))

        val contactTypo = VoiceIntentRepair.repair("Shubam ko call karo", customApps, contacts)
        assertTrue("Expected Shubham in: ${contactTypo.repaired}", contactTypo.repaired.contains("Shubham"))
    }

    @Test
    fun `voiceIntentRepair flags screen aware deictic commands cleanly`() {
        val deicticPrompts = listOf(
            "isko play karo",
            "is par reply kar do",
            "yeh wala cart mein add karo",
            "upar scroll karo"
        )
        for (p in deicticPrompts) {
            val res = VoiceIntentRepair.repair(p, sampleInstalledApps)
            assertTrue("Expected deictic flag for: $p", res.isDeictic)
            assertTrue("Expected AI routing for deictic command: $p", Resolver.isComplexOrAutopilotIntent(p, parser.parse(p), sampleInstalledApps))
        }
        assertFalse(VoiceIntentRepair.repair("flashlight on karo").isDeictic)
    }

    // -------------------------------------------------------------------------
    // MODULE 4 (v18.3 Pro): Play Store Install Waiter & Replace Cart Confirm
    // -------------------------------------------------------------------------

    @Test
    fun `uiScreenMapper detects Play Store pending download vs ready to open state`() {
        val pendingGraph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.android.vending",
            screenTitle = "PhonePe",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "TEXT", text = "Installing... 74% of 57 MB", bounds = ScreenRect(50, 200, 700, 260)),
                RawUiNode(role = "BUTTON", text = "Cancel", bounds = ScreenRect(600, 300, 980, 400), clickable = true)
            )
        )
        assertTrue(UiScreenMapper.isPlayStoreInstallPending(pendingGraph))
        assertFalse(UiScreenMapper.isPlayStoreReadyToOpen(pendingGraph))

        val readyGraph = UiScreenMapper.buildIndexedGraph(
            packageName = "com.android.vending",
            screenTitle = "PhonePe",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "BUTTON", text = "Uninstall", bounds = ScreenRect(60, 300, 460, 400), clickable = true),
                RawUiNode(role = "BUTTON", text = "Open", bounds = ScreenRect(520, 300, 980, 400), clickable = true)
            )
        )
        assertFalse(UiScreenMapper.isPlayStoreInstallPending(readyGraph))
        assertTrue(UiScreenMapper.isPlayStoreReadyToOpen(readyGraph))
    }

    @Test
    fun `uiScreenMapper detects food delivery Replace Cart dialog Yes node`() {
        val swiggyCartDialog = UiScreenMapper.buildIndexedGraph(
            packageName = "in.swiggy.android",
            screenTitle = "Replace cart item?",
            screenWidth = 1080,
            screenHeight = 2400,
            keyboardVisible = false,
            rawNodes = listOf(
                RawUiNode(role = "TEXT", text = "Replace cart item? Your cart contains dishes from another restaurant.", bounds = ScreenRect(80, 900, 1000, 1040), inDialog = true),
                RawUiNode(role = "BUTTON", text = "No", bounds = ScreenRect(100, 1100, 480, 1200), clickable = true, inDialog = true),
                RawUiNode(role = "BUTTON", text = "Yes", bounds = ScreenRect(540, 1100, 960, 1200), clickable = true, inDialog = true)
            )
        )
        val yesId = UiScreenMapper.findReplaceCartConfirmNodeId(swiggyCartDialog)
        assertNotNull(yesId)
        assertEquals("Yes", swiggyCartDialog.findNode(yesId!!)?.label)
    }

    // -------------------------------------------------------------------------
    // MODULE 7 (v18.3 Pro): Strict 1:1-Only WhatsApp Auto-Reply Group Detection
    // -------------------------------------------------------------------------

    @Test
    fun `whatsapp 3 signal group detector rejects ALL group chat formats cleanly`() {
        // Signal 1: EXTRA_IS_GROUP_CONVERSATION == true
        assertTrue(
            NovaNotificationListener.detectWhatsAppGroupChat(
                title = "Tony Stark",
                sender = "Tony Stark",
                messageText = "Hello",
                extraIsGroupConversation = true
            )
        )
        // Signal 2: EXTRA_CONVERSATION_TITLE differing from sender
        assertTrue(
            NovaNotificationListener.detectWhatsAppGroupChat(
                title = "Tony Stark",
                sender = "Tony Stark",
                messageText = "Hello",
                extraIsGroupConversation = false,
                conversationTitle = "Avengers Squad"
            )
        )
        // Signal 3a: Colon group title "Group: Sender"
        assertTrue(
            NovaNotificationListener.detectWhatsAppGroupChat(
                title = "Avengers: Tony Stark",
                sender = "Avengers: Tony Stark",
                messageText = "Assemble!"
            )
        )
        // Signal 3b: "(N messages)" group format
        assertTrue(
            NovaNotificationListener.detectWhatsAppGroupChat(
                title = "Family (4 messages): Mom",
                sender = "Family (4 messages): Mom",
                messageText = "Dinner ready"
            )
        )
        // Signal 3c: "@" group format "Sender @ Group"
        assertTrue(
            NovaNotificationListener.detectWhatsAppGroupChat(
                title = "Tony @ Avengers",
                sender = "Tony @ Avengers",
                messageText = "On my way"
            )
        )
        // Valid 1:1 personal chat passes
        assertFalse(
            NovaNotificationListener.detectWhatsAppGroupChat(
                title = "Tony Stark",
                sender = "Tony Stark",
                messageText = "Hey call me free hote hi",
                extraIsGroupConversation = false,
                conversationTitle = "Tony Stark"
            )
        )
    }

    @Test
    fun `whatsapp away auto reply strictly rejects group chats even if allowGroups parameter is true`() {
        val groupRejected = NovaNotificationListener.evaluateAwayAutoReply(
            pkg = "com.whatsapp",
            sender = "Avengers",
            messageText = "Meeting at 5",
            isGroup = true,
            allowGroups = true,
            awayEnabled = true,
            nowMs = 50_000L
        )
        assertFalse("Group chats must NEVER get auto-replies even with legacy allowGroups=true", groupRejected.shouldReply)
    }
}
