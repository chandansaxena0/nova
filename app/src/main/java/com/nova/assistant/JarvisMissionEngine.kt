package com.nova.assistant

import android.content.Context

/**
 * Nova v28.0 Autonomous Mission Control ("JARVIS, handle it").
 * Detects multi-part compound voice commands joined by "aur", "and", "phir", "also",
 * or prefixed with "mission", splits them into safe sub-tasks, updates live progress,
 * and returns a crisp J.A.R.V.I.S. debrief.
 */
object JarvisMissionEngine {

    private val splitRegex = Regex("\\s+(?:aur|and|phir|then|also|uske baad|after that)\\s+", RegexOption.IGNORE_CASE)
    private val missionKeywords = listOf("mission", "jarvis handle it", "handle it", "sab karo")

    data class MissionResult(
        val steps: List<String>,
        val completed: List<String>,
        val skipped: List<String>,
        val debrief: String
    )

    fun isCompoundMission(raw: String): Boolean {
        val clean = raw.trim()
        if (clean.isEmpty()) return false
        val lower = clean.lowercase()
        if (missionKeywords.any { lower.contains(it) }) return true
        val parts = decomposeLocal(clean)
        return parts.size >= 2
    }

    /** Fast deterministic splitter for compound Hinglish/English commands. */
    fun decomposeLocal(raw: String): List<String> {
        val stripped = raw
            .replace(Regex("^(?:nova|jarvis)\\s*[,:-]?\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^(?:mission|handle it)\\s*[,:-]?\\s*", RegexOption.IGNORE_CASE), "")
            .trim()
        if (stripped.isEmpty()) return emptyList()
        return stripped.split(splitRegex)
            .map { it.trim().trimEnd('.', ',', ';') }
            .filter { it.length >= 3 }
            .take(5)
    }

    /** Executes safe compound sub-tasks sequentially and returns a 1-line J.A.R.V.I.S. debrief. */
    fun executeMission(
        context: Context,
        rawCommand: String,
        stepExecutor: (String) -> String
    ): MissionResult {
        val steps = decomposeLocal(rawCommand)
        if (steps.isEmpty()) {
            return MissionResult(emptyList(), emptyList(), emptyList(), "Mission mein koi clear task nahi mila, Sir.")
        }

        val completed = mutableListOf<String>()
        val skipped = mutableListOf<String>()

        NovaState.setTaskProgress(true, "Mission Control", "Starting ${steps.size} steps...")
        try {
            steps.forEachIndexed { idx, step ->
                if (SensitiveActionGuard.isHardBlockedGoal(step)) {
                    skipped.add("$step (blocked for safety)")
                    return@forEachIndexed
                }
                NovaState.setTaskProgress(true, "Mission ${idx + 1}/${steps.size}", step)
                val out = runCatching { stepExecutor(step) }.getOrElse { "Error: ${it.message}" }
                completed.add(if (out.isNotBlank()) out.take(60) else step)
            }
        } finally {
            NovaState.setTaskProgress(false, "", "")
        }

        val debrief = buildDebrief(completed.size, skipped.size)
        return MissionResult(steps, completed, skipped, debrief)
    }

    fun executeStepViaResolver(
        context: Context,
        index: AppIndex,
        parser: CommandParser,
        step: String
    ): String {
        val latch = java.util.concurrent.CountDownLatch(1)
        var result = ""
        Resolver.resolve(context, index, parser, step) { cmd ->
            ActionExecutor.runAsync(context, index, cmd) { reply ->
                result = reply
                latch.countDown()
            }
        }
        latch.await(25L, java.util.concurrent.TimeUnit.SECONDS)
        return result.ifBlank { step }
    }

    internal fun buildDebrief(doneCount: Int, skippedCount: Int): String = when {
        doneCount == 0 && skippedCount > 0 -> "Safety ke liye $skippedCount step skip kiye gaye, Sir."
        doneCount == 0 -> "Mission complete nahi ho paya, Sir."
        skippedCount > 0 -> "Mission complete, Sir — $doneCount done, $skippedCount safety-blocked."
        else -> "Mission complete, Sir — $doneCount steps done."
    }
}
