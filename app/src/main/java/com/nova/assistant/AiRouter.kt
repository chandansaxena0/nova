package com.nova.assistant

import android.content.Context
import java.net.HttpURLConnection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class AiTaskType {
    LOCAL_ONLY,
    GENERAL_CHAT,
    RESEARCH,
    VISION,
    REASONING
}

data class ProviderHealth(
    val provider: String,
    val successCount: Int = 0,
    val errorCount: Int = 0,
    val lastLatencyMs: Long = 0L,
    val lastError: String = "",
    val lastCheckedMs: Long = 0L,
    val consecutiveErrors: Int = 0,
    val circuitOpenUntilMs: Long = 0L
)

object AiRouter {

    private const val PREF_USAGE = "nova_ai_usage"
    const val CIRCUIT_FAILURE_THRESHOLD = 3
    const val CIRCUIT_COOLDOWN_MS = 5 * 60 * 1000L // 5 minutes

    private val healthMap = ConcurrentHashMap<String, ProviderHealth>()
    private val activeConnRef = AtomicReference<HttpURLConnection?>(null)
    private val cancelRequested = AtomicBoolean(false)

    private fun estimatedUsdPerMillionTokens(provider: String, model: String): Double {
        val m = model.lowercase(Locale.ROOT)
        return when {
            m.contains(":free") || m == "openrouter/free" -> 0.0
            provider == OpenAiCompat.GROQ -> 0.27
            provider == OpenAiCompat.OPENAI && m.contains("mini") -> 0.30
            provider == OpenAiCompat.OPENAI -> 2.50
            provider == OpenAiCompat.GEMINI && m.contains("flash-lite") -> 0.15
            provider == OpenAiCompat.GEMINI && m.contains("flash") -> 0.35
            provider == OpenAiCompat.GEMINI && m.contains("pro") -> 2.50
            provider == OpenAiCompat.GROK && m.contains("fast") -> 0.40
            provider == OpenAiCompat.GROK -> 3.00
            provider == OpenAiCompat.CLAUDE && m.contains("haiku") -> 0.80
            provider == OpenAiCompat.CLAUDE && m.contains("opus") -> 15.00
            provider == OpenAiCompat.CLAUDE -> 3.00
            else -> 0.50
        }
    }

    fun registerActiveConnection(conn: HttpURLConnection?) {
        cancelRequested.set(false)
        activeConnRef.set(conn)
    }

    fun clearActiveConnection(conn: HttpURLConnection?) {
        activeConnRef.compareAndSet(conn, null)
    }

    fun cancelActiveRequest() {
        cancelRequested.set(true)
        runCatching { DynamicSkillRunner.cancelActiveRun() }
        runCatching { activeConnRef.getAndSet(null)?.disconnect() }
        runCatching { HttpClient.cancelActiveCall() }
    }

    fun resetCancellation() {
        cancelRequested.set(false)
    }

    fun isCancelled(): Boolean = cancelRequested.get()

    fun backoffDelayMs(attempt: Int): Long = (1200L * (1L shl attempt.coerceIn(0, 3))).coerceAtMost(8000L)

    /** Returns true if [provider] hit consecutive failure threshold and is in cooldown. */
    fun isCircuitOpen(provider: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val h = healthMap[provider] ?: return false
        return h.circuitOpenUntilMs > nowMs
    }

    /** Manually clears circuit-breaker state for [provider] (or all providers if null). */
    fun resetCircuit(provider: String? = null) {
        if (provider == null) {
            healthMap.clear()
        } else {
            val prev = healthMap[provider] ?: return
            healthMap[provider] = prev.copy(consecutiveErrors = 0, circuitOpenUntilMs = 0L, lastError = "")
        }
    }

    /**
     * Reorders [providers] so healthy providers run first while circuit-open providers
     * move to the end as a last-resort fallback (never leaving the user stranded).
     */
    fun prioritizeHealthyProviders(providers: List<String>, nowMs: Long = System.currentTimeMillis()): List<String> {
        if (providers.size <= 1) return providers
        val healthy = ArrayList<String>(providers.size)
        val tripped = ArrayList<String>(providers.size)
        for (p in providers) {
            if (isCircuitOpen(p, nowMs)) tripped.add(p) else healthy.add(p)
        }
        return healthy + tripped
    }

    /** 2-provider selector preserved for backwards compatibility. */
    fun selectProviders(primary: String, secondary: String, hasPrimaryKey: Boolean, hasSecondaryKey: Boolean): List<String> =
        selectProviders(primary, secondary, "none", hasPrimaryKey, hasSecondaryKey, hasTertiaryKey = false)

    /** 3-tier Primary -> Secondary -> Tertiary automatic fallback chain. */
    fun selectProviders(
        primary: String,
        secondary: String,
        tertiary: String,
        hasPrimaryKey: Boolean,
        hasSecondaryKey: Boolean,
        hasTertiaryKey: Boolean
    ): List<String> {
        val list = ArrayList<String>(3)
        if (hasPrimaryKey) list.add(primary)
        if (secondary.isNotEmpty() && secondary != "none" && secondary !in list && hasSecondaryKey) {
            list.add(secondary)
        }
        if (tertiary.isNotEmpty() && tertiary != "none" && tertiary !in list && hasTertiaryKey) {
            list.add(tertiary)
        }
        return list
    }

    private fun hasProviderCredential(context: Context, provider: String): Boolean {
        if (provider == "none" || provider.isBlank()) return false
        if (provider == OpenAiCompat.CUSTOM && Prefs.customAiBaseUrl(context).isNotBlank()) return true
        return Prefs.aiKey(context, provider).isNotEmpty()
    }

    fun resolveProviderChain(context: Context, task: AiTaskType): List<String> {
        if (task == AiTaskType.LOCAL_ONLY) return emptyList()
        val primary = Prefs.aiProvider(context)
        val secondary = Prefs.secondaryAiProvider(context)
        val tertiary = Prefs.tertiaryAiProvider(context)
        val base = selectProviders(
            primary = primary,
            secondary = secondary,
            tertiary = tertiary,
            hasPrimaryKey = hasProviderCredential(context, primary),
            hasSecondaryKey = secondary != "none" && hasProviderCredential(context, secondary),
            hasTertiaryKey = tertiary != "none" && hasProviderCredential(context, tertiary)
        ).toMutableList()
        for (backup in listOf(OpenAiCompat.GEMINI, OpenAiCompat.GROQ, OpenAiCompat.OPENROUTER)) {
            if (backup !in base && hasProviderCredential(context, backup)) {
                base.add(backup)
            }
        }
        return prioritizeHealthyProviders(base)
    }

    /**
     * Task-aware model routing:
     *   - VISION ensures vision-capable models on Groq / OpenAI when a text-only model is active.
     *   - REASONING / GENERAL_CHAT keep user-selected model or upgrade fast-lite cleanly where requested.
     */
    fun resolveModelForTask(provider: String, configuredModel: String, task: AiTaskType): String {
        val clean = configuredModel.trim().ifEmpty { OpenAiCompat.defaultModel(provider) }
        val lower = clean.lowercase(Locale.ROOT)
        return when (task) {
            AiTaskType.VISION -> when (provider) {
                OpenAiCompat.GEMINI -> if (lower.contains("hydrogen")) GeminiClient.DEFAULT_MODEL else clean
                OpenAiCompat.GROQ -> if (lower.contains("vision") || lower.contains("scout") || lower.contains("maverick")) clean
                else "meta-llama/llama-4-scout-17b-16e-instruct"
                OpenAiCompat.OPENAI -> if (lower.startsWith("o1") || lower.startsWith("o3")) OpenAiCompat.OPENAI_DEFAULT_MODEL else clean
                else -> clean
            }
            AiTaskType.REASONING, AiTaskType.RESEARCH, AiTaskType.GENERAL_CHAT -> when (provider) {
                OpenAiCompat.GEMINI -> if (lower.contains("hydrogen")) GeminiClient.DEFAULT_MODEL else clean
                else -> clean
            }
            else -> if (provider == OpenAiCompat.GEMINI && lower.contains("hydrogen")) GeminiClient.DEFAULT_MODEL else clean
        }
    }

    /** Per-task Custom API profile routing (Fast Text vs Vision). */
    fun resolveCustomProfileForTask(context: Context, task: AiTaskType): Prefs.CustomApiProfile? {
        val profiles = Prefs.customApiProfiles(context)
        if (profiles.isEmpty()) return null
        val targetId = when (task) {
            AiTaskType.VISION -> Prefs.visionProfileId(context)
            else -> Prefs.fastTextProfileId(context)
        }
        if (targetId.isNotBlank()) {
            profiles.firstOrNull { it.id == targetId }?.let { return it }
        }
        val activeId = Prefs.activeCustomProfileId(context)
        return profiles.firstOrNull { it.id == activeId } ?: profiles.firstOrNull()
    }

    /** Pure-JVM 429 rate-limit failover across saved Custom API profiles. */
    fun nextProfileOnRateLimit(
        profiles: List<Prefs.CustomApiProfile>,
        failedProfileId: String
    ): Prefs.CustomApiProfile? {
        if (profiles.size <= 1) return null
        val idx = profiles.indexOfFirst { it.id == failedProfileId }
        val nextIdx = if (idx < 0) 0 else (idx + 1) % profiles.size
        val cand = profiles[nextIdx]
        return if (cand.id == failedProfileId) null else cand
    }

    fun canMakeRequest(context: Context): Pair<Boolean, String> {
        val limit = Prefs.dailyAiLimit(context)
        if (limit <= 0) return true to ""
        val used = todayRequestCount(context)
        return if (used >= limit) {
            false to "Daily AI request limit ($limit) poora ho gaya hai. Settings me limit badhao ya kal try karo."
        } else {
            true to ""
        }
    }

    fun recordSuccess(context: Context, provider: String, model: String, latencyMs: Long, inputChars: Int, outputChars: Int) {
        val prev = healthMap[provider] ?: ProviderHealth(provider)
        healthMap[provider] = prev.copy(
            successCount = prev.successCount + 1,
            lastLatencyMs = latencyMs,
            lastError = "",
            lastCheckedMs = System.currentTimeMillis(),
            consecutiveErrors = 0,
            circuitOpenUntilMs = 0L
        )
        val estTokens = ((inputChars + outputChars) / 4).coerceAtLeast(1)
        val estUsd = (estTokens / 1_000_000.0) * estimatedUsdPerMillionTokens(provider, model)
        addDailyUsage(context, estTokens, estUsd)
    }

    fun recordError(provider: String, message: String, nowMs: Long = System.currentTimeMillis()) {
        val prev = healthMap[provider] ?: ProviderHealth(provider)
        val nextConsec = prev.consecutiveErrors + 1
        val openUntil = if (nextConsec >= CIRCUIT_FAILURE_THRESHOLD) nowMs + CIRCUIT_COOLDOWN_MS else prev.circuitOpenUntilMs
        healthMap[provider] = prev.copy(
            errorCount = prev.errorCount + 1,
            lastError = message.take(120),
            lastCheckedMs = nowMs,
            consecutiveErrors = nextConsec,
            circuitOpenUntilMs = openUntil
        )
    }

    fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun addDailyUsage(context: Context, tokens: Int, usd: Double) {
        val p = context.getSharedPreferences(PREF_USAGE, Context.MODE_PRIVATE)
        val day = todayKey()
        val storedDay = p.getString("day", "")
        val reqs = if (storedDay == day) p.getInt("reqs", 0) + 1 else 1
        val toks = if (storedDay == day) p.getInt("tokens", 0) + tokens else tokens
        val cost = if (storedDay == day) p.getFloat("usd", 0f) + usd.toFloat() else usd.toFloat()
        p.edit()
            .putString("day", day)
            .putInt("reqs", reqs)
            .putInt("tokens", toks)
            .putFloat("usd", cost)
            .apply()
    }

    fun todayRequestCount(context: Context): Int {
        val p = context.getSharedPreferences(PREF_USAGE, Context.MODE_PRIVATE)
        return if (p.getString("day", "") == todayKey()) p.getInt("reqs", 0) else 0
    }

    fun providerHealthFor(provider: String): ProviderHealth? = healthMap[provider]

    fun usageAndHealthSummary(context: Context): String {
        val p = context.getSharedPreferences(PREF_USAGE, Context.MODE_PRIVATE)
        val sameDay = p.getString("day", "") == todayKey()
        val reqs = if (sameDay) p.getInt("reqs", 0) else 0
        val toks = if (sameDay) p.getInt("tokens", 0) else 0
        val usd = if (sameDay) p.getFloat("usd", 0f) else 0f
        val limit = Prefs.dailyAiLimit(context)
        val primary = Prefs.aiProvider(context)
        val secondary = Prefs.secondaryAiProvider(context)
        val tertiary = Prefs.tertiaryAiProvider(context)
        val h = healthMap[primary]
        val healthStr = when {
            h == null -> "Ready"
            isCircuitOpen(primary) -> "Cooldown (auto-skipping to fallback after ${h.consecutiveErrors} errors)"
            h.lastError.isEmpty() -> "Healthy (${h.lastLatencyMs}ms, ${h.successCount} ok)"
            else -> "Degraded (${h.errorCount} errs: ${h.lastError.take(55)})"
        }

        return buildString {
            append("Primary: ").append(OpenAiCompat.label(primary)).append(" (").append(Prefs.activeModel(context)).append(")")
            val fallbacks = listOf(secondary, tertiary).filter { it != "none" && it != primary }.distinct()
            if (fallbacks.isNotEmpty()) {
                append(" | Fallback: ").append(fallbacks.joinToString(" → ") { OpenAiCompat.label(it) })
            }
            append('\n')
            append("AI Health: ").append(healthStr).append('\n')
            append("Today Usage: ").append(reqs).append(if (limit > 0) "/$limit" else "").append(" calls • ~").append(toks).append(" tokens")
            append(String.format(Locale.US, " • Est. $%.4f", usd))
        }
    }
}
