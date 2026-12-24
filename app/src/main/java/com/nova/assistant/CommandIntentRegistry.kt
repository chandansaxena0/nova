package com.nova.assistant

import java.util.Locale

/**
 * Modular Intent Registry for Nova v17.0.
 * Decouples new system/power commands from the 1,400-line CommandParser monolith so
 * future voice commands can be registered and unit-tested cleanly without risking regressions.
 */
object CommandIntentRegistry {

    enum class SystemIntent {
        RESET_AI_CIRCUIT,
        ENABLE_BATTERY_SAVER,
        DISABLE_BATTERY_SAVER,
        ENABLE_ACTION_GUARD,
        DISABLE_ACTION_GUARD,
        AI_HEALTH_REPORT,
        ENABLE_WHATSAPP_AWAY,
        DISABLE_WHATSAPP_AWAY,
        ENABLE_WHATSAPP_REMOTE,
        DISABLE_WHATSAPP_REMOTE,
        ENABLE_LIVE_CONTROL,
        DISABLE_LIVE_CONTROL,
        ENABLE_NOISE_CANCEL,
        DISABLE_NOISE_CANCEL
    }

    data class Match(val intent: SystemIntent, val summary: String)

    private val rules: List<Pair<Regex, Match>> = listOf(
        Regex("\\b(reset|clear)\\s+(ai\\s+)?(circuit|cooldown|provider\\s+errors?)\\b") to
            Match(SystemIntent.RESET_AI_CIRCUIT, "AI provider cooldown reset."),
        Regex("\\b(enable|on|start)\\s+(screen\\s*off\\s+)?(battery\\s*saver|power\\s*saver)\\b") to
            Match(SystemIntent.ENABLE_BATTERY_SAVER, "Screen-off wake battery saver ON."),
        Regex("\\b(disable|off|stop)\\s+(screen\\s*off\\s+)?(battery\\s*saver|power\\s*saver)\\b") to
            Match(SystemIntent.DISABLE_BATTERY_SAVER, "Screen-off wake battery saver OFF."),
        Regex("\\b(enable|on)\\s+(sensitive\\s+)?(action\\s+)?(guard|confirm(ation)?\\s+guard)\\b") to
            Match(SystemIntent.ENABLE_ACTION_GUARD, "Sensitive action confirmation guard ON."),
        Regex("\\b(disable|off)\\s+(sensitive\\s+)?(action\\s+)?(guard|confirm(ation)?\\s+guard)\\b") to
            Match(SystemIntent.DISABLE_ACTION_GUARD, "Sensitive action confirmation guard OFF."),
        Regex("\\b(ai\\s+health|provider\\s+status|api\\s+health|nova\\s+health)\\b") to
            Match(SystemIntent.AI_HEALTH_REPORT, "AI health summary."),
        Regex("\\b(away\\s+mode|whatsapp\\s+auto\\s*-?reply|auto\\s*-?reply)\\s+(on|enable|chalu|start|karo)\\b|\\b(enable|on|start)\\s+(whatsapp\\s+)?(away\\s+mode|auto\\s*-?reply)\\b") to
            Match(SystemIntent.ENABLE_WHATSAPP_AWAY, "WhatsApp Away Auto-Reply Mode ON."),
        Regex("\\b(away\\s+mode|whatsapp\\s+auto\\s*-?reply|auto\\s*-?reply)\\s+(off|disable|band|stop)\\b|\\b(disable|off|stop)\\s+(whatsapp\\s+)?(away\\s+mode|auto\\s*-?reply)\\b") to
            Match(SystemIntent.DISABLE_WHATSAPP_AWAY, "WhatsApp Away Auto-Reply Mode OFF."),
        Regex("\\b(whatsapp\\s+)?(remote\\s+trigger|remote\\s+command)\\s+(on|enable|chalu|start|karo)\\b|\\b(enable|on|start)\\s+(whatsapp\\s+)?(remote\\s+trigger|remote\\s+command)\\b") to
            Match(SystemIntent.ENABLE_WHATSAPP_REMOTE, "WhatsApp Remote Command Trigger ON."),
        Regex("\\b(whatsapp\\s+)?(remote\\s+trigger|remote\\s+command)\\s+(off|disable|band|stop)\\b|\\b(disable|off|stop)\\s+(whatsapp\\s+)?(remote\\s+trigger|remote\\s+command)\\b") to
            Match(SystemIntent.DISABLE_WHATSAPP_REMOTE, "WhatsApp Remote Command Trigger OFF."),
        Regex("\\b(live\\s+control|hands\\s*-?free\\s*(mode|control)?)\\s+(on|enable|chalu|start|karo)\\b|\\b(start|enable|on)\\s+(live\\s+control|hands\\s*-?free\\s*(mode|control)?)\\b") to
            Match(SystemIntent.ENABLE_LIVE_CONTROL, "Live Hands-Free Control Mode ON."),
        Regex("\\b(live\\s+control|hands\\s*-?free\\s*(mode|control)?)\\s+(off|disable|band|stop)\\b|\\b(stop|disable|off)\\s+(live\\s+control|hands\\s*-?free\\s*(mode|control)?)\\b") to
            Match(SystemIntent.DISABLE_LIVE_CONTROL, "Live Hands-Free Control Mode OFF."),
        Regex("\\b(noise\\s+cancellation|noise\\s+suppressor|aec)\\s+(on|enable|chalu|start|karo)\\b|\\b(enable|on)\\s+(noise\\s+cancellation|noise\\s+suppressor)\\b") to
            Match(SystemIntent.ENABLE_NOISE_CANCEL, "Noise cancellation ON."),
        Regex("\\b(noise\\s+cancellation|noise\\s+suppressor|aec)\\s+(off|disable|band|stop)\\b|\\b(disable|off)\\s+(noise\\s+cancellation|noise\\s+suppressor)\\b") to
            Match(SystemIntent.DISABLE_NOISE_CANCEL, "Noise cancellation OFF.")
    )

    fun matchSystemIntent(raw: String): Match? {
        val norm = raw.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty()) return null
        for ((regex, match) in rules) {
            if (regex.containsMatchIn(norm)) return match
        }
        return null
    }
}
