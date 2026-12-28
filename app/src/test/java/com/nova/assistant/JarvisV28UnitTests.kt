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
        assertTrue(GeminiClient.FALLBACK_MODELS.contains("gemini-4-argon"))
        assertFalse(GeminiClient.FALLBACK_MODELS.any { it.startsWith("gemini-2.5-") })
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
        val apkThreat = JarvisThreatSentinel.scan("Unknown", "Download update: http://evil.example/bank.apk")
        assertTrue(apkThreat.isThreat)
        assertTrue(apkThreat.confidence >= 60)

        val kycScam = JarvisThreatSentinel.scan("KYC Alert", "Your account blocked! Click bit.ly/kyc123 immediately")
        assertTrue(kycScam.isThreat)

        val safeOtp = JarvisThreatSentinel.scan("HDFCBK", "Your OTP is 482910. Do not share with anyone.")
        assertFalse(safeOtp.isThreat)
    }

    @Test
    fun missionEngineDetectsAndSplitsCompoundCommands() {
        assertTrue(JarvisMissionEngine.isCompoundMission("YouTube kholo aur alarm lagao"))
        val steps = JarvisMissionEngine.decomposeLocal("Jarvis, YouTube kholo aur timer lagao phir WhatsApp check karo")
        assertEquals(3, steps.size)
        assertEquals("Mission complete, Sir — 3 steps done.", JarvisMissionEngine.buildDebrief(3, 0))
    }
}
