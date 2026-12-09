package com.nova.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class NovaUnitTests {

    private lateinit var index: AppIndex
    private lateinit var parser: CommandParser

    @Before
    fun setUp() {
        index = AppIndex(null)
        index.setAppsForTest(
            listOf(
                AppInfo("WhatsApp", "com.whatsapp"),
                AppInfo("YouTube", "com.google.android.youtube"),
                AppInfo("Spotify", "com.spotify.music"),
                AppInfo("Roblox", "com.roblox.client"),
                AppInfo("Maps", "com.google.android.apps.maps"),
                AppInfo("Settings", "com.android.settings"),
                AppInfo("Instagram", "com.instagram.android"),
                AppInfo("Free Fire MAX", "com.dts.freefiremax")
            )
        )
        parser = CommandParser(index)
    }

    @Test
    fun testWakeWordsHeyHiOkayNova() {
        assertEquals("", WakeStopDetector.stripWake("Hey Nova"))
        assertEquals("", WakeStopDetector.stripWake("Hi Nova"))
        assertEquals("", WakeStopDetector.stripWake("Okay Nova"))
        assertEquals("", WakeStopDetector.stripWake("Ok Nova"))
        assertEquals("WhatsApp kholo", WakeStopDetector.stripWake("Hey Nova WhatsApp kholo"))
        assertEquals("YouTube par kahani search karo", WakeStopDetector.stripWake("Okay Nova YouTube par kahani search karo"))
        assertEquals("", WakeStopDetector.stripWake("hey nova", isPartial = true))
        assertEquals("", WakeStopDetector.stripWake("hi nova", isPartial = true))
        assertEquals("", WakeStopDetector.stripWake("okay nova", isPartial = true))
        assertNull(WakeStopDetector.stripWake("hello everyone how are you", isPartial = true))
        assertTrue(OpenWakeWordEngine.MULTI_PHRASE_GRAMMAR.contains("hey nova"))
        assertTrue(OpenWakeWordEngine.MULTI_PHRASE_GRAMMAR.contains("hi nova"))
        assertTrue(OpenWakeWordEngine.MULTI_PHRASE_GRAMMAR.contains("okay nova"))
        assertTrue(OpenWakeWordEngine.MULTI_PHRASE_GRAMMAR.contains("hello nova"))
        assertTrue(OpenWakeWordEngine.MULTI_PHRASE_GRAMMAR.contains("\"hello\""))
        assertEquals("", WakeStopDetector.stripWake("Hello Nova"))
        assertNull(WakeStopDetector.stripWake("Hello"))
        assertNull(WakeStopDetector.stripWake("Hello", isPartial = true))
    }

    @Test
    fun testCriticalCreativeIntentRoutingNotYouTube() {
        // Test #9: "Nova kahani sunao" -> STORY (NEVER YouTube!)
        val story = parser.parse("Nova kahani sunao")
        assertEquals(Kind.STORY, story.kind)
        assertNull(story.app)
        assertEquals(AgentType.MAIN_ASSISTANT, MainAssistantAgent.selectAgent(story))

        val story2 = parser.parse("Nova, mujhe ek kahani sunao")
        assertEquals(Kind.STORY, story2.kind)

        // Test #10: "Nova joke sunao" -> JOKE
        val joke = parser.parse("Nova joke sunao")
        assertEquals(Kind.JOKE, joke.kind)
        assertNull(joke.app)

        // Shayari -> SHAYARI
        val shayari = parser.parse("Nova shayari sunao")
        assertEquals(Kind.SHAYARI, shayari.kind)
        assertNull(shayari.app)

        // "Nova gaana chalao" -> PLAY (music service, NOT YouTube search)
        val music = parser.parse("Nova gaana chalao")
        assertEquals(Kind.PLAY, music.kind)
        assertEquals("", music.query)

        // Test #11: "YouTube par kahani search karo" -> SEARCH on YouTube!
        val ytSearch = parser.parse("YouTube par kahani search karo")
        assertEquals(Kind.SEARCH, ytSearch.kind)
        assertEquals("com.google.android.youtube", ytSearch.app?.pkg)
        assertEquals("kahani", ytSearch.query)
    }

    @Test
    fun testUnknownCommandDoesNotRouteToYouTubeOrGoogle() {
        val unknown = parser.parse("aaj mujhe kuch samajh nahi aa raha kya karun")
        assertEquals(Kind.UNKNOWN, unknown.kind)
        assertNotEquals(Kind.SEARCH, unknown.kind)
        assertNotEquals(Kind.PLAY, unknown.kind)
    }

    @Test
    fun testPhase3And4VoiceCommandsAndAgents() {
        val bat = parser.parse("Hey Nova, battery kitni hai?")
        assertEquals(Kind.PHONE_INFO, bat.kind)
        assertEquals("battery", bat.query)
        assertEquals(AgentType.PHONE, MainAssistantAgent.selectAgent(bat))

        val wifi = parser.parse("Nova, Wi-Fi settings kholo")
        assertEquals(Kind.OPEN_SETTINGS, wifi.kind)
        assertEquals("wifi", wifi.query)
        assertEquals(AgentType.PHONE, MainAssistantAgent.selectAgent(wifi))

        val flashOn = parser.parse("Nova, flashlight on karo")
        assertEquals(Kind.FLASHLIGHT, flashOn.kind)
        assertEquals("on", flashOn.query)

        val flashOff = parser.parse("Nova, flashlight band karo")
        assertEquals(Kind.FLASHLIGHT, flashOff.kind)
        assertEquals("off", flashOff.query)

        val rem = parser.parse("Nova, kal subah reminder lagao")
        assertEquals(Kind.REMINDER, rem.kind)
        assertEquals(8, rem.extraHour)
        assertEquals(AgentType.MEMORY, MainAssistantAgent.selectAgent(rem))

        val timer = parser.parse("Nova, 10 minute ka timer lagao")
        assertEquals(Kind.TIMER, timer.kind)
        assertEquals(10, timer.extraMinutes)
        assertEquals(AgentType.MEMORY, MainAssistantAgent.selectAgent(timer))

        val notif = parser.parse("Nova, mere notifications summarize karo")
        assertEquals(Kind.SUMMARIZE_NOTIFICATIONS, notif.kind)
        assertEquals(AgentType.COMMUNICATION, MainAssistantAgent.selectAgent(notif))

        val storage = parser.parse("Nova, mere phone ki storage batao")
        assertEquals(Kind.PHONE_INFO, storage.kind)
        assertEquals("storage", storage.query)

        val ytOpen = parser.parse("Nova, YouTube kholo")
        assertEquals(Kind.OPEN, ytOpen.kind)
        assertEquals("com.google.android.youtube", ytOpen.app?.pkg)

        val weather = parser.parse("Nova, aaj ka weather batao")
        assertEquals(Kind.WEATHER, weather.kind)
        assertEquals(AgentType.TRAVEL, MainAssistantAgent.selectAgent(weather))

        val research = parser.parse("Nova, latest news batao")
        assertEquals(Kind.WEB_RESEARCH, research.kind)
        assertEquals(AgentType.RESEARCH, MainAssistantAgent.selectAgent(research))

        val screen = parser.parse("Nova, screen samjhao")
        assertEquals(Kind.SCREEN_ANALYZE, screen.kind)
        assertEquals(AgentType.SCREEN_UI, MainAssistantAgent.selectAgent(screen))

        val fileQ = parser.parse("Nova, pdf file summarize karo")
        assertEquals(Kind.FILE_ANALYZE, fileQ.kind)
        assertEquals(AgentType.FILE, MainAssistantAgent.selectAgent(fileQ))

        val task = parser.parse("Nova, task add karo physics revision")
        assertEquals(Kind.TASK_MANAGE, task.kind)
        assertEquals(AgentType.MEMORY, MainAssistantAgent.selectAgent(task))
    }

    @Test
    fun testRailRadarTrainFlashcardsMemorySafetyAndMath() {
        val train = parser.parse("Nova, train 12562 ka live status batao")
        assertEquals(Kind.TRAIN_STATUS, train.kind)
        assertEquals("12562", RailRadarHelper.extractTrainNumber(train.query))
        assertEquals(AgentType.TRAVEL, MainAssistantAgent.selectAgent(train))

        val sampleJson = """{"success":true,"data":{"train":{"trainNumber":"12562","trainName":"Swatantrata Senani Exp"},"liveData":{"currentLocation":{"stationName":"Kanpur Central"},"overallDelayMinutes":18,"nextStationName":"Prayagraj Jn","nextStationDeparture":"05:35"}}}"""
        val spoken = RailRadarHelper.parseRailRadarLiveJson(sampleJson, "12562")
        assertNotNull(spoken)
        assertTrue(spoken!!.contains("Kanpur Central"))
        assertTrue(spoken.contains("18 minute late"))

        // Sensitive memory protection
        assertTrue(SmartMemory.isSensitive("Mera password 12345 hai"))
        assertTrue(SmartMemory.isSensitive("UPI PIN 4455 hai"))
        assertFalse(SmartMemory.isSensitive("Mera favourite music app Spotify hai"))

        // Offline math
        assertEquals("60", MathEvaluator.trySolve("25 plus 35 kitna hota hai"))
        assertEquals("12", MathEvaluator.trySolve("square root of 144"))

        // Stop commands & false-stop guards
        assertTrue(WakeStopDetector.isStopCommand("Nova Stop"))
        assertTrue(WakeStopDetector.isStopCommand("Band Karo"))
        assertFalse(WakeStopDetector.isStopCommand("bus stop near me"))
    }

    @Test
    fun testTrainNumberIsRemembered() {
        RailRadarHelper.rememberTrain("19619")
        assertEquals("19619", RailRadarHelper.recentTrainNo())
    }

    @Test
    fun testOpenAiCompatDefaults() {
        assertEquals("openrouter/free", OpenAiCompat.defaultModel(OpenAiCompat.OPENROUTER))
        assertEquals("Grok (xAI)", OpenAiCompat.label(OpenAiCompat.GROK))
        assertTrue(OpenAiCompat.friendly(OpenAiCompat.GROK, "HTTP 401: bad").contains("invalid"))
    }

    @Test
    fun testNovaV8UltimatePowerCommands() {
        val vol = parser.parse("Volume 75 percent karo")
        assertEquals(Kind.DEVICE_ACTION, vol.kind)
        assertEquals("volume_percent", vol.query)
        assertEquals("75", vol.body)

        val bright = parser.parse("Brightness 60 percent karo")
        assertEquals(Kind.DEVICE_ACTION, bright.kind)
        assertEquals("brightness_set", bright.query)
        assertEquals("60", bright.body)

        val ss = parser.parse("Nova screenshot lo")
        assertEquals(Kind.DEVICE_ACTION, ss.kind)
        assertEquals("screenshot", ss.query)

        val nav = parser.parse("Jaipur ka rasta dikhao")
        assertEquals(Kind.NAVIGATE, nav.kind)
        assertEquals("jaipur", nav.query)
        assertEquals(AgentType.TRAVEL, MainAssistantAgent.selectAgent(nav))

        val conv = UltimatePowerHelper.convertUnitsOffline("10 km ko miles me convert karo")
        assertNotNull(conv)
        assertTrue(conv!!.contains("6.21"))

        val note = parser.parse("Note likho kal physics notes lene hain")
        assertEquals(Kind.NOTE, note.kind)
        assertEquals("add", note.query)
        assertEquals(AgentType.MEMORY, MainAssistantAgent.selectAgent(note))

        val chain = UltimatePowerHelper.splitChainedCommands("Flashlight on karo aur volume 80 percent karo aur 5 minute ka timer lagao")
        assertEquals(3, chain.size)
    }

    @Test
    fun testSliderStepSnappingNeverProducesInvalidStep() {
        // 0.62f previously crashed Material3 Slider (stepSize = 0.05f) when opening Settings tab!
        assertEquals(0.60f, Prefs.snapStep05(0.62f, 0.45f, 0.85f), 0.0001f)
        assertEquals(0.65f, Prefs.snapStep05(0.65f, 0.45f, 0.85f), 0.0001f)
        assertEquals(0.45f, Prefs.snapStep05(0.10f, 0.45f, 0.85f), 0.0001f)
        assertEquals(0.85f, Prefs.snapStep05(0.99f, 0.45f, 0.85f), 0.0001f)
        assertEquals(1.05f, Prefs.snapStep05(1.03f, 0.75f, 1.50f), 0.0001f)
        assertEquals(0.75f, Prefs.snapStep05(Float.NaN, 0.75f, 1.50f), 0.0001f)
    }

    @Test
    fun testNovaV9AntiFalseTriggerWakeVerification() {
        // Must accept genuine 2-word wake phrases
        assertEquals("Hello Nova", OpenWakeWordEngine.verifyFullVocabTranscript("hello nova"))
        assertEquals("Hey Nova", OpenWakeWordEngine.verifyFullVocabTranscript("hey nova"))
        assertEquals("Hi Nova", OpenWakeWordEngine.verifyFullVocabTranscript("hi nova"))
        assertEquals("Okay Nova", OpenWakeWordEngine.verifyFullVocabTranscript("okay nova"))
        assertEquals("Hello Nova", OpenWakeWordEngine.verifyFullVocabTranscript("hello noah"))
        assertEquals("Hey Nova", OpenWakeWordEngine.verifyFullVocabTranscript("hey no va"))

        // Must STRICTLY REJECT standalone greetings, Hindi chatter, and long TV/room sentences!
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("hello"))
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("hey"))
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("hi"))
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("okay"))
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("hello bhai"))
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("hello sir kaise ho"))
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("hey there how are you doing today"))
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("hello nova how are you doing today my friend"))
        assertEquals("Hello Nova", OpenWakeWordEngine.verifyFullVocabTranscript("hello nova battery kitni hai"))
        assertEquals("Hey Nova", OpenWakeWordEngine.verifyFullVocabTranscript("hey nova open whatsapp"))
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("kya hua bhai"))
        assertNull(OpenWakeWordEngine.verifyFullVocabTranscript("hello no"))
    }

    @Test
    fun testNovaV9ConnectivityAndSmartTvAndMacrosAndGst() {
        val wifiOff = parser.parse("Wi-Fi off karo")
        assertEquals(Kind.CONNECTIVITY, wifiOff.kind)
        assertEquals("wifi", wifiOff.query)
        assertEquals("off", wifiOff.body)

        val hsOn = parser.parse("Hotspot on karo")
        assertEquals(Kind.CONNECTIVITY, hsOn.kind)
        assertEquals("hotspot", hsOn.query)
        assertEquals("on", hsOn.body)

        val btOff = parser.parse("Bluetooth band karo")
        assertEquals(Kind.CONNECTIVITY, btOff.kind)
        assertEquals("bluetooth", btOff.query)
        assertEquals("off", btOff.body)

        val dataOn = parser.parse("Mobile data on karo")
        assertEquals(Kind.CONNECTIVITY, dataOn.kind)
        assertEquals("mobile_data", dataOn.query)
        assertEquals("on", dataOn.body)

        val tvYt = parser.parse("TV par YouTube kholo")
        assertEquals(Kind.SMART_TV, tvYt.kind)
        assertEquals("open_app", tvYt.query)
        assertEquals("youtube", tvYt.body)

        val tvVol = parser.parse("TV volume 5 badhao")
        assertEquals(Kind.SMART_TV, tvVol.kind)
        assertEquals("vol_up", tvVol.query)
        assertEquals("5", tvVol.body)

        val tvPlay = parser.parse("TV par Arijit Singh chalao")
        assertEquals(Kind.SMART_TV, tvPlay.kind)
        assertEquals("youtube_play", tvPlay.query)
        assertEquals("arijit singh", tvPlay.body)

        val tvOff = parser.parse("Smart TV off karo")
        assertEquals(Kind.SMART_TV, tvOff.kind)
        assertEquals("power_off", tvOff.query)

        val macro = parser.parse("Shortcut banao: raat ka mode matlab wifi off karo aur silent mode")
        assertEquals(Kind.MACRO_SAVE, macro.kind)
        assertEquals("raat ka mode", macro.query)

        val gst = MathEvaluator.trySolve("5000 par 18 percent GST kitna hoga")
        assertNotNull(gst)
        assertTrue(gst!!.contains("5900"))

        val disc = MathEvaluator.trySolve("2000 par 25 percent discount kitna hoga")
        assertNotNull(disc)
        assertTrue(disc!!.contains("1500"))

        // Verify Smart TV ADB RSA-2048 public key binary struct is exact 524 bytes & valid packet checksum
        val kpg = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val kp = kpg.generateKeyPair()
        val pubBin = SmartTvController.buildAdbPublicKeyBinary(kp.public as java.security.interfaces.RSAPublicKey)
        assertEquals(524, pubBin.size)
        val pkt = SmartTvController.buildPacketBytes(0x4e584e43, 0x01000000, 4096, "host::nova".toByteArray())
        assertEquals(24 + 10, pkt.size)
    }

    @Test
    fun testNovaV10OrchestratorAiRouterMemoryWorkflowPdfAndExpenses() {
        // 1) Central Orchestrator: Travel Plan destination extraction & ActionStatus classification
        assertEquals("Jaipur", NovaOrchestrator.extractTravelDestination("Prepare my travel plan for Jaipur"))
        assertEquals("Delhi", NovaOrchestrator.extractTravelDestination("Delhi ka travel plan banao"))
        assertEquals("", NovaOrchestrator.extractTravelDestination("Nova prepare my travel plan"))
        assertEquals(ActionStatus.NEEDS_CONFIRMATION, NovaOrchestrator.classifyOutcome("Call Rahul? Haan ya Nahi bolo."))
        assertEquals(ActionStatus.NEEDS_PERMISSION, NovaOrchestrator.classifyOutcome("Accessibility permission allow karo."))
        assertEquals(ActionStatus.COMPLETED, NovaOrchestrator.classifyOutcome("Flashlight ON kar di hai."))

        // 2) Multi-Provider AI Router: primary + secondary fallback & exponential backoff
        assertEquals(
            listOf(OpenAiCompat.GEMINI, OpenAiCompat.GROK),
            AiRouter.selectProviders(OpenAiCompat.GEMINI, OpenAiCompat.GROK, hasPrimaryKey = true, hasSecondaryKey = true)
        )
        assertEquals(
            listOf(OpenAiCompat.GEMINI),
            AiRouter.selectProviders(OpenAiCompat.GEMINI, "none", hasPrimaryKey = true, hasSecondaryKey = false)
        )
        assertEquals(1200L, AiRouter.backoffDelayMs(0))
        assertEquals(2400L, AiRouter.backoffDelayMs(1))
        assertEquals(4800L, AiRouter.backoffDelayMs(2))

        // 3) SmartMemory: category inference, expiry parsing, duplicate detection
        assertEquals("study", SmartMemory.inferCategory("My physics exam is next month"))
        assertEquals("travel", SmartMemory.inferCategory("Preferred train is 12562"))
        assertTrue(SmartMemory.parseExpiryMs("7 din ke liye yaad rakho", 1000L) > 1000L)
        assertTrue(SmartMemory.isDuplicateText("Mera favourite app Spotify hai", listOf("mera favourite app spotify hai")))
        assertFalse(SmartMemory.isDuplicateText("Mera favourite app YouTube hai", listOf("Mera college Neem Ka Thana me hai")))

        // 4) Workflow Engine: delays, conditions, sensitive-step guard
        assertEquals(3, MacroStore.parseDelaySeconds("wait 3s"))
        assertEquals(5, MacroStore.parseDelaySeconds("delay 5 seconds"))
        assertTrue(MacroStore.evaluateCondition("if battery < 25: battery saver on karo", batteryPct = 18, charging = false, hourOfDay = 14, isOnline = true).first)
        assertFalse(MacroStore.evaluateCondition("if battery < 25: battery saver on karo", batteryPct = 80, charging = false, hourOfDay = 14, isOnline = true).first)
        assertTrue(MacroStore.evaluateCondition("if night: silent mode", batteryPct = 50, charging = false, hourOfDay = 23, isOnline = true).first)
        assertTrue(MacroStore.hasSensitiveStep("wifi off karo aur call Rahul"))
        assertFalse(MacroStore.hasSensitiveStep("wifi off karo aur brightness 20 percent karo"))

        // 5) Multi-Page PDF chunking & evidence selection
        val chunks = listOf(
            FileAssistant.DocChunk("Page 1", "Introduction to Newton laws of motion and inertia."),
            FileAssistant.DocChunk("Page 2", "Thermodynamics first law energy conservation formula."),
            FileAssistant.DocChunk("Page 3", "Optics Snell law refraction index calculation.")
        )
        val pickPage3 = FileAssistant.selectRelevantChunks(chunks, "Explain page 3")
        assertTrue(pickPage3.startsWith("[Page 3]"))
        val pickThermo = FileAssistant.selectRelevantChunks(chunks, "What is thermodynamics formula?")
        assertTrue(pickThermo.startsWith("[Page 2]"))

        // 6) Study Progress spaced revision intervals
        assertEquals(1L, StudyProgressStore.recommendedRevisionDays(55))
        assertEquals(3L, StudyProgressStore.recommendedRevisionDays(78))
        assertEquals(7L, StudyProgressStore.recommendedRevisionDays(92))

        // 7) Diagnostics secret sanitization
        val redacted = NovaDiagnostics.sanitizeDiagnosticText("Failed with AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz and Bearer secret_token_12345")
        assertFalse(redacted.contains("AIzaSy"))
        assertFalse(redacted.contains("secret_token_12345"))
        assertTrue(redacted.contains("[REDACTED_KEY]"))

        // 8) Multi-device Smart TV matching
        val tvs = listOf(TvDevice("Xiaomi Living Room TV", "192.168.1.10"), TvDevice("Bedroom TV", "192.168.1.25"))
        assertEquals("192.168.1.25", SmartTvController.matchDeviceBySpeech(tvs, "Bedroom TV off karo")?.ip)

        // 9) Offline INR Voice Expense Tracker & CommandParser routing
        val exp = ExpenseTrackerStore.parseExpense("250 rupaye kharch kiye chai nashta par")
        assertNotNull(exp)
        assertEquals(250.0, exp!!.amount, 0.01)
        assertEquals("Food", exp.category)

        val expCmd = parser.parse("500 rupaye kharch kiye petrol par")
        assertEquals(Kind.EXPENSE, expCmd.kind)
        val tpCmd = parser.parse("Nova Jaipur ka travel plan banao")
        assertEquals(Kind.TRAVEL_PLAN, tpCmd.kind)
        assertEquals("Jaipur", tpCmd.query)
        val spCmd = parser.parse("Nova mera study progress batao")
        assertEquals(Kind.STUDY_PROGRESS, spCmd.kind)
    }

    @Test
    fun testNovaV11VaultVivaCameraCallDigestAndOverlayParsers() {
        // 1) Multi-File Local RAG Knowledge Base Ranking
        val kbChunks = listOf(
            KbChunkRecord(1L, "Physics_Notes.pdf", "Page 2", "Newton second law states that force equals mass times acceleration F = ma."),
            KbChunkRecord(2L, "Organic_Chemistry.pdf", "Page 5", "Alkanes undergo free radical halogenation in presence of sunlight."),
            KbChunkRecord(3L, "Calculus.pdf", "Page 1", "Derivative of sin x is cos x and chain rule applies to composite functions.")
        )
        val topPhys = KnowledgeBaseStore.rankChunks(kbChunks, "Mere saved physics notes me se Newton second law explain karo", limit = 2)
        assertTrue(topPhys.isNotEmpty())
        assertEquals("Physics_Notes.pdf", topPhys.first().docName)

        val topChem = KnowledgeBaseStore.rankChunks(kbChunks, "Vault me se halogenation alkanes batao", limit = 2)
        assertTrue(topChem.isNotEmpty())
        assertEquals("Organic_Chemistry.pdf", topChem.first().docName)

        // 2) Viva / Interview Mode parsing & offline scoring
        val parsedQs = InterviewVivaManager.parseQuestions(
            "Q: What is Newton first law? | K: inertia, rest, motion\n" +
                "Q: Define work done in physics. | K: force, displacement, cos\n" +
                "Q: What is ohm law? | K: voltage, current, resistance"
        )
        assertNotNull(parsedQs)
        assertEquals(3, parsedQs!!.size)
        val (goodScore, _) = InterviewVivaManager.scoreAnswerOffline(
            "Newton first law defines inertia where a body stays at rest or uniform motion unless an external force acts",
            parsedQs.first()
        )
        assertTrue(goodScore >= 8)
        val (skipScore, _) = InterviewVivaManager.scoreAnswerOffline("pata nahi", parsedQs.first())
        assertTrue(skipScore <= 3)

        // 3) New v11.0 CommandParser intents
        assertEquals(Kind.CAMERA_LENS, parser.parse("Nova ye kya likha hai").kind)
        assertEquals(Kind.CAMERA_LENS, parser.parse("Camera lens kholo").kind)
        assertEquals(Kind.SCREEN_TRANSLATE, parser.parse("Isko translate karo").kind)
        assertEquals(Kind.SCREEN_REPLY, parser.parse("Iska reply draft karo").kind)
        assertEquals(Kind.VIVA_INTERVIEW, parser.parse("Airforce interview practice shuru karo").kind)
        assertEquals(Kind.VIVA_INTERVIEW, parser.parse("Physics viva shuru karo").kind)

        val ansCall = parser.parse("Call uthao")
        assertEquals(Kind.CALL_CONTROL, ansCall.kind)
        assertEquals("answer", ansCall.query)

        val rejCall = parser.parse("Call cut karo")
        assertEquals(Kind.CALL_CONTROL, rejCall.kind)
        assertEquals("reject", rejCall.query)

        assertEquals(Kind.UNREAD_DIGEST, parser.parse("Kis kis ke message aaye hain").kind)
        assertEquals(Kind.KB_SAVE, parser.parse("Is file ko vault me save karo").kind)
        assertEquals(Kind.KB_QUERY, parser.parse("Mere saved notes me se Newton laws explain karo").kind)
        assertEquals(Kind.KB_LIST, parser.parse("Vault files dikhao").kind)
    }


    @Test
    fun testNovaV12UltimateFeatures() {
        // 1) Custom OpenAI-Compatible Provider & Fallback Routing
        assertEquals("Custom / Ollama", OpenAiCompat.label(OpenAiCompat.CUSTOM))
        assertEquals("gpt-4o-mini", OpenAiCompat.defaultModel(OpenAiCompat.CUSTOM))
        assertEquals("https://my.api.com/v1", OpenAiCompat.resolveBaseUrl(OpenAiCompat.CUSTOM, "https://my.api.com/v1/"))
        assertEquals(
            listOf(OpenAiCompat.GEMINI, OpenAiCompat.CUSTOM),
            AiRouter.selectProviders(OpenAiCompat.GEMINI, OpenAiCompat.CUSTOM, hasPrimaryKey = true, hasSecondaryKey = true)
        )

        // 2) Universal Screen Control & Form Filling
        val sbox = parser.parse("Nova, is search box mein MrBeast search karo")
        assertEquals(Kind.DEVICE_ACTION, sbox.kind)
        assertEquals("screen_search_type", sbox.query)
        assertEquals("mrbeast", sbox.body)

        val form = parser.parse("Nova, is form mein mera naam likho Rahul")
        assertEquals(Kind.DEVICE_ACTION, form.kind)
        assertEquals("fill_field", form.query)
        assertEquals("name|rahul", form.body)

        val typeHere = parser.parse("Nova, yahan mera message type karo main aa raha hoon")
        assertEquals(Kind.DEVICE_ACTION, typeHere.kind)
        assertEquals("type_text", typeHere.query)
        assertEquals("main aa raha hoon", typeHere.body)

        assertEquals("next_page", parser.parse("Nova, next page kholo").query)
        assertEquals("screen_copy", parser.parse("copy karo").query)
        assertEquals("screen_paste", parser.parse("paste karo").query)
        assertEquals("screen_select_all", parser.parse("select all").query)
        assertEquals("screen_elements", parser.parse("screen par kya buttons hain").query)

        // 3) Natural Travel Planning ("Nova, mujhe kal Jaipur jaana hai")
        val jaipur = parser.parse("Nova, mujhe kal Jaipur jaana hai")
        assertEquals(Kind.TRAVEL_PLAN, jaipur.kind)
        assertEquals("Jaipur", jaipur.query)
        assertEquals(AgentType.TRAVEL, MainAssistantAgent.selectAgent(jaipur))

        // 4) Shopping List, Habit Tracker & Currency Converter
        val shop = parser.parse("Shopping list me doodh add karo")
        assertEquals(Kind.SHOPPING_LIST, shop.kind)
        assertEquals(AgentType.MEMORY, MainAssistantAgent.selectAgent(shop))

        val habit = parser.parse("Habit add karo morning walk")
        assertEquals(Kind.HABIT_TRACKER, habit.kind)
        assertEquals(AgentType.MEMORY, MainAssistantAgent.selectAgent(habit))

        val cur = parser.parse("100 USD to INR")
        assertEquals(Kind.CURRENCY_CONVERT, cur.kind)
        val curParsed = UltimatePowerHelper.parseCurrencyQuery("50 dollar kitne rupaye hote hain")
        assertNotNull(curParsed)
        assertEquals(50.0, curParsed!!.first, 0.001)
        assertEquals("USD", curParsed.second)
        assertEquals("INR", curParsed.third)

        // 5) Camera Lens OCR, Scene & Front Camera
        val camScene = parser.parse("Nova, camera kholo aur batao saamne kya hai")
        assertEquals(Kind.CAMERA_LENS, camScene.kind)
        assertEquals("rear", camScene.body)
        assertEquals(AgentType.VISION, MainAssistantAgent.selectAgent(camScene))

        val camFront = parser.parse("Front camera lens kholo")
        assertEquals(Kind.CAMERA_LENS, camFront.kind)
        assertEquals("front", camFront.body)
    }

    @Test
    fun testNovaV15TwelveAgentsSevenProvidersStreamingAndRedaction() {
        // 1) All 16 Specialist Agents orchestration (12 core + Web, Image, Video, Coding)
        assertEquals(16, AgentType.values().size)
        assertEquals(AgentType.MAIN_ASSISTANT, MainAssistantAgent.selectAgent(parser.parse("kahani sunao")))
        assertEquals(AgentType.PHONE, MainAssistantAgent.selectAgent(parser.parse("battery kitni hai")))
        assertEquals(AgentType.SCREEN_UI, MainAssistantAgent.selectAgent(parser.parse("is search box mein MrBeast search karo")))
        assertEquals(AgentType.VISION, MainAssistantAgent.selectAgent(parser.parse("camera lens kholo")))
        assertEquals(AgentType.RESEARCH, MainAssistantAgent.selectAgent(parser.parse("latest news batao")))
        assertEquals(AgentType.STUDY, MainAssistantAgent.selectAgent(parser.parse("physics viva shuru karo")))
        assertEquals(AgentType.TRAVEL, MainAssistantAgent.selectAgent(parser.parse("train 12562 status")))
        assertEquals(AgentType.FILE, MainAssistantAgent.selectAgent(parser.parse("vault files dikhao")))
        assertEquals(AgentType.MEMORY, MainAssistantAgent.selectAgent(parser.parse("250 rupaye kharch kiye chai par")))
        assertEquals(AgentType.ECOSYSTEM, MainAssistantAgent.selectAgent(parser.parse("TV par YouTube kholo")))
        assertEquals(AgentType.COMMUNICATION, MainAssistantAgent.selectAgent(parser.parse("kis kis ke message aaye hain")))
        assertEquals(AgentType.AUTOMATION, MainAssistantAgent.selectAgent(parser.parse("focus mode on karo 25 min")))

        // 2) All 6 AI Providers + 3-Tier Primary/Secondary/Tertiary Fallback + Task-Aware Routing
        assertEquals("OpenAI", OpenAiCompat.label(OpenAiCompat.OPENAI))
        assertEquals("Groq", OpenAiCompat.label(OpenAiCompat.GROQ))
        assertEquals("https://api.openai.com/v1", OpenAiCompat.resolveBaseUrl(OpenAiCompat.OPENAI))
        assertEquals("https://api.groq.com/openai/v1", OpenAiCompat.resolveBaseUrl(OpenAiCompat.GROQ))
        assertEquals("llama-3.3-70b-versatile", OpenAiCompat.defaultModel(OpenAiCompat.GROQ))

        val chain3 = AiRouter.selectProviders(
            primary = OpenAiCompat.GEMINI,
            secondary = OpenAiCompat.GROQ,
            tertiary = OpenAiCompat.OPENAI,
            hasPrimaryKey = true,
            hasSecondaryKey = true,
            hasTertiaryKey = true
        )
        assertEquals(listOf(OpenAiCompat.GEMINI, OpenAiCompat.GROQ, OpenAiCompat.OPENAI), chain3)

        val dedupChain = AiRouter.selectProviders(
            primary = OpenAiCompat.GROQ,
            secondary = OpenAiCompat.GROQ,
            tertiary = OpenAiCompat.OPENAI,
            hasPrimaryKey = true,
            hasSecondaryKey = true,
            hasTertiaryKey = true
        )
        assertEquals(listOf(OpenAiCompat.GROQ, OpenAiCompat.OPENAI), dedupChain)

        assertTrue(
            AiRouter.resolveModelForTask(OpenAiCompat.GROQ, "llama-3.3-70b-versatile", AiTaskType.VISION)
                .contains("scout")
        )

        // 3) True Two-Way Streaming: SentenceStreamBuffer & SSE delta parsers
        val emitted = ArrayList<String>()
        val ssb = SentenceStreamBuffer(minSentenceChars = 12) { emitted.add(it) }
        ssb.append("Dr. Sharma ne Rs. ")
        ssb.append("500.50 diya hai. ")
        assertEquals(1, emitted.size)
        assertEquals("Dr. Sharma ne Rs. 500.50 diya hai.", emitted[0])
        ssb.append("Kya haal hai? ")
        assertEquals(2, emitted.size)
        assertEquals("Kya haal hai?", emitted[1])
        ssb.append("Sab badhiya hai")
        ssb.flush()
        assertEquals(3, emitted.size)
        assertEquals("Sab badhiya hai", emitted[2])

        assertEquals(
            "Hello ",
            OpenAiCompat.parseSseDeltaLine("""data: {"choices":[{"delta":{"content":"Hello "}}]}""")
        )
        assertNull(OpenAiCompat.parseSseDeltaLine("data: [DONE]"))
        assertEquals(
            "Namaste!",
            GeminiClient.parseGeminiSseLine("""data: {"candidates":[{"content":{"parts":[{"text":"Namaste!"}]}}]}""")
        )
        assertNull(
            GeminiClient.parseGeminiSseLine("""data: {"candidates":[{"content":{"parts":[{"thought":true,"text":"internal"}]}}]}""")
        )

        // 4) Diagnostics secret sanitization for all 7 provider key formats (incl. sk-ant- Claude)
        val sanitized = NovaDiagnostics.sanitizeDiagnosticText(
            "Keys gsk_AbCdEfGhIjKlMnOpQrStUvWx sk-proj-1234567890abcdefghij and sk-ant-api03-1234567890abcdefghij leaked"
        )
        assertFalse(sanitized.contains("gsk_"))
        assertFalse(sanitized.contains("sk-proj-"))
        assertFalse(sanitized.contains("sk-ant-"))
        assertTrue(sanitized.contains("[REDACTED_KEY]"))
    }

    @Test
    fun testNovaV15UltraClaudeOfflineLlmSyllabusBudgetFocusAndParsers() {
        // 1) Anthropic Claude native provider & SSE content_block_delta parsing
        assertEquals("Claude (Anthropic)", OpenAiCompat.label(OpenAiCompat.CLAUDE))
        assertEquals("https://api.anthropic.com/v1", OpenAiCompat.resolveBaseUrl(OpenAiCompat.CLAUDE))
        assertEquals(
            "Quiet intelligence",
            OpenAiCompat.parseClaudeSseDeltaLine("""data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Quiet intelligence"}}""")
        )
        assertNull(OpenAiCompat.parseClaudeSseDeltaLine("""data: {"type":"message_stop"}"""))

        // 2) Offline Model Manager device RAM/storage safety & deterministic extractive summarizer
        val lowRam = OfflineModelManager.evaluateSafety(
            totalRamBytes = 1500L * 1024L * 1024L,
            availRamBytes = 400L * 1024L * 1024L,
            freeStorageBytes = 4000L * 1024L * 1024L
        )
        assertFalse(lowRam.safeForTiny)
        val highSpec = OfflineModelManager.evaluateSafety(
            totalRamBytes = 8L * 1024L * 1024L * 1024L,
            availRamBytes = 3L * 1024L * 1024L * 1024L,
            freeStorageBytes = 12L * 1024L * 1024L * 1024L
        )
        assertTrue(highSpec.safeForTiny)
        assertTrue(highSpec.safeForMedium)

        val rawDoc = "Nova runs offline wake detection locally on device. The knowledge vault indexes PDF and DOCX files with SQLite FTS5. All API keys stay encrypted inside Android Keystore AES GCM."
        val summary = OfflineModelManager.summarizeOfflineText(rawDoc, 2)
        assertTrue(summary.isNotBlank())
        assertTrue(summary.length <= rawDoc.length)

        // 3) Exam Timetable, Syllabus Tracker & Formula Cheat-Sheet
        assertTrue(ExamSyllabusStore.lookupFormula("ohm's law formula batao")!!.contains("V = I into R"))
        assertTrue(ExamSyllabusStore.lookupFormula("quadratic formula sunao")!!.contains("Quadratic"))
        val syl = SyllabusEntry("Physics", 8, 12)
        assertEquals(66, syl.pct)
        assertNotNull(ExamSyllabusStore.parseDateMs("25 Dec 2027"))
        assertTrue(ExamSyllabusStore.daysRemaining(System.currentTimeMillis() + 3L * 86_400_000L) in 2..4)

        // 4) Expense Budget Alerts (80% warning & 100% alert)
        assertNull(ExpenseTrackerStore.checkBudgetThresholdMessage(500.0, 2000.0, "Food"))
        assertTrue(ExpenseTrackerStore.checkBudgetThresholdMessage(1700.0, 2000.0, "Food")!!.contains("85%"))
        assertTrue(ExpenseTrackerStore.checkBudgetThresholdMessage(2200.0, 2000.0, "Monthly")!!.contains("cross"))

        // 5) Focus Pomodoro duration & all new v15.0 Ultra CommandParser routes
        assertEquals(25, FocusGuardianHelper.parseFocusMinutes("pomodoro focus mode on karo"))
        assertEquals(45, FocusGuardianHelper.parseFocusMinutes("focus mode 45 min chalu karo"))

        val focusCmd = parser.parse("Nova focus mode on karo 45 min")
        assertEquals(Kind.FOCUS_MODE, focusCmd.kind)
        assertEquals("on", focusCmd.query)
        assertEquals(45, focusCmd.extraMinutes)

        assertEquals(Kind.EXAM_SYLLABUS, parser.parse("syllabus Physics 8 out of 12 done").kind)
        assertEquals(Kind.KB_COMPARE, parser.parse("in dono notes ko compare karo").kind)
        assertEquals(Kind.KB_FLASHCARDS, parser.parse("document se flashcards banao").kind)
        assertEquals(Kind.ROUTE_NOTE, parser.parse("route note save karo Delhi -> Jaipur").kind)
        assertEquals(Kind.MISSED_CALL, parser.parse("last missed call kiska tha").kind)
        assertEquals("callback", parser.parse("missed call callback reminder lagao").query)
        assertEquals("summarize", parser.parse("mere notes summarize karo").query)

        // Zero hardcoded personal name in fill_field
        val fill = parser.parse("is form mein mera naam likho")
        assertEquals(Kind.DEVICE_ACTION, fill.kind)
        assertFalse(fill.body.contains("Chandan", ignoreCase = true))
        assertTrue(fill.body.contains("USER_PROFILE_NAME"))
    }

    @Test
    fun testNextGenAutonomousStudiosOrchestratorDocsAndCoding() {
        // 1) Multi-Step Autonomous Orchestrator Planning
        val imgUploadPlan = NovaOrchestrator.detectMultiStepPlan("Generate a realistic car image and upload it to my website https://example.com")
        assertEquals(2, imgUploadPlan.size)
        assertEquals(AgentType.IMAGE, imgUploadPlan[0].agent)
        assertEquals(AgentType.WEB, imgUploadPlan[1].agent)
        assertEquals("https://example.com", NovaOrchestrator.extractWebsiteTarget("upload to https://example.com"))
        assertEquals(ImageStudioManager.StudioPreset.LOGO, NovaOrchestrator.detectImagePreset("design a minimalist logo"))

        val researchPdfPlan = NovaOrchestrator.detectMultiStepPlan("deep research on electric vehicles and create a pdf report")
        assertEquals(2, researchPdfPlan.size)
        assertEquals(AgentType.RESEARCH, researchPdfPlan[0].agent)
        assertEquals(AgentType.FILE, researchPdfPlan[1].agent)

        val videoPlan = NovaOrchestrator.detectMultiStepPlan("create video script and srt subtitles on AI")
        assertEquals(2, videoPlan.size)
        assertEquals(AgentType.VIDEO, videoPlan[0].agent)

        // 2) CommandParser Next-Gen Routing without breaking existing intents
        assertEquals(Kind.IMAGE_GEN, parser.parse("Nova, generate a realistic car image").kind)
        assertEquals(Kind.VIDEO_STUDIO, parser.parse("write a video script on solar energy").kind)
        assertEquals(Kind.WEB_AUTOMATE, parser.parse("open website https://github.com and read content").kind)
        assertEquals(Kind.DOC_GENERATE, parser.parse("create docx summary for physics notes").kind)
        assertEquals(Kind.CODING, parser.parse("coding agent write python code for sorting").kind)
        assertEquals(Kind.DEEP_RESEARCH, parser.parse("deep research on quantum computing").kind)
        assertEquals(Kind.STORY, parser.parse("Nova kahani sunao").kind)
        assertEquals(Kind.SEARCH, parser.parse("YouTube par kahani search karo").kind)

        // 3) Document Generator OOXML Archive Integrity (DOCX / XLSX / PPTX / MD / TXT)
        fun zipEntries(bytes: ByteArray): Set<String> {
            val entries = HashSet<String>()
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    entries.add(e.name)
                    z.closeEntry()
                    e = z.nextEntry
                }
            }
            return entries
        }

        val docxEntries = zipEntries(DocumentGenerator.buildDocxBytes("Nova Report", "Line 1\nLine 2"))
        assertTrue("word/document.xml" in docxEntries)
        assertTrue("[Content_Types].xml" in docxEntries)

        val xlsxRows = DocumentGenerator.parseRowsForSheet("Item | Cost\nTea | 20\nLunch | 150.5")
        assertEquals(3, xlsxRows.size)
        val xlsxEntries = zipEntries(DocumentGenerator.buildXlsxBytes("Expenses", xlsxRows))
        assertTrue("xl/workbook.xml" in xlsxEntries)
        assertTrue("xl/worksheets/sheet1.xml" in xlsxEntries)
        assertTrue("xl/sharedStrings.xml" in xlsxEntries)

        val slides = DocumentGenerator.parseSlidesForDeck("Nova Deck", "Slide 1\n- Point A\n---\nSlide 2\n- Point B")
        assertEquals(2, slides.size)
        val pptxEntries = zipEntries(DocumentGenerator.buildPptxBytes("Nova Deck", slides))
        assertTrue("ppt/presentation.xml" in pptxEntries)
        assertTrue("ppt/slides/slide1.xml" in pptxEntries)
        assertTrue("ppt/slides/slide2.xml" in pptxEntries)

        assertTrue(DocumentGenerator.buildMarkdownText("Title", "Body").startsWith("# Title"))

        // 4) Coding Agent Static Verifier & GitHub Slug Extractor
        assertTrue(CodingAgentHelper.verifyCodeSyntax("fun hi() { println(\"ok\") }").ok)
        assertFalse(CodingAgentHelper.verifyCodeSyntax("fun bad() { println(\"oops\"").ok)
        assertTrue(CodingAgentHelper.verifyCodeSyntax("""{"a":1,"b":[2,3]}""", "json").ok)
        assertFalse(CodingAgentHelper.verifyCodeSyntax("val key = \"ghp_1234567890abcdefghijklmnop\"").ok)
        assertEquals("chandansaxena0/nova", CodingAgentHelper.extractRepoSlug("check https://github.com/chandansaxena0/nova workflow"))

        // 5) Video Subtitles (.srt / .vtt), Image Prompt Builder, Web URL Normalization & Diagnostics Redaction
        val srt = VideoStudioManager.buildSrtFromText("First sentence here. Second sentence here.")
        assertTrue(srt.contains("00:00:00,000 -->"))
        assertTrue(VideoStudioManager.buildVttFromSrt(srt).startsWith("WEBVTT"))
        assertTrue(ImageStudioManager.buildPromptWithPreset("red sports car", ImageStudioManager.StudioPreset.REALISTIC).contains("Photorealistic"))
        assertEquals("https://example.com", WebAgentActivity.normalizeTargetUrl("example.com"))
        assertTrue(WebAgentActivity.normalizeTargetUrl("latest ai tools").contains("duckduckgo.com/?q="))
        val redacted = NovaDiagnostics.sanitizeDiagnosticText("Token ghp_abcdefghijklmnopqrstuvwxyz123456 and hf_abcdefghijklmnopqrstuvwxyz")
        assertFalse(redacted.contains("ghp_"))
        assertFalse(redacted.contains("hf_"))
    }

    @Test
    fun testCrossAppOrchestrationAdBypassAndContacts() {
        // 1) Video 1 pattern: messy Hinglish multi-task (Outlook sick-leave email + Karan Aujla song)
        val multiOutlookMusic = NovaOrchestrator.detectMultiStepPlan(
            "Kal main office nahi ja sakta to mere manager Adarsh Agnihotri ko ek sick leave ka email bhej do Outlook mein aur Karan Aujla ka gaana baja do"
        )
        assertEquals(2, multiOutlookMusic.size)
        assertEquals("run_sub_command", multiOutlookMusic[0].action)
        assertTrue(multiOutlookMusic[0].input.contains("Karan Aujla", ignoreCase = true))
        assertEquals(AgentType.SCREEN_UI, multiOutlookMusic[1].agent)
        assertEquals("cross_app_ui", multiOutlookMusic[1].action)
        assertTrue(multiOutlookMusic[1].input.startsWith("app=Outlook||goal="))

        // 2) Video 2 / A3 pattern: Named creation app (Meta AI) -> destination platform (WhatsApp)
        val metaToWa = NovaOrchestrator.detectMultiStepPlan(
            "Meta AI par haathi ki ek realistic photo banao aur WhatsApp par Adarsh ko bhej do"
        )
        assertEquals(1, metaToWa.size)
        assertEquals("cross_app_ui", metaToWa[0].action)
        assertTrue(metaToWa[0].input.startsWith("app=Meta AI||goal="))
        assertTrue(metaToWa[0].input.contains("WhatsApp"))

        // 3) A3 pattern: Named website creation -> Web Agent
        val webCreateToIg = NovaOrchestrator.detectMultiStepPlan(
            "chatgpt.com par cyberpunk car logo banao aur Instagram par Rahul ko bhejo"
        )
        assertEquals(1, webCreateToIg.size)
        assertEquals(AgentType.WEB, webCreateToIg[0].agent)
        assertEquals("autonomous_web_task", webCreateToIg[0].action)
        assertTrue(webCreateToIg[0].input.startsWith("url=https://chatgpt.com||goal="))

        // 4) No creation app named -> built-in Image Studio -> cross-app Telegram share
        val studioToTg = NovaOrchestrator.detectMultiStepPlan(
            "Ek cute elephant ki image banao aur Telegram par Adarsh ko bhej do"
        )
        assertEquals(2, studioToTg.size)
        assertEquals(AgentType.IMAGE, studioToTg[0].agent)
        assertEquals("share_image_cross_app", studioToTg[1].action)
        assertTrue(studioToTg[1].input.startsWith("app=Telegram||goal="))

        // 5) Payment/UPI requests stay out of auto-orchestration
        assertTrue(NovaOrchestrator.detectMultiStepPlan("Paytm se 500 bhejo").isEmpty())

        // 6) Smart Ad-Skip & Dismiss detection
        assertTrue(NovaAccessibility.isAdOrDismissLabel("Skip Ad"))
        assertTrue(NovaAccessibility.isAdOrDismissLabel("No thanks"))
        assertTrue(NovaAccessibility.isAdOrDismissLabel("", "com.demo:id/interstitial_close"))
        assertFalse(NovaAccessibility.isAdOrDismissLabel("Send"))
        assertFalse(NovaAccessibility.isAdOrDismissLabel("Reply"))

        // 7) Pre-resolved Contact Email candidate extraction & fuzzy matching
        val candidates = Contacts.extractNameCandidates("Outlook me manager Adarsh Agnihotri ko sick leave email bhejo")
        assertTrue(candidates.any { it.contains("adarsh agnihotri") })
        assertTrue(Contacts.scoreNameMatch("adarsh", "Adarsh Agnihotri") >= 0.85)
        assertTrue(Contacts.scoreNameMatch("adarsh agnihotri", "Adarsh Agnihotri") >= 0.99)
        assertTrue(Contacts.scoreNameMatch("rahul", "Adarsh Agnihotri") < 0.50)

        // 8) v16.2 Phone Screen-Recording Fixes: Single-Step Cross-App Creation, Phonetic Normalization & Google Photos Guard
        val geminiBanane = NovaOrchestrator.detectMultiStepPlan("Gemini ko photo banane lie to")
        assertEquals(1, geminiBanane.size)
        assertEquals("cross_app_ui", geminiBanane[0].action)
        assertTrue(geminiBanane[0].input.startsWith("app=Gemini||goal="))

        val geminiCar = NovaOrchestrator.detectMultiStepPlan("Gemini se ek car ke photo bnao")
        assertEquals(1, geminiCar.size)
        assertEquals("cross_app_ui", geminiCar[0].action)
        assertTrue(geminiCar[0].input.startsWith("app=Gemini||goal="))

        val metaPhonetic = NovaOrchestrator.detectMultiStepPlan("main aise kar ke photo bnao")
        assertEquals(1, metaPhonetic.size)
        assertEquals("cross_app_ui", metaPhonetic[0].action)
        assertTrue(metaPhonetic[0].input.startsWith("app=Meta AI||goal="))

        val fallbackPrompt = NovaOrchestrator.buildFallbackVisualPrompt("Gemini se ek car ke photo banao")
        assertTrue(fallbackPrompt.startsWith("Generate"))
        assertTrue(fallbackPrompt.contains("car", ignoreCase = true))

        val deviceIdx = AppIndex(null).apply {
            setAppsForTest(
                listOf(
                    AppInfo("Gemini", "com.google.android.apps.bard"),
                    AppInfo("Photos", "com.google.android.apps.photos"),
                    AppInfo("WhatsApp", "com.whatsapp")
                )
            )
        }
        val deviceParser = CommandParser(deviceIdx)
        val geminiAgentCmd = deviceParser.parse("Gemini se ek car ke photo bnao")
        assertEquals(Kind.AGENT, geminiAgentCmd.kind)
        assertNotEquals(Kind.SEARCH, geminiAgentCmd.kind)

        val studioCmd = deviceParser.parse("ek car ki photo bnao")
        assertEquals(Kind.IMAGE_GEN, studioCmd.kind)

        val openPhotosCmd = deviceParser.parse("Photos kholo")
        assertEquals(Kind.OPEN, openPhotosCmd.kind)
        assertEquals("com.google.android.apps.photos", openPhotosCmd.app?.pkg)

        // 9) v16.3 Sticky Cancellation Reset, Partial Prefix Merge, "kar"->"car", & Universal Installed App Tasking
        AiRouter.cancelActiveRequest()
        assertTrue(AiRouter.isCancelled())
        AiRouter.resetCancellation()
        assertFalse(AiRouter.isCancelled())

        val mergedSpeech = NovaOrchestrator.mergePartialAppPrefix("Gemini", "Ek kar ki photo bnao")
        assertTrue(mergedSpeech.startsWith("Gemini par"))
        val mergedPlan = NovaOrchestrator.detectMultiStepPlan(mergedSpeech)
        assertEquals(1, mergedPlan.size)
        assertTrue(mergedPlan[0].input.startsWith("app=Gemini||goal="))

        val normCar = NovaOrchestrator.normalizeCreationSpeech("Gemini per Ek kar ki photo bnao")
        assertTrue(normCar.contains("car ki photo", ignoreCase = true))
        val normHindiVerb = NovaOrchestrator.normalizeCreationSpeech("Instagram par comment kar ke post share karo")
        assertFalse(normHindiVerb.contains("car", ignoreCase = true))

        val customApps = listOf(
            AppInfo("Picsart", "com.picsart.studio"),
            AppInfo("WhatsApp", "com.whatsapp"),
            AppInfo("Photos", "com.google.android.apps.photos")
        )
        val picsartPlan = NovaOrchestrator.detectMultiStepPlan(
            "Picsart par neon sports bike ki photo banao aur WhatsApp par Adarsh ko bhej do",
            customApps
        )
        assertEquals(1, picsartPlan.size)
        assertEquals("cross_app_ui", picsartPlan[0].action)
        assertTrue(picsartPlan[0].input.startsWith("app=Picsart||goal="))

        val igDmPlan = NovaOrchestrator.detectMultiStepPlan(
            "Instagram par Rahul ko message bhejo ki main 5 min me aa raha hoon",
            customApps
        )
        assertEquals(1, igDmPlan.size)
        assertEquals("cross_app_ui", igDmPlan[0].action)
        assertTrue(igDmPlan[0].input.startsWith("app=Instagram||goal="))

        // 10) v16.4 Get API Key developer URLs & state independence
        assertEquals("https://aistudio.google.com/app/apikey", OpenAiCompat.apiKeyPageUrl(OpenAiCompat.GEMINI))
        assertEquals("https://openrouter.ai/keys", OpenAiCompat.apiKeyPageUrl(OpenAiCompat.OPENROUTER))
        assertNull(OpenAiCompat.apiKeyPageUrl(OpenAiCompat.CUSTOM))

        NovaState.setOverlayGlow(false)
        NovaState.postConfirmBubble("Test Confirm", "Detail", onConfirm = {}, onCancel = {})
        assertFalse(NovaState.overlayGlowActive)
        NovaState.clearBubble()
    }
}
