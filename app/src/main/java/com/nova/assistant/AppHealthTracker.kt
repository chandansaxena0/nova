package com.nova.assistant

import android.content.Context

data class AppHealthRecord(
    val packageName: String,
    val consecutiveFailures: Int,
    val totalSuccesses: Int,
    val totalFailures: Int,
    val visionFirst: Boolean,
    val lastUpdatedMs: Long
)

/**
 * Per-App Reliability Telemetry & Auto-Healing Tracker (Nova v21.0 Apex):
 * - Tracks per-package Accessibility matching success/failure counts in SQLite (`app_health` table).
 * - Automatically escalates any package with 3+ consecutive Accessibility failures to Android 11+
 *   Vision-first (`takeScreenshot`) mode until Accessibility recovers cleanly.
 */
object AppHealthTracker {

    const val VISION_SWITCH_FAILURE_THRESHOLD = 3

    /** Pure JVM state transition helper for unit-testable reliability tracking. */
    fun applyOutcome(
        current: AppHealthRecord?,
        packageName: String,
        succeeded: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): AppHealthRecord {
        val pkg = packageName.trim()
        val prev = current ?: AppHealthRecord(
            packageName = pkg,
            consecutiveFailures = 0,
            totalSuccesses = 0,
            totalFailures = 0,
            visionFirst = false,
            lastUpdatedMs = nowMs
        )
        return if (succeeded) {
            prev.copy(
                consecutiveFailures = 0,
                totalSuccesses = prev.totalSuccesses + 1,
                visionFirst = false,
                lastUpdatedMs = nowMs
            )
        } else {
            val nextConsec = prev.consecutiveFailures + 1
            prev.copy(
                consecutiveFailures = nextConsec,
                totalFailures = prev.totalFailures + 1,
                visionFirst = nextConsec >= VISION_SWITCH_FAILURE_THRESHOLD,
                lastUpdatedMs = nowMs
            )
        }
    }

    fun shouldPreferVision(record: AppHealthRecord?): Boolean =
        record != null && (record.visionFirst || record.consecutiveFailures >= VISION_SWITCH_FAILURE_THRESHOLD)

    // ---- Android SQLite persistence via NovaMemoryDb ----

    fun recordStepSuccess(context: Context, packageName: String): AppHealthRecord? {
        if (packageName.isBlank()) return null
        return runCatching {
            val db = NovaMemoryDb.get(context)
            val updated = applyOutcome(db.getAppHealth(packageName), packageName, succeeded = true)
            db.upsertAppHealth(updated)
            updated
        }.getOrNull()
    }

    fun recordStepFailure(context: Context, packageName: String): AppHealthRecord? {
        if (packageName.isBlank()) return null
        return runCatching {
            val db = NovaMemoryDb.get(context)
            val updated = applyOutcome(db.getAppHealth(packageName), packageName, succeeded = false)
            db.upsertAppHealth(updated)
            updated
        }.getOrNull()
    }

    fun shouldPreferVisionForPackage(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return runCatching {
            shouldPreferVision(NovaMemoryDb.get(context).getAppHealth(packageName))
        }.getOrDefault(false)
    }

    fun getAllHealthRecords(context: Context): List<AppHealthRecord> =
        runCatching { NovaMemoryDb.get(context).getAllAppHealth() }.getOrDefault(emptyList())

    fun resetPackageHealth(context: Context, packageName: String) {
        runCatching { NovaMemoryDb.get(context).deleteAppHealth(packageName) }
    }

    fun getTelemetrySummary(context: Context): String {
        val records = getAllHealthRecords(context)
        if (records.isEmpty()) return "App Health: All tracked apps healthy (no Accessibility fallbacks triggered)."
        val visionApps = records.filter { it.visionFirst }.map { it.packageName }
        return buildString {
            append("App Health: ").append(records.size).append(" tracked apps")
            if (visionApps.isNotEmpty()) {
                append(" · Vision-first auto-enabled for: ").append(visionApps.joinToString(", "))
            } else {
                append(" · All apps Accessibility healthy")
            }
        }
    }
}
