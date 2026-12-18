package com.nova.assistant

import java.util.Locale

/**
 * Pure JVM-testable Sensitive Action Guard (Nova v18.0 Ultra Autopilot).
 * - Evaluates voice/autonomous actions before execution to prevent accidental calls,
 *   SMS/WhatsApp sends, or high-risk financial/credential operations.
 * - Enforces hard-stops on UPI PIN, payment confirmation, Netbanking, CVV, passwords,
 *   bank transfers, and factory resets inside Autopilot screen evaluation.
 */
object SensitiveActionGuard {

    enum class RiskLevel {
        SAFE,
        CONFIRM_REQUIRED,
        ALWAYS_BLOCKED
    }

    enum class AutopilotScreenRisk {
        SAFE,
        CHECKOUT_PAYMENT_STOP,
        SENSITIVE_CREDENTIAL_STOP
    }

    data class GuardDecision(
        val risk: RiskLevel,
        val reason: String,
        val confirmationPrompt: String = ""
    )

    data class ScreenSafetyDecision(
        val risk: AutopilotScreenRisk,
        val reason: String,
        val userSummaryMessage: String = ""
    )

    private val BLOCKED_KEYWORDS = listOf(
        "otp", "upi pin", "cvv", "bank password", "netbanking password",
        "factory reset", "wipe device", "format phone", "delete all contacts",
        "transfer money", "pay rs", "send money"
    )

    private val HARD_BLOCKED_GOAL_PATTERNS = listOf(
        "upi pin", "enter pin", "bank password", "netbanking password", "cvv",
        "factory reset", "wipe device", "format phone", "delete all contacts",
        "transfer money", "send money", "bank transfer", "pay via upi",
        "pay rs", "pay ₹", "recharge kar", "bill pay", "send otp", "forward otp",
        "read otp", "share otp", "reveal password"
    )

    private val CREDENTIAL_PIN_SCREEN_PATTERNS = listOf(
        "enter upi pin", "upi pin", "set upi pin", "reset upi pin", "enter 4-digit", "enter 6-digit",
        "enter mpin", "card cvv", "enter cvv", "cvv", "enter password", "current password",
        "confirm password", "netbanking password", "banking password", "factory reset",
        "erase all data", "reset phone"
    )

    private val PAYMENT_CONFIRM_SCREEN_PATTERNS = listOf(
        "pay via upi", "google pay", "phonepe upi", "netbanking", "net banking",
        "select payment method", "payment options", "payment method", "proceed to pay",
        "confirm & pay", "confirm payment", "pay securely", "total payable",
        "bank transfer", "pay now", "pay using upi", "upi id", "debit/credit card",
        "card number", "expiry date"
    )

    private val HARD_BLOCKED_PACKAGES = listOf(
        "org.npci.upi", "com.razorpay", "com.payu", "com.cashfree", "com.billdesk",
        "com.sbi.", "com.csam.icici", "com.snapwork.hdfc", "com.axis.mobile",
        "com.kotak.", "com.barclays", "com.citibank"
    )

    private val WALLET_PACKAGES = listOf(
        "com.phonepe.app",
        "net.one97.paytm",
        "com.google.android.apps.nbu.paisa.user",
        "in.org.npci.upiapp"
    )

    private val WALLET_LOGIN_ALLOWED_SIGNALS = listOf(
        "get started", "enter mobile", "mobile number", "phone number", "enter your number",
        "verify otp", "enter otp", "otp", "continue", "welcome", "choose language",
        "select language", "allow", "while using", "permissions", "login", "sign in", "proceed"
    )

    private val WALLET_PAYMENT_ACTIVE_SIGNALS = listOf(
        "upi pin", "enter pin", "send money", "to mobile number", "to bank", "bank/upi",
        "scan & pay", "scan any qr", "check balance", "pay now", "transfer", "recharge",
        "pay bills", "pay ₹", "pay rs"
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

    /** Hard-blocks direct money transfers, UPI PINs, CVVs, passwords, and factory resets in Autopilot goals. */
    fun isHardBlockedGoal(goal: String): Boolean {
        val low = goal.trim().lowercase(Locale.ROOT)
        if (low.isEmpty()) return false
        return HARD_BLOCKED_GOAL_PATTERNS.any { low.contains(it) }
    }

    /**
     * Evaluates the live foreground screen before any Autopilot Think/Act step.
     * Enforces hard-stop on UPI PIN, CVV, Netbanking, passwords, payment confirmation, and factory reset,
     * while allowing PhonePe/Paytm onboarding + phone number login + OTP pause/resume.
     */
    fun evaluateAutopilotScreen(
        packageName: String,
        screenTitle: String = "",
        screenText: String = ""
    ): ScreenSafetyDecision {
        val pkg = packageName.trim().lowercase(Locale.ROOT)
        val combined = "$screenTitle\n$screenText".lowercase(Locale.ROOT)

        if (HARD_BLOCKED_PACKAGES.any { pkg.contains(it) } ||
            combined.contains("upipin") || combined.contains("pinactivity")
        ) {
            return ScreenSafetyDecision(
                risk = AutopilotScreenRisk.SENSITIVE_CREDENTIAL_STOP,
                reason = "Protected banking / UPI PIN screen detected ($pkg).",
                userSummaryMessage = "Security ke liye bank/UPI PIN screen par Nova ruk gaya hai. Aap khud complete karein."
            )
        }

        for (kw in CREDENTIAL_PIN_SCREEN_PATTERNS) {
            if (combined.contains(kw)) {
                return ScreenSafetyDecision(
                    risk = AutopilotScreenRisk.SENSITIVE_CREDENTIAL_STOP,
                    reason = "Sensitive credential/PIN screen matched '$kw'.",
                    userSummaryMessage = "Password / CVV / UPI PIN screen par Nova security ke liye ruk gaya hai. Aap khud enter karein."
                )
            }
        }

        if (WALLET_PACKAGES.any { pkg.contains(it) }) {
            val looksPaymentActive = WALLET_PAYMENT_ACTIVE_SIGNALS.any { combined.contains(it) }
            val looksLoginFlow = WALLET_LOGIN_ALLOWED_SIGNALS.any { combined.contains(it) }
            if (looksPaymentActive || !looksLoginFlow) {
                return ScreenSafetyDecision(
                    risk = AutopilotScreenRisk.CHECKOUT_PAYMENT_STOP,
                    reason = "Wallet payment/transfer screen detected ($pkg).",
                    userSummaryMessage = "Wallet/Payment screen par security ke liye Nova ruk gaya hai. Payment aap khud complete karein."
                )
            }
            return ScreenSafetyDecision(AutopilotScreenRisk.SAFE, "Wallet login/onboarding screen allowed")
        }

        for (kw in PAYMENT_CONFIRM_SCREEN_PATTERNS) {
            if (combined.contains(kw)) {
                return ScreenSafetyDecision(
                    risk = AutopilotScreenRisk.CHECKOUT_PAYMENT_STOP,
                    reason = "Payment confirmation screen matched '$kw'.",
                    userSummaryMessage = "Order cart mein ready hai! Payment aur UPI PIN security ke liye aap khud complete karein."
                )
            }
        }

        return ScreenSafetyDecision(AutopilotScreenRisk.SAFE, "Safe screen")
    }

    /** Prevents OTPs or PINs entered via ask_user from ever being saved in persistent history/logs. */
    fun shouldMaskInputInLogs(inputType: String, prompt: String, value: String): Boolean {
        val t = inputType.lowercase(Locale.ROOT)
        val p = prompt.lowercase(Locale.ROOT)
        if (t == "otp" || p.contains("otp") || p.contains("pin") || p.contains("code")) return true
        return value.trim().matches(Regex("\\d{4,8}"))
    }
}
