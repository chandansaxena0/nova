package com.nova.assistant

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Nova v26.0 Aura OS — Extraordinary Multi-Step Human Routines Engine.
 * Turns single natural Hinglish/English voice commands into complete multi-action workflows:
 *  - "Good Morning Nova" -> Time + Battery + Today's tasks + fresh human kickoff
 *  - "Study Mode" / "Padhai Mode" -> 25m Pomodoro + focus mode
 *  - "Sleep Mode" / "So Raha Hoon" -> WhatsApp 1:1 Away Auto-Reply ON (never groups)
 *  - "Driving Mode" / "Bike Mode" -> Earbuds Echo-Safe Barge-In ON + Headset Read Notifs ON
 */
object AuraRoutineEngine {

    data class RoutineResult(val handled: Boolean, val reply: String = "")

    fun tryHandleRoutine(context: Context, rawText: String): RoutineResult {
        val low = rawText.trim().lowercase()
        if (low.isEmpty()) return RoutineResult(false)

        // 1. Good Morning Brief Routine
        if (low == "good morning" || low == "good morning nova" || low.contains("morning brief") || low.contains("subah ka brief")) {
            val timeStr = SimpleDateFormat("hh:mm a, EEEE", Locale.getDefault()).format(Date())
            val batSnap = runCatching { PhoneInfoHelper.battery(context) }.getOrNull()
            val batPart = if (batSnap != null && batSnap.percent >= 0) {
                val chg = if (batSnap.charging) " (charging)" else ""
                " Battery ${batSnap.percent}%$chg hai."
            } else ""
            val name = Prefs.userName(context).ifBlank { "Chandan" }
            val tasksCount = runCatching { DailyPlannerStore.getTasks(context).count { !it.done } }.getOrDefault(0)
            val taskPart = if (tasksCount > 0) "Aaj ke planner mein $tasksCount pending task hain." else "Planner abhi clean hai."
            return RoutineResult(
                true,
                "Good morning $name! Abhi $timeStr baj rahe hain.$batPart $taskPart Batao aaj sabse pehle kya khatam karein?"
            )
        }

        // 2. Study / Padhai Mode (Pomodoro)
        if (low.contains("study mode") || low.contains("padhai mode") || low.contains("focus mode on") || low.contains("padhai shuru")) {
            runCatching { TimerManager.startTimer(context, 25L * 60L, "Study Pomodoro") }
            return RoutineResult(
                true,
                "Padhai Mode active! 25 minute ka Pomodoro timer laga diya hai. Full focus karo, main yahan hoon."
            )
        }

        // 3. Sleep / Good Night Mode (1:1 WhatsApp Away Auto-Reply ON, never groups)
        if (low.contains("sleep mode") || low.contains("so raha hoon") || low.contains("sone ja raha") || low == "good night nova") {
            Prefs.setWhatsappAwayAutoReplyEnabled(context, true)
            Prefs.setWhatsappAwayAllowGroups(context, false)
            val name = Prefs.userName(context).ifBlank { "Chandan" }
            return RoutineResult(
                true,
                "Good night $name! Sleep Mode on kar diya hai — WhatsApp 1:1 away reply active hai, groups bilkul touch nahi honge. Aaram se so jao."
            )
        }

        // 4. Driving / Bike Mode (Hands-free Earbuds Barge-In + Chat Readout)
        if (low.contains("driving mode") || low.contains("bike mode") || low.contains("ride mode")) {
            Prefs.setBargeInEnabled(context, true)
            Prefs.setHeadsetReadNotifs(context, true)
            return RoutineResult(
                true,
                "Ride Mode on! Earbuds echo-safe barge-in aur incoming chat read-out active kar diya hai. Safe ride karo, kuch bhi bolna ho toh seedha bolo."
            )
        }

        return RoutineResult(false)
    }
}
