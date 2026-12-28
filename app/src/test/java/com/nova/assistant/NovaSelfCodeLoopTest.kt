package com.nova.assistant

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.UnknownHostException
import java.nio.file.Files

/**
 * Isolated JVM unit tests for Layer 3 Autonomous Self-Coding Loop & Auto-Updater:
 *   - branch_slug sanitization (lowercase, hyphens only, max 40 chars)
 *   - Hard Protected-Path Guard blocking MainActivity.kt, NovaNotificationListener.kt,
 *     NovaUnitTests.kt, signing/keystore files, API key storage, and build.yml
 *   - Confirmation gate blocking GitHub workflow_dispatch until explicitly approved
 *   - Graceful handling of missing GitHub PAT, offline UnknownHostException, and HTTP errors
 *   - NovaSelfUpdater release tag comparison & GitHub Releases JSON parsing
 */
class NovaSelfCodeLoopTest {

    @Test
    fun testBranchSlugSanitizationLowercaseHyphensMax40Chars() {
        assertEquals("pomodoro-focus-timer", NovaSelfCodeTool.sanitizeBranchSlug("Pomodoro Focus Timer!!"))
        assertEquals("custom-feature", NovaSelfCodeTool.sanitizeBranchSlug("   !!!   "))
        assertEquals("custom-feature", NovaSelfCodeTool.sanitizeBranchSlug("main"))
        assertEquals("custom-feature", NovaSelfCodeTool.sanitizeBranchSlug("Master"))

        val longTitle = "Very Long Feature Name With Many Words Exceeding Forty Characters Easily"
        val slug = NovaSelfCodeTool.sanitizeBranchSlug(longTitle)
        assertTrue(slug.length <= 40)
        assertFalse(slug.endsWith("-"))
        assertTrue(slug.matches(Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")))
    }

    @Test
    fun testProtectedPathGuardBlocksCoreAndSensitiveFiles() {
        // Must block protected app/test/signing/key/workflow paths
        assertTrue(NovaSelfCodeTool.isProtectedPath("app/src/main/java/com/nova/assistant/MainActivity.kt"))
        assertTrue(NovaSelfCodeTool.isProtectedPath("app/src/main/java/com/nova/assistant/NovaNotificationListener.kt"))
        assertTrue(NovaSelfCodeTool.isProtectedPath("app/src/test/java/com/nova/assistant/NovaUnitTests.kt"))
        assertTrue(NovaSelfCodeTool.isProtectedPath("app/src/main/java/com/nova/assistant/SecureVault.kt"))
        assertTrue(NovaSelfCodeTool.isProtectedPath("app/src/main/java/com/nova/assistant/Prefs.kt"))
        assertTrue(NovaSelfCodeTool.isProtectedPath("app/src/main/java/com/nova/assistant/WakeWordEngine.kt"))
        assertTrue(NovaSelfCodeTool.isProtectedPath("app/src/main/java/com/nova/assistant/WakeStopDetector.kt"))
        assertTrue(NovaSelfCodeTool.isProtectedPath("app/debug.keystore"))
        assertTrue(NovaSelfCodeTool.isProtectedPath("app/build.gradle.kts"))
        assertTrue(NovaSelfCodeTool.isProtectedPath(".github/workflows/build.yml"))
        assertTrue(NovaSelfCodeTool.isProtectedPath(".github/workflows/nova-self-code.yml"))
        assertTrue(NovaSelfCodeTool.isProtectedPath("../outside/MainActivity.kt"))

        // Must allow isolated new Kotlin & test files
        assertFalse(NovaSelfCodeTool.isProtectedPath("app/src/main/java/com/nova/assistant/PomodoroTimerHelper.kt"))
        assertFalse(NovaSelfCodeTool.isProtectedPath("app/src/test/java/com/nova/assistant/PomodoroTimerHelperTest.kt"))
    }

    @Test
    fun testConfirmationGateBlocksDispatchUntilApproved() {
        var dispatchCalls = 0
        var lastUrl = ""
        var lastPayload = ""
        val fakeDispatcher = WorkflowDispatcher { url, _, jsonBody ->
            dispatchCalls++
            lastUrl = url
            lastPayload = jsonBody
            HttpClient.HttpResponse(204, "")
        }

        // 1. Unconfirmed -> must NOT call dispatcher and must ask exact Hinglish prompt
        val pendingRes = NovaSelfCodeTool.requestNativeFeature(
            title = "Habit Streak Widget",
            spec = "Add a Kotlin habit streak tracker with isolated tests",
            githubPat = "ghp_test_token_1234567890",
            confirmed = false,
            dispatcher = fakeDispatcher
        )
        assertTrue(pendingRes.ok)
        assertTrue(pendingRes.requiresConfirmation)
        assertEquals(
            "Confirm karu: 'Habit Streak Widget' naya feature bana kar auto-build shuru kar du? (3–5 min lagenge, main branch safe rahegi)",
            pendingRes.confirmationPrompt
        )
        assertEquals(0, dispatchCalls)

        // 2. Spoken refusal -> still must NOT dispatch
        val declinedRes = NovaSelfCodeTool.requestNativeFeature(
            title = "Habit Streak Widget",
            spec = "Add a Kotlin habit streak tracker with isolated tests",
            githubPat = "ghp_test_token_1234567890",
            confirmed = false,
            approvalText = "nahi mat karo",
            dispatcher = fakeDispatcher
        )
        assertTrue(declinedRes.requiresConfirmation)
        assertEquals(0, dispatchCalls)

        // 3. Explicit spoken approval ("haan") -> dispatches to nova-self-code.yml on main
        val approvedRes = NovaSelfCodeTool.requestNativeFeature(
            title = "Habit Streak Widget",
            spec = "Add a Kotlin habit streak tracker with isolated tests",
            githubPat = "ghp_test_token_1234567890",
            confirmed = false,
            approvalText = "haan confirm",
            dispatcher = fakeDispatcher
        )
        assertTrue(approvedRes.ok)
        assertFalse(approvedRes.requiresConfirmation)
        assertEquals(1, dispatchCalls)
        assertEquals(
            "https://api.github.com/repos/chandansaxena0/nova/actions/workflows/nova-self-code.yml/dispatches",
            lastUrl
        )
        val sentJson = JSONObject(lastPayload)
        assertEquals("main", sentJson.getString("ref"))
        assertEquals("habit-streak-widget", sentJson.getJSONObject("inputs").getString("branch_slug"))
    }

    @Test
    fun testMissingPatOfflineAndHttpFailureFailGracefully() {
        var dispatchCalls = 0
        val unusedDispatcher = WorkflowDispatcher { _, _, _ ->
            dispatchCalls++
            HttpClient.HttpResponse(204, "")
        }

        // Missing PAT
        val noPat = NovaSelfCodeTool.requestNativeFeature(
            title = "Water Reminder",
            spec = "Track hourly water intake in Kotlin",
            githubPat = "   ",
            confirmed = true,
            dispatcher = unusedDispatcher
        )
        assertFalse(noPat.ok)
        assertTrue(noPat.message.contains("PAT missing", ignoreCase = true))
        assertEquals(0, dispatchCalls)

        // Offline flag
        val offlineRes = NovaSelfCodeTool.requestNativeFeature(
            title = "Water Reminder",
            spec = "Track hourly water intake in Kotlin",
            githubPat = "ghp_secret_pat_never_leak",
            isOnline = false,
            confirmed = true,
            dispatcher = unusedDispatcher
        )
        assertFalse(offlineRes.ok)
        assertEquals(0, dispatchCalls)

        // Network UnknownHostException -> caught cleanly without throwing
        val dnsFailDispatcher = WorkflowDispatcher { _, _, _ ->
            throw UnknownHostException("api.github.com")
        }
        val dnsRes = NovaSelfCodeTool.requestNativeFeature(
            title = "Water Reminder",
            spec = "Track hourly water intake in Kotlin",
            githubPat = "ghp_secret_pat_never_leak",
            isOnline = true,
            confirmed = true,
            dispatcher = dnsFailDispatcher
        )
        assertFalse(dnsRes.ok)
        assertFalse(dnsRes.message.contains("ghp_secret_pat_never_leak"))

        // Sensitive spec hard-blocked
        val blockedRes = NovaSelfCodeTool.requestNativeFeature(
            title = "Auto UPI PIN Reader",
            spec = "Read OTP and enter UPI PIN automatically",
            githubPat = "ghp_secret_pat_never_leak",
            confirmed = true,
            dispatcher = unusedDispatcher
        )
        assertFalse(blockedRes.ok)
        assertEquals(0, dispatchCalls)
    }

    @Test
    fun testReleaseTagComparatorAndLatestAutoReleaseParsing() {
        assertEquals(42L, NovaSelfUpdater.parseAutoBuildNumber("nova-auto-42"))
        assertNull(NovaSelfUpdater.parseAutoBuildNumber("latest"))
        assertNull(NovaSelfUpdater.parseAutoBuildNumber("v22.2-build.10"))

        assertTrue(NovaSelfUpdater.isNewerRelease("nova-auto-5", ""))
        assertTrue(NovaSelfUpdater.isNewerRelease("nova-auto-12", "nova-auto-9"))
        assertFalse(NovaSelfUpdater.isNewerRelease("nova-auto-9", "nova-auto-9"))
        assertFalse(NovaSelfUpdater.isNewerRelease("nova-auto-4", "nova-auto-9"))
        assertFalse(NovaSelfUpdater.isNewerRelease("latest", "nova-auto-9"))
        assertFalse(NovaSelfUpdater.isNewerRelease("v22.2-build.100", "nova-auto-9"))

        val releasesJson = JSONArray()
            .put(
                JSONObject()
                    .put("tag_name", "latest")
                    .put("draft", false)
                    .put("name", "Rolling Latest")
                    .put("assets", JSONArray().put(JSONObject().put("name", "Nova.apk").put("browser_download_url", "https://github.com/a/b/Nova.apk").put("size", 1000L)))
            )
            .put(
                JSONObject()
                    .put("tag_name", "nova-auto-15")
                    .put("draft", true) // Draft ignored
                    .put("name", "Nova Auto #15: Draft Feature")
                    .put("assets", JSONArray().put(JSONObject().put("name", "draft.apk").put("browser_download_url", "https://github.com/a/b/draft.apk").put("size", 5000000L)))
            )
            .put(
                JSONObject()
                    .put("tag_name", "nova-auto-12")
                    .put("draft", false)
                    .put("name", "Nova Auto #12: Pomodoro Focus Mode")
                    .put(
                        "assets",
                        JSONArray()
                            .put(JSONObject().put("name", "Nova-auto-12-debug.apk").put("browser_download_url", "https://github.com/chandansaxena0/nova/releases/download/nova-auto-12/Nova-auto-12-debug.apk").put("size", 60000000L))
                            .put(JSONObject().put("name", "Nova-auto-12-release.apk").put("browser_download_url", "https://github.com/chandansaxena0/nova/releases/download/nova-auto-12/Nova-auto-12-release.apk").put("size", 42000000L))
                    )
            )
            .put(
                JSONObject()
                    .put("tag_name", "nova-auto-10")
                    .put("draft", false)
                    .put("name", "Nova Auto #10: Older Feature")
                    .put("assets", JSONArray().put(JSONObject().put("name", "old.apk").put("browser_download_url", "https://github.com/a/b/old.apk").put("size", 40000000L)))
            )
            .toString()

        val found = NovaSelfUpdater.parseLatestNewerAutoRelease(releasesJson, lastSeenTag = "nova-auto-9")
        assertNotNull(found)
        assertEquals("nova-auto-12", found!!.tagName)
        assertEquals(12L, found.buildNumber)
        assertEquals("Pomodoro Focus Mode", found.title)
        assertEquals("Nova-auto-12-release.apk", found.assetName)
        assertEquals("Naya feature ready hai: Pomodoro Focus Mode. Update install karu?", NovaSelfUpdater.buildUpdatePrompt(found))

        // Already up to date -> null
        assertNull(NovaSelfUpdater.parseLatestNewerAutoRelease(releasesJson, lastSeenTag = "nova-auto-12"))

        // State persistence round-trip
        val tempDir: File = Files.createTempDirectory("nova_updater_test").toFile()
        try {
            assertEquals("", NovaSelfUpdater.readLastSeenTag(tempDir))
            NovaSelfUpdater.writeLastSeenTag(tempDir, "nova-auto-12")
            assertEquals("nova-auto-12", NovaSelfUpdater.readLastSeenTag(tempDir))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
