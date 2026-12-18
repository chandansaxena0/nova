package com.nova.assistant

import java.util.Locale

/**
 * Pure JVM-testable Sensitive Action Guard (Nova v17.0).
 * Evaluates voice/autonomous actions before execution to prevent accidental calls,
 * SMS/WhatsApp sends, or high-risk financial/credential operations.
 */
object SensitiveActionGuard {

    enum class RiskLevel {
        SAFE,
        CONFIRM_REQUIRED,
        ALWAYS_BLOCKED
    }

    data class GuardDecision(
        val risk: RiskLevel,
        val reason: String,
        val confirmationPrompt: String = ""
    )

    private val BLOCKED_KEYWORDS = listOf(
        "otp", "upi pin", "cvv", "bank password", "netbanking password",
        "factory reset", "wipe device", "format phone", "delete all contacts",
        "transfer money", "pay rs", "send money"
    )

    private val CONFIRM_ACTIONS = setOf("call", "message", "reply", "emergency")

    fun evaluate(action: String, target: String = "", body: String = "", guardEnabled: Boolean = true): GuardDecision {
        val act = action.trim().lowercase(Locale.ROOT)
        val combined = "$act $target $body".lowercase(Locale.ROOT)

        for (kw in BLOCKED_KEYWORDS) {
            if (combined.contains(kw)) {
                return GuardDecision(
                    risk = RiskLevel.ALWAYS_BLOCKED,
                    reason = "Security guard blocked high-risk operation matching '$kw'."
                )
            }
        }

        if (guardEnabled && act in CONFIRM_ACTIONS) {
            val prompt = when (act) {
                "call" -> "Kya main ${target.ifBlank { "is contact" }} ko call karun? Haan ya Nahi bolo."
                "message" -> "Kya main ${target.ifBlank { "is contact" }} ko yeh message bhejun: \"${body.take(80)}\"? Haan ya Nahi bolo."
                "reply" -> "Kya main yeh reply bhejun: \"${body.take(80)}\"? Haan ya Nahi bolo."
                "emergency" -> "Emergency alert aur location share karun? Confirm karne ke liye Haan bolo."
                else -> "Kya aap is action ko confirm karte ho? Haan ya Nahi bolo."
            }
            return GuardDecision(
                risk = RiskLevel.CONFIRM_REQUIRED,
                reason = "Sensitive action '$act' requires confirmation.",
                confirmationPrompt = prompt
            )
        }

        return GuardDecision(RiskLevel.SAFE, "Allowed")
    }
}
