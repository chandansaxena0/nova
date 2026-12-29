package com.nova.assistant

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Nova v28.0 J.A.R.V.I.S. Autonomous Mission Control ("JARVIS, Handle It").
 * Handles:
 *  1) 1-command signature J.A.R.V.I.S. routines (Good Morning, Padhai/Study Mode, Sleep Mode, Ride Mode)
 *  2) Compound multi-part missions separated by "aur" / "and" / "phir" (e.g., "25 minute timer lagao aur battery batao")
 * Strictly safe: never bypasses SensitiveActionGuard or WhatsApp 1:1 ask-first rules.
 */
object JarvisMissionEngine {

    data class MissionOutcome(val handled: Boolean, val reply: String = "")

    fun tryHandleMission(context: Context, index: AppIndex, parser: CommandParser, rawText: String): MissionOutcome {
        val clean = rawText.trim()
        val low = clean.lowercase(Locale.ROOT)
        if (low.isEmpty()) return MissionOutcome(false)

        // 0. Instant 1-command Movie / Video Auto-Play ("Ramayan movie dekhna hai", "KGF movie chala do")
        val movieMatch = Regex(
            "(?:yaar\\s+|bhai\\s+|mujhe\\s+|muje\\s+)?(.{2,60}?)\\s+(?:movie|film|web\\s*series|episode|trailer)\\s+(?:dekhna|dekhni|chala|chalao|play|laga|lagao|dikhao).*"
        ).find(low)
        if (movieMatch != null) {
            val title = movieMatch.groupValues[1]
                .replace(Regex("^(yaar|bhai|mujhe|muje|ek|koi|please|plz)\\s+"), "")
                .trim()
            if (title.length >= 2) {
                val ytIntent = android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://www.youtube.com/results?search_query=${android.net.Uri.encode("$title full movie")}")
                ).apply {
                    setPackage("com.google.android.youtube")
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val opened = runCatching { context.startActivity(ytIntent); true }.getOrDefault(false)
                if (opened) {
                    NovaAccessibility.instance?.playFirstYoutubeVideo()
                    return MissionOutcome(true, "Theek hai, $title movie YouTube par chala raha hoon.")
                }
            }
        }

        // 1. Signature J.A.R.V.I.S. 1-command routines
        if (low == "good morning" || low == "good morning nova" || low == "good morning jarvis" || low.contains("morning brief")) {
            val timeStr = SimpleDateFormat("hh:mm a, EEEE", Locale.getDefault()).format(Date())
            val bat = runCatching { PhoneInfoHelper.battery(context) }.getOrNull()
            val batPart = if (bat != null && bat.percent >= 0) " Battery ${bat.percent}%${if (bat.charging) " charging" else ""} hai." else ""
            val tasks = runCatching { DailyPlannerStore.getTasks(context).count { !it.done } }.getOrDefault(0)
            val taskPart = if (tasks > 0) " Planner mein $tasks pending task hain." else " Planner clean hai."
            val name = Prefs.userName(context).ifBlank { "Sir" }
            return MissionOutcome(true, "Good morning $name! Abhi $timeStr.$batPart$taskPart All systems online — aaj kya mission start karein?")
        }

        if (low.contains("study mode") || low.contains("padhai mode") || low.contains("padhai shuru")) {
            runCatching { TimerManager.startTimer(context, 25L * 60L, "Study Pomodoro") }
            return MissionOutcome(true, "Padhai Mode active, Sir! 25 minute ka Pomodoro timer start kar diya hai. Full focus karo, main guard par hoon.")
        }

        if (low.contains("sleep mode") || low.contains("so raha hoon") || low == "good night nova") {
            Prefs.setWhatsappAwayAutoReplyEnabled(context, true)
            Prefs.setWhatsappAwayAllowGroups(context, false)
            return MissionOutcome(true, "Sleep Mode active! WhatsApp 1:1 away reply ON kar diya hai (groups bilkul safe rahenge). Good night!")
        }

        if (low.contains("driving mode") || low.contains("bike mode") || low.contains("ride mode")) {
            Prefs.setBargeInEnabled(context, true)
            Prefs.setHeadsetReadNotifs(context, true)
            return MissionOutcome(true, "Ride Mode active! Earbuds barge-in aur incoming chat read-out ON hai. Safe ride!")
        }

        // 2. Compound multi-action missions ("mission:" or 2+ safe clauses joined by " aur " / " and " / " phir ")
        val stripped = low.removePrefix("mission:").removePrefix("mission ").removePrefix("jarvis ").trim()
        val hasConnector = stripped.contains(" aur ") || stripped.contains(" and ") || stripped.contains(" phir ")
        if (!hasConnector) return MissionOutcome(false)

        val parts = stripped.split(Regex("\\s+(?:aur|and|phir)\\s+"))
            .map { it.trim() }
            .filter { it.length >= 4 }
        if (parts.size < 2 || parts.size > 4) return MissionOutcome(false)

        // Only handle locally when EVERY sub-part maps to a fast, safe, non-chat local command
        val safeKinds = setOf(
            Kind.OPEN, Kind.TIMER, Kind.ALARM, Kind.FLASHLIGHT, Kind.PHONE_INFO,
            Kind.DATE_TIME, Kind.DEVICE_ACTION, Kind.REMINDER, Kind.MUSIC_CONTROL
        )
        val parsedSteps = parts.map { parser.parse(it) }
        if (parsedSteps.any { it.kind !in safeKinds }) return MissionOutcome(false)

        val results = ArrayList<String>(parsedSteps.size)
        parsedSteps.forEachIndexed { idx, cmd ->
            NovaState.taskProgressSummary = "Mission ${idx + 1}/${parsedSteps.size}: ${cmd.kind.name}"
            val out = runCatching { ActionExecutor.executeSync(context, index, cmd) }
                .getOrElse { "Step ${idx + 1} skipped" }
            if (out.isNotBlank()) results.add(out)
        }
        NovaState.taskProgressSummary = ""
        return MissionOutcome(
            true,
            "Mission complete! " + results.joinToString(" • ")
        )
    }
}
