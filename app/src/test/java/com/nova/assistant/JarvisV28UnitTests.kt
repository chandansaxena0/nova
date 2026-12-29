package com.nova.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JarvisV28UnitTests {

    @Test
    fun geminiFallbackModelsUseDec2026GaModels() {
        assertEquals("gemini-3.5-flash-lite", GeminiClient.DEFAULT_MODEL)
        assertEquals("gemini-3.5-flash-lite", GeminiClient.FAST_MODEL)
        assertTrue(GeminiClient.FALLBACK_MODELS.contains("gemini-3.8-flash"))
        assertTrue(GeminiClient.FALLBACK_MODELS.contains("gemini-3.5-flash-lite"))
        assertFalse(GeminiClient.FALLBACK_MODELS.contains("gemini-4-hydrogen"))
    }

    @Test
    fun openRouterFreeFallbacksIncludeVerifiedModels() {
        assertTrue(OpenAiCompat.OPENROUTER_FREE_FALLBACKS.contains("openrouter/free"))
        assertTrue(OpenAiCompat.OPENROUTER_FREE_FALLBACKS.contains("google/gemma-4-31b-it:free"))
        assertTrue(OpenAiCompat.OPENROUTER_FREE_FALLBACKS.contains("nvidia/nemotron-3.5-lightning:free"))
    }

    @Test
    fun confirmationParserRecognizesLagaoAndLaga() {
        assertEquals(WakeStopDetector.ConfirmAnswer.YES, WakeStopDetector.parseConfirmation("haan lagao"))
        assertEquals(WakeStopDetector.ConfirmAnswer.YES, WakeStopDetector.parseConfirmation("laga do"))
        assertEquals(WakeStopDetector.ConfirmAnswer.NO, WakeStopDetector.parseConfirmation("nahi mat lagao"))
    }

    @Test
    fun threatSentinelFlagsPhishingAndAllowsBenignOtp() {
        val apkThreat = JarvisThreatSentinel.scanNotification("Unknown", "Download update: http://evil.example/bank.apk")
        assertTrue(apkThreat.isThreat)
        assertEquals("CRITICAL", apkThreat.severity)

        val kycScam = JarvisThreatSentinel.scanNotification("KYC Alert", "Your account suspended! Click https://bit.ly/kyc123")
        assertTrue(kycScam.isThreat)
        assertEquals("HIGH", kycScam.severity)

        val safeOtp = JarvisThreatSentinel.scanNotification("HDFCBK", "Your OTP is 482910. Do not share with anyone.")
        assertFalse(safeOtp.isThreat)
    }

    @Test
    fun missionOutcomeDataClassWorksCleanly() {
        val outcome = JarvisMissionEngine.MissionOutcome(handled = true, reply = "Padhai Mode active")
        assertTrue(outcome.handled)
        assertEquals("Padhai Mode active", outcome.reply)
    }
}
