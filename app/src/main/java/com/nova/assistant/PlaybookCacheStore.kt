package com.nova.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class RecordedPlaybookStep(
    val action: String,
    val nodeLabel: String = "",
    val viewId: String = "",
    val text: String = "",
    val direction: String = "",
    val normX: Double = -1.0,
    val normY: Double = -1.0,
    val submit: Boolean = false
)

data class PlaybookEntry(
    val id: Long,
    val intentKey: String,
    val rawGoal: String,
    val targetPackage: String,
    val steps: List<RecordedPlaybookStep>,
    val successCount: Int,
    val lastUsedMs: Long
)

data class PlaybookMatch(
    val entry: PlaybookEntry,
    val similarity: Double
)

/**
 * Learned Playbook Cache for 0-Token Instant Replay (Nova v21.0 Apex):
 * - Stores verified autonomous task step sequences in SQLite (`playbooks` table).
 * - Matches repeat/similar intents locally (similarity >= 0.82) and replays via Accessibility + White Cursor
 *   with 0 cloud LLM tokens.
 * - Verifies expected target node/viewId before each replayed step and seamlessly hands off to live AI
 *   if an app's UI has changed (self-healing fallback).
 */
object PlaybookCacheStore {

    const val DEFAULT_MATCH_THRESHOLD = 0.82

    private val FILLER_WORDS = setOf(
        "please", "pls", "nova", "hey", "karo", "kardo", "karna", "do", "the", "a", "an",
        "zara", "jaldi", "abhi", "meri", "mere", "mera", "mujhe", "ko", "mein", "me", "se", "par", "pe", "aur", "and"
    )

    /** Normalizes any natural Hinglish/English command into a canonical intent key. */
    fun normalizeIntentKey(goal: String): String {
        val cleaned = goal.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return ""
        val tokens = cleaned.split(' ').filter { it.isNotBlank() && it !in FILLER_WORDS }
        return (if (tokens.isNotEmpty()) tokens else cleaned.split(' '))
            .joinToString(" ")
            .take(160)
    }

    /**
     * Computes combined token-Jaccard & normalized character similarity between two goals in [0.0, 1.0].
     * Pure JVM so unit tests run directly without Android dependencies.
     */
    fun computeSimilarity(goalA: String, goalB: String): Double {
        val ka = normalizeIntentKey(goalA)
        val kb = normalizeIntentKey(goalB)
        if (ka.isEmpty() || kb.isEmpty()) return 0.0
        if (ka == kb) return 1.0

        val tokA = ka.split(' ').toSet()
        val tokB = kb.split(' ').toSet()
        val intersection = tokA.intersect(tokB).size.toDouble()
        val union = tokA.union(tokB).size.toDouble().coerceAtLeast(1.0)
        val jaccard = intersection / union

        val charSim = Normalizer.similarity(ka.replace(" ", ""), kb.replace(" ", ""))
        val maxTokOverlap = if (tokA.isNotEmpty() && tokB.isNotEmpty()) {
            intersection / minOf(tokA.size, tokB.size).toDouble()
        } else 0.0

        return (0.50 * jaccard + 0.30 * charSim + 0.20 * maxTokOverlap).coerceIn(0.0, 1.0)
    }

    /** Finds the highest-scoring matching playbook above [minSimilarity]. */
    fun findBestMatch(
        goal: String,
        candidates: List<PlaybookEntry>,
        minSimilarity: Double = DEFAULT_MATCH_THRESHOLD
    ): PlaybookMatch? {
        if (goal.isBlank() || candidates.isEmpty()) return null
        var best: PlaybookMatch? = null
        for (entry in candidates) {
            if (entry.steps.isEmpty()) continue
            val sim = computeSimilarity(goal, entry.rawGoal)
                .coerceAtLeast(computeSimilarity(goal, entry.intentKey))
            if (sim >= minSimilarity && (best == null || sim > best.similarity)) {
                best = PlaybookMatch(entry, sim)
            }
        }
        return best
    }

    /**
     * Self-Healing Verification Gate:
     * Before executing a cached step, confirms that the expected [viewId] or [nodeLabel] exists on screen.
     * Returns null when the UI has changed so Autopilot hands off smoothly to live AI + Vision.
     */
    fun verifyStepTargetMatches(step: RecordedPlaybookStep, graph: IndexedScreenGraph): IndexedUiNode? {
        val action = step.action.lowercase(Locale.ROOT)
        if (action in setOf("scroll", "back", "home", "enter", "open_app", "wait")) {
            // Non-node structural steps do not require node matching
            return graph.nodes.firstOrNull()
        }
        val cleanId = step.viewId.trim().lowercase(Locale.ROOT)
        val cleanLabel = step.nodeLabel.trim().lowercase(Locale.ROOT)

        if (cleanId.isNotEmpty()) {
            val byId = graph.nodes.firstOrNull { n ->
                val nid = n.viewId.trim().lowercase(Locale.ROOT)
                nid.isNotEmpty() && (nid == cleanId || nid.endsWith("/$cleanId")) &&
                    (action != "type_text" || n.editable) &&
                    (action != "tap_node" || n.clickable || cleanLabel.isEmpty() ||
                        n.label.lowercase(Locale.ROOT).contains(cleanLabel))
            }
            if (byId != null && !byId.adMarker) return byId
        }

        if (cleanLabel.isNotEmpty()) {
            val exact = graph.nodes.firstOrNull { n ->
                !n.adMarker &&
                    n.label.trim().lowercase(Locale.ROOT) == cleanLabel &&
                    (action != "type_text" || n.editable)
            }
            if (exact != null) return exact

            val fuzzy = graph.nodes.firstOrNull { n ->
                !n.adMarker &&
                    (action != "type_text" || n.editable) &&
                    n.label.isNotBlank() &&
                    (n.label.lowercase(Locale.ROOT).contains(cleanLabel) ||
                        cleanLabel.contains(n.label.lowercase(Locale.ROOT)) ||
                        Normalizer.similarity(Normalizer.key(n.label), Normalizer.key(cleanLabel)) >= 0.80)
            }
            if (fuzzy != null) return fuzzy
        }

        return null
    }

    fun stepsToJson(steps: List<RecordedPlaybookStep>): String {
        val arr = JSONArray()
        for (s in steps) {
            arr.put(
                JSONObject()
                    .put("action", s.action)
                    .put("nodeLabel", s.nodeLabel)
                    .put("viewId", s.viewId)
                    .put("text", s.text)
                    .put("direction", s.direction)
                    .put("normX", s.normX)
                    .put("normY", s.normY)
                    .put("submit", s.submit)
            )
        }
        return arr.toString()
    }

    fun stepsFromJson(raw: String): List<RecordedPlaybookStep> {
        val out = ArrayList<RecordedPlaybookStep>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val act = o.optString("action").trim()
                if (act.isEmpty()) continue
                out.add(
                    RecordedPlaybookStep(
                        action = act,
                        nodeLabel = o.optString("nodeLabel"),
                        viewId = o.optString("viewId"),
                        text = o.optString("text"),
                        direction = o.optString("direction"),
                        normX = o.optDouble("normX", -1.0),
                        normY = o.optDouble("normY", -1.0),
                        submit = o.optBoolean("submit", false)
                    )
                )
            }
        }
        return out
    }

    // ---- Android SQLite persistence via NovaMemoryDb ----

    fun savePlaybook(
        context: Context,
        goal: String,
        targetPackage: String,
        steps: List<RecordedPlaybookStep>
    ): Long {
        if (goal.isBlank() || steps.isEmpty() || SensitiveActionGuard.isHardBlockedGoal(goal)) return -1L
        val key = normalizeIntentKey(goal)
        if (key.isEmpty()) return -1L
        return runCatching {
            NovaMemoryDb.get(context).upsertPlaybook(key, goal.trim(), targetPackage.trim(), stepsToJson(steps))
        }.getOrDefault(-1L)
    }

    fun findMatchingPlaybook(
        context: Context,
        goal: String,
        minSimilarity: Double = DEFAULT_MATCH_THRESHOLD
    ): PlaybookMatch? {
        if (SensitiveActionGuard.isHardBlockedGoal(goal)) return null
        val list = listPlaybooks(context)
        return findBestMatch(goal, list, minSimilarity)
    }

    fun listPlaybooks(context: Context): List<PlaybookEntry> =
        runCatching { NovaMemoryDb.get(context).getPlaybooks() }.getOrDefault(emptyList())

    fun recordReplaySuccess(context: Context, id: Long) {
        runCatching { NovaMemoryDb.get(context).incrementPlaybookSuccess(id) }
    }

    fun deletePlaybook(context: Context, id: Long) {
        runCatching { NovaMemoryDb.get(context).deletePlaybook(id) }
    }

    fun clearPlaybooks(context: Context) {
        runCatching { NovaMemoryDb.get(context).clearPlaybooks() }
    }
}
