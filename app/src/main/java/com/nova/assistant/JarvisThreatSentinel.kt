package com.nova.assistant

import java.util.Locale

/**
 * Nova v28.0 J.A.R.V.I.S. Defense Protocol — 100% On-Device Threat Sentinel.
 * Scans incoming SMS / WhatsApp / notification text locally (ZERO cloud upload)
 * for phishing short-links, suspicious APK downloads, fake KYC/bank suspension
 * warnings, lottery scams, and OTP-sharing traps.
 */
object JarvisThreatSentinel {

    data class ThreatReport(
        val isThreat: Boolean,
        val confidence: Int,
        val reason: String,
        val warningMessage: String
    )

    private val shortUrlRegex = Regex(
        "\\b(?:bit\\.ly|tinyurl\\.com|t\\.ly|rb\\.gy|shorturl\\.at|is\\.gd|cutt\\.ly)/[a-zA-Z0-9_-]+",
        RegexOption.IGNORE_CASE
    )
    private val apkLinkRegex = Regex(
        "https?://\\S+\\.apk(?:\\?\\S*)?",
        RegexOption.IGNORE_CASE
    )
    private val urgencyKeywords = listOf(
        "kyc", "account blocked", "account suspend", "pan card", "update pan",
        "electricity bill", "power cut", "win lottery", "won rs", "lucky draw",
        "share otp", "send otp", "upi collect", "claim prize", "sim block",
        "bank verify", "refund link", "click immediately"
    )
    private val benignOtpHints = listOf("do not share", "never share", "don't share", "otp is")

    fun scan(sender: String, body: String): ThreatReport {
        val text = "$sender $body".trim()
        if (text.isEmpty()) {
            return ThreatReport(false, 0, "", "")
        }
        val lower = text.lowercase(Locale.ROOT)
        var score = 0
        val reasons = mutableListOf<String>()

        if (apkLinkRegex.containsMatchIn(text)) {
            score += 70
            reasons.add("suspicious APK download link")
        }
        if (shortUrlRegex.containsMatchIn(text)) {
            score += 35
            reasons.add("shortened phishing URL")
        }
        val hits = urgencyKeywords.filter { lower.contains(it) }
        if (hits.isNotEmpty()) {
            score += (hits.size * 25).coerceAtMost(60)
            reasons.add(hits.first())
        }
        // Real bank OTP alerts usually say "do not share" without suspicious links
        if (score < 70 && benignOtpHints.any { lower.contains(it) } && !shortUrlRegex.containsMatchIn(text) && !apkLinkRegex.containsMatchIn(text)) {
            score = (score - 30).coerceAtLeast(0)
        }

        val clamped = score.coerceIn(0, 100)
        return if (clamped >= 60) {
            val reason = reasons.joinToString(", ").ifBlank { "suspicious scam pattern" }
            ThreatReport(
                isThreat = true,
                confidence = clamped,
                reason = reason,
                warningMessage = "JARVIS ALERT: Suspicious phishing/scam link detected ($reason) — mat kholna!"
            )
        } else {
            ThreatReport(false, clamped, "", "")
        }
    }
}
