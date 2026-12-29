package com.nova.assistant

import android.content.Context
import java.util.Locale

/**
 * Nova v28.0 J.A.R.V.I.S. Defense Protocol — 100% On-Device Scam, Phishing & Fake-UPI Sentinel.
 * Zero cloud upload: inspects incoming SMS/WhatsApp/notification snippets locally for high-risk
 * phishing URLs, fake KYC suspension threats, APK sideload scams, and OTP/UPI traps.
 */
object JarvisThreatSentinel {

    data class ThreatAssessment(
        val isThreat: Boolean,
        val severity: String = "SAFE",
        val reason: String = "",
        val warningBanner: String = ""
    )

    private val shortenerRegex = Regex(
        """https?://(?:bit\.ly|tinyurl\.com|t\.co|rb\.gy|cutt\.ly|is\.gd|shorturl\.at|linktr\.ee)/\S+""",
        RegexOption.IGNORE_CASE
    )
    private val apkLinkRegex = Regex("""https?://\S+\.apk\b""", RegexOption.IGNORE_CASE)

    private val urgentScamPhrases = listOf(
        "kyc update", "kyc expire", "kyc suspended", "account will be blocked",
        "account suspended", "pan card update", "electricity bill disconnect",
        "power will be disconnected", "won lottery", "claim your prize",
        "click link to verify", "verify immediately", "share otp", "upi pin"
    )

    fun scanNotification(sender: String, body: String): ThreatAssessment {
        val text = "$sender $body".trim()
        if (text.length < 12) return ThreatAssessment(false)
        val low = text.lowercase(Locale.ROOT)

        val hasApk = apkLinkRegex.containsMatchIn(text)
        val hasShortLink = shortenerRegex.containsMatchIn(text)
        val matchedPhrase = urgentScamPhrases.firstOrNull { it in low }
        val hasAnyUrl = low.contains("http://") || low.contains("https://")

        return when {
            hasApk -> ThreatAssessment(
                isThreat = true,
                severity = "CRITICAL",
                reason = "Direct .apk download link detected",
                warningBanner = "JARVIS ALERT: Suspicious .apk link from ${sender.take(20)} — install mat karna!"
            )
            hasShortLink && matchedPhrase != null -> ThreatAssessment(
                isThreat = true,
                severity = "HIGH",
                reason = "Shortened link + '$matchedPhrase' scam pattern",
                warningBanner = "JARVIS ALERT: Phishing link ($matchedPhrase) — bilkul tap mat karna!"
            )
            hasAnyUrl && matchedPhrase != null -> ThreatAssessment(
                isThreat = true,
                severity = "HIGH",
                reason = "URL + '$matchedPhrase' urgency scam pattern",
                warningBanner = "JARVIS ALERT: Fake KYC/scam link lag raha hai — open mat karna!"
            )
            else -> ThreatAssessment(false)
        }
    }

    /** Convenience hook called from NovaNotificationListener when a new notification arrives. */
    fun inspectAndAlert(context: Context, sender: String, body: String): Boolean {
        val res = scanNotification(sender, body)
        if (!res.isThreat) return false
        NovaState.update(status = res.warningBanner)
        runCatching {
            FloatingOrbService.postBubble(context, "JARVIS DEFENSE", res.warningBanner, 9000L)
        }
        return true
    }
}
