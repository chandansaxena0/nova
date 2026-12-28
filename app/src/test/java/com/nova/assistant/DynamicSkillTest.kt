package com.nova.assistant

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Isolated JVM unit tests for the Dynamic Skill & Rule Registry:
 *   - NovaConfig validation & secret/echo-lock protection
 *   - DynamicSkillStore JSON persistence, StateFlow reactivity & strict validation
 *   - DynamicSkillTools (create/list/toggle/delete + schemas + Hinglish confirmations)
 *   - DynamicSkillRunner trigger matching, coroutine sequential execution,
 *     disabled skill skipping, confirmation gates, timeout & "ruko"/"cancel" support
 */
class DynamicSkillTest {

    private lateinit var tempDir: File
    private lateinit var store: DynamicSkillStore

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("nova_dynamic_skills_test").toFile()
        store = DynamicSkillStore(tempDir)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun testSkillCreationJsonPersistenceReloadAndTriggerMatching() {
        val steps = listOf(
            JSONObject().put("type", "SPEAK").put("params", JSONObject().put("text", "Study Mode active kar raha hoon.")),
            JSONObject().put("type", "UPDATE_CONFIG").put("params", JSONObject().put("key", "focus_mode").put("value", "true")),
            JSONObject().put("type", "WAIT").put("params", JSONObject().put("seconds", "2"))
        )

        val toolRes = DynamicSkillTools.createDynamicSkill(
            store = store,
            name = "Study Mode",
            triggerPhrases = listOf("Study Mode", "Padhai shuru karo"),
            rawSteps = steps,
            requiresConfirmation = false
        )

        assertTrue(toolRes.ok)
        assertFalse(toolRes.requiresConfirmation)
        val saved = toolRes.skill!!
        assertEquals("study-mode", saved.id)
        assertTrue(saved.enabled)
        assertEquals(3, saved.steps.size)
        assertEquals(1, store.skillsFlow.value.size)

        // Verify JSON file persisted on disk and reloads identically
        val file = File(tempDir, DynamicSkillStore.FILE_NAME)
        assertTrue(file.exists())
        val reloaded = DynamicSkillStore(tempDir)
        assertEquals(1, reloaded.all().size)
        assertEquals("Study Mode", reloaded.all().first().name)
        assertEquals(listOf("Study Mode", "Padhai shuru karo"), reloaded.all().first().triggerPhrases)

        // Trigger matching: case-insensitive, wake prefix stripped, polite suffix & fuzzy match
        assertEquals(saved.id, DynamicSkillRunner.findMatch(reloaded.all(), "Hey Nova study mode")?.id)
        assertEquals(saved.id, DynamicSkillRunner.findMatch(reloaded.all(), "padhai shuru karo")?.id)
        assertEquals(saved.id, DynamicSkillRunner.findMatch(reloaded.all(), "study mode chalu karo")?.id)
    }

    @Test
    fun testRejectsNonWhitelistedStepsEmptyTriggersOver10StepsAndHttpUrls() {
        // 1. Non-whitelisted step type
        val badType = DynamicSkillTools.createDynamicSkill(
            store = store,
            name = "Shell Hack",
            triggerPhrases = listOf("run shell"),
            rawSteps = listOf(JSONObject().put("type", "SHELL_EXEC").put("params", JSONObject().put("text", "rm -rf")))
        )
        assertFalse(badType.ok)
        assertTrue(store.all().isEmpty())

        // 2. Empty triggers
        val emptyTrig = DynamicSkillTools.createDynamicSkill(
            store = store,
            name = "No Triggers",
            triggerPhrases = listOf("   ", ""),
            rawSteps = listOf(JSONObject().put("type", "SPEAK").put("params", JSONObject().put("text", "Hi")))
        )
        assertFalse(emptyTrig.ok)

        // 3. > 10 steps rejected
        val elevenSteps = (1..11).map { idx ->
            JSONObject().put("type", "SPEAK").put("params", JSONObject().put("text", "Step $idx"))
        }
        val tooMany = DynamicSkillTools.createDynamicSkill(
            store = store,
            name = "Eleven Steps",
            triggerPhrases = listOf("eleven steps"),
            rawSteps = elevenSteps
        )
        assertFalse(tooMany.ok)

        // 4. http:// URL rejected (https:// required)
        val httpStep = DynamicSkillTools.createDynamicSkill(
            store = store,
            name = "Insecure Fetch",
            triggerPhrases = listOf("fetch http"),
            rawSteps = listOf(
                JSONObject().put("type", "HTTP_GET_SUMMARY").put("params", JSONObject().put("url", "http://example.com/news"))
            )
        )
        assertFalse(httpStep.ok)

        // 5. Loopback/private URL rejected
        val localStep = DynamicSkillTools.createDynamicSkill(
            store = store,
            name = "Local Fetch",
            triggerPhrases = listOf("fetch local"),
            rawSteps = listOf(
                JSONObject().put("type", "HTTP_GET_SUMMARY").put("params", JSONObject().put("url", "https://127.0.0.1/status"))
            )
        )
        assertFalse(localStep.ok)

        // 6. Sensitive / banking / UPI / OTP skills blocked via SensitiveActionGuard
        val sensitiveSkill = DynamicSkillTools.createDynamicSkill(
            store = store,
            name = "Auto Pay",
            triggerPhrases = listOf("upi pin enter karo"),
            rawSteps = listOf(JSONObject().put("type", "SPEAK").put("params", JSONObject().put("text", "Entering UPI PIN")))
        )
        assertFalse(sensitiveSkill.ok)

        // 7. NovaConfig blocks API keys / secrets / wake echo keys
        assertFalse(NovaConfig.validate("gemini_key", "AIzaTest").ok)
        assertFalse(NovaConfig.validate("wake_echo_lock", "false").ok)
        assertFalse(NovaConfig.validate("reply_language", "klingon").ok)
        assertTrue(NovaConfig.validate("tts_speed", "1.25").ok)
    }

    @Test
    fun testConfirmationAutomaticallyEnforcedOnWhatsappAndHttpGetSummary() {
        // WHATSAPP_PREPARE_REPLY forces requiresConfirmation = true & save confirmation prompt
        val waArgs = JSONObject()
            .put("name", "Quick Mom Reply")
            .put("triggerPhrases", JSONArray().put("mom ko reply ready karo"))
            .put(
                "steps",
                JSONArray().put(
                    JSONObject()
                        .put("type", "APP_ACTION")
                        .put(
                            "params",
                            JSONObject()
                                .put("action", "WHATSAPP_PREPARE_REPLY")
                                .put("target", "Mom")
                                .put("text", "Abhi ghar aa raha hoon")
                        )
                )
            )
            .put("requiresConfirmation", false)

        val waPending = DynamicSkillTools.executeToolCall(store, DynamicSkillTools.TOOL_CREATE, waArgs, confirmed = false)
        assertTrue(waPending.ok)
        assertTrue(waPending.requiresConfirmation)
        assertEquals(
            "Confirm karu: 'Quick Mom Reply' feature save kar du? (Trigger: mom ko reply ready karo)",
            waPending.confirmationPrompt
        )
        assertNotNull(waPending.skill)
        assertTrue(waPending.skill!!.requiresConfirmation)
        assertTrue(store.all().isEmpty())

        // Confirmed save commits with requiresConfirmation still strictly true
        val waSaved = DynamicSkillTools.executeToolCall(store, DynamicSkillTools.TOOL_CREATE, waArgs, confirmed = true)
        assertTrue(waSaved.ok)
        assertTrue(waSaved.skill!!.requiresConfirmation)
        assertEquals(1, store.all().size)

        // WhatsApp Group target strictly blocked (1:1 ask-first only)
        val waGroupRes = DynamicSkillTools.createDynamicSkill(
            store = store,
            name = "Group Blast",
            triggerPhrases = listOf("group reply"),
            rawSteps = listOf(
                JSONObject()
                    .put("type", "APP_ACTION")
                    .put("params", JSONObject().put("action", "WHATSAPP_PREPARE_REPLY").put("target", "College Group").put("text", "Hi"))
            ),
            confirmed = true
        )
        assertFalse(waGroupRes.ok)

        // HTTP_GET_SUMMARY enforces requiresConfirmation = true even when caller passes false
        val httpArgs = JSONObject()
            .put("name", "Tech Briefing")
            .put("triggerPhrases", JSONArray().put("tech news sunao"))
            .put(
                "steps",
                JSONArray().put(
                    JSONObject()
                        .put("type", "HTTP_GET_SUMMARY")
                        .put("params", JSONObject().put("url", "https://example.org/tech").put("prompt", "Top 2 headlines"))
                )
            )
            .put("requiresConfirmation", false)

        val httpPending = DynamicSkillTools.executeToolCall(store, DynamicSkillTools.TOOL_CREATE, httpArgs, confirmed = false)
        assertTrue(httpPending.ok)
        assertTrue(httpPending.requiresConfirmation)
        assertEquals(
            "Confirm karu: 'Tech Briefing' feature save kar du? (Trigger: tech news sunao)",
            httpPending.confirmationPrompt
        )
        assertTrue(httpPending.skill!!.requiresConfirmation)
    }

    @Test
    fun testMultiStepSpeakAndUpdateConfigExecutionOrderAndEnabledToggle() = runBlocking {
        val saveOutcome = store.saveValidated(
            name = "Study Mode",
            triggerPhrases = listOf("study mode"),
            rawSteps = listOf(
                JSONObject().put("type", "SPEAK").put("params", JSONObject().put("text", "Phone silent aur focus mode ON.")),
                JSONObject().put("type", "UPDATE_CONFIG").put("params", JSONObject().put("key", "focus_mode").put("value", "true")),
                JSONObject().put("type", "UPDATE_CONFIG").put("params", JSONObject().put("key", "spoken_cadence").put("value", "brisk"))
            )
        )
        assertTrue(saveOutcome.ok)
        val skill = saveOutcome.skill!!

        val executionTrace = mutableListOf<String>()
        val fakeEnv = object : SkillExecutionEnvironment {
            override fun speak(text: String): String {
                executionTrace.add("SPEAK:$text")
                return text
            }

            override fun updateConfig(key: String, value: String): NovaConfig.ConfigValidationResult {
                val res = NovaConfig.validate(key, value)
                if (res.ok) executionTrace.add("CONFIG:${res.normalizedKey}=${res.normalizedValue}")
                return res
            }

            override fun httpGetSummary(url: String, prompt: String): String = "summary"

            override fun runAppAction(action: SafeAppAction, target: String, extraText: String): String = "action"
        }

        val runRes = DynamicSkillRunner.runSkill(skill, fakeEnv)
        assertEquals(SkillRunStatus.COMPLETED, runRes.status)
        assertTrue(runRes.message.contains("Done, Study Mode chalu ho gaya."))
        assertEquals(
            listOf(
                "SPEAK:Phone silent aur focus mode ON.",
                "CONFIG:focus_mode=true",
                "CONFIG:spoken_cadence=brisk"
            ),
            executionTrace
        )

        // Toggle OFF via DynamicSkillTools -> findMatch returns null & runner blocks execution
        val toggleOff = DynamicSkillTools.toggleDynamicSkill(store, "study-mode", enabled = false)
        assertTrue(toggleOff.ok)
        assertFalse(toggleOff.skill!!.enabled)
        assertNull(DynamicSkillRunner.findMatch(store.all(), "study mode"))

        val disabledRun = DynamicSkillRunner.runSkill(toggleOff.skill!!, fakeEnv)
        assertEquals(SkillRunStatus.BLOCKED, disabledRun.status)
        assertEquals(3, executionTrace.size) // No new steps ran

        // Toggle back ON -> matches again
        val toggleOn = DynamicSkillTools.toggleDynamicSkill(store, "study-mode", enabled = true)
        assertTrue(toggleOn.ok)
        assertTrue(toggleOn.skill!!.enabled)
        assertEquals("study-mode", DynamicSkillRunner.findMatch(store.all(), "Study Mode")?.id)

        // List & Delete tools
        val listed = DynamicSkillTools.listDynamicSkills(store)
        assertTrue(listed.ok)
        assertEquals(1, listed.skills.size)

        val delAsk = DynamicSkillTools.deleteDynamicSkill(store, "study-mode", confirmed = false)
        assertTrue(delAsk.ok)
        assertTrue(delAsk.requiresConfirmation)
        assertEquals(1, store.all().size)

        val delDone = DynamicSkillTools.deleteDynamicSkill(store, "study-mode", confirmed = true)
        assertTrue(delDone.ok)
        assertEquals(0, store.all().size)
    }

    @Test
    fun testRunnerConfirmationPauseAndCancelPhraseAndToolSchemas() = runBlocking {
        val waSkill = DynamicSkill(
            id = "wa-reply-test",
            name = "Reply Dost",
            triggerPhrases = listOf("dost ko reply"),
            steps = listOf(
                SkillStep.appAction(SafeAppAction.WHATSAPP_PREPARE_REPLY, target = "Rahul", extraText = "5 min me call karta hoon")
            ),
            enabled = true,
            requiresConfirmation = true
        )
        store.save(waSkill)

        var actionInvoked = false
        val fakeEnv = object : SkillExecutionEnvironment {
            override fun speak(text: String) = text
            override fun updateConfig(key: String, value: String) = NovaConfig.validate(key, value)
            override fun httpGetSummary(url: String, prompt: String) = ""
            override fun runAppAction(action: SafeAppAction, target: String, extraText: String): String {
                actionInvoked = true
                return "Prepared for $target"
            }
        }

        // 1. User declines confirmation -> step never runs
        var promptedMsg = ""
        val declined = DynamicSkillRunner.runSkill(waSkill, fakeEnv) { prompt ->
            promptedMsg = prompt
            false
        }
        assertTrue(promptedMsg.contains("Confirm karu"))
        assertEquals(SkillRunStatus.CANCELLED, declined.status)
        assertFalse(actionInvoked)

        // 2. Without callback -> returns NEEDS_CONFIRMATION with pausedStepIndex = 0
        val paused = DynamicSkillRunner.runSkill(waSkill, fakeEnv, onConfirm = null)
        assertEquals(SkillRunStatus.NEEDS_CONFIRMATION, paused.status)
        assertEquals(0, paused.pausedStepIndex)
        assertFalse(actionInvoked)

        // 3. Cancel phrases recognized cleanly
        assertTrue(DynamicSkillRunner.isCancelPhrase("ruko"))
        assertTrue(DynamicSkillRunner.isCancelPhrase("cancel"))
        assertTrue(DynamicSkillRunner.isCancelPhrase("Nova cancel"))

        // 4. Verify all 4 AI router tool declarations exist cleanly
        val geminiDecls = DynamicSkillTools.geminiFunctionDeclarations()
        val openAiTools = DynamicSkillTools.openAiToolsArray()
        assertEquals(4, geminiDecls.length())
        assertEquals(4, openAiTools.length())
        val names = (0 until geminiDecls.length()).map { geminiDecls.getJSONObject(it).getString("name") }.toSet()
        assertEquals(
            setOf("create_dynamic_skill", "list_dynamic_skills", "toggle_dynamic_skill", "delete_dynamic_skill"),
            names
        )
    }
}
