package com.nova.assistant

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/** Local on-device preferences. Sensitive API keys are encrypted via Android Keystore (SecureVault). */
object Prefs {
    const val THEME_LIGHT = "light"
    const val THEME_AUTO = "auto"
    const val THEME_DARK = "dark"

    private fun p(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    fun wake(c: Context): Boolean = p(c).getBoolean("wake", false)
    fun setWake(c: Context, value: Boolean) {
        p(c).edit().putBoolean("wake", value).commit()
    }

    /** Master Privacy & Pause Everything switch. */
    fun privacyPaused(c: Context): Boolean = p(c).getBoolean("privacy_paused", false)
    fun setPrivacyPaused(c: Context, paused: Boolean) {
        p(c).edit().putBoolean("privacy_paused", paused).commit()
    }

    /** Editorial Theme Mode: dark (Obsidian Default) | light (Warm Paper) | auto (System). */
    fun themeMode(c: Context): String {
        val v = p(c).getString("theme_mode", THEME_DARK) ?: THEME_DARK
        return if (v in setOf(THEME_LIGHT, THEME_DARK, THEME_AUTO)) v else THEME_DARK
    }

    fun setThemeMode(c: Context, mode: String) {
        val clean = if (mode in setOf(THEME_LIGHT, THEME_DARK, THEME_AUTO)) mode else THEME_DARK
        p(c).edit().putString("theme_mode", clean).apply()
        applyThemeMode(clean)
    }

    fun applyThemeMode(c: Context) {
        applyThemeMode(themeMode(c))
    }

    fun applyThemeMode(mode: String) {
        val nightMode = when (mode) {
            THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            THEME_AUTO -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            else -> AppCompatDelegate.MODE_NIGHT_NO
        }
        AppCompatDelegate.setDefaultNightMode(nightMode)
    }

    /** Local on-device user profile for personalized editorial greeting (never uploaded). */
    fun userName(c: Context): String = p(c).getString("user_name", "")?.trim().orEmpty()
    fun setUserName(c: Context, name: String) {
        p(c).edit().putString("user_name", name.trim().take(40)).apply()
    }

    fun userSubtitle(c: Context): String =
        p(c).getString("user_subtitle", "")?.trim().orEmpty().ifEmpty { "Local Encrypted Profile • On-device" }

    fun setUserSubtitle(c: Context, subtitle: String) {
        p(c).edit().putString("user_subtitle", subtitle.trim().take(60)).apply()
    }

    /** Snaps any float cleanly to an exact 0.05 step within [min, max] so Material3 Slider never crashes. */
    fun snapStep05(value: Float, min: Float, max: Float): Float {
        val clamped = if (value.isNaN() || value.isInfinite()) min else value.coerceIn(min, max)
        val steps = Math.round(clamped * 20.0f)
        return (steps / 20.0f).coerceIn(min, max)
    }

    /** Wake word detection sensitivity threshold (0.45 = high sensitivity .. 0.85 = strict low false-trigger). */
    fun wakeThreshold(c: Context): Float =
        snapStep05(p(c).getFloat("wake_threshold", 0.60f), 0.45f, 0.85f)

    fun setWakeThreshold(c: Context, value: Float) {
        p(c).edit().putFloat("wake_threshold", snapStep05(value, 0.45f, 0.85f)).apply()
    }

    /** Short spoken confirmation after wake word ("Yes, I'm listening." / "Ji, sun raha hoon."). */
    fun wakeVoiceReply(c: Context): Boolean = p(c).getBoolean("wake_voice_reply", true)
    fun setWakeVoiceReply(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("wake_voice_reply", enabled).apply()
    }

    /** Continuous follow-up listening session timeout: 15, 30, or 40 seconds (default 30s). */
    fun sessionDurationSeconds(c: Context): Int = when (p(c).getInt("session_seconds", 30)) {
        15 -> 15
        40 -> 40
        else -> 30
    }

    fun sessionDurationMs(c: Context): Long = sessionDurationSeconds(c) * 1000L

    fun setSessionDurationSeconds(c: Context, seconds: Int) {
        val clean = when {
            seconds <= 15 -> 15
            seconds >= 40 -> 40
            else -> 30
        }
        p(c).edit().putInt("session_seconds", clean).apply()
    }

    /** Single-turn speech recognition silence/listening timeout (6, 10, 15, or 20s; default 10s). */
    fun listenTimeoutSeconds(c: Context): Int = when (p(c).getInt("listen_timeout_sec", 10)) {
        6 -> 6
        15 -> 15
        20 -> 20
        else -> 10
    }

    fun listenTimeoutMs(c: Context): Long = listenTimeoutSeconds(c) * 1000L

    fun setListenTimeoutSeconds(c: Context, seconds: Int) {
        val clean = when {
            seconds <= 6 -> 6
            seconds <= 10 -> 10
            seconds <= 15 -> 15
            else -> 20
        }
        p(c).edit().putInt("listen_timeout_sec", clean).apply()
    }

    fun continuousMode(c: Context): Boolean = p(c).getBoolean("continuous_mode", true)
    fun setContinuousMode(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("continuous_mode", enabled).apply()
    }

    /** Hinglish (default), English, or Hindi reply preference (always spoken/written in Roman script). */
    fun replyLanguage(c: Context): String = p(c).getString("reply_lang", "hinglish") ?: "hinglish"
    fun setReplyLanguage(c: Context, lang: String) {
        p(c).edit().putString("reply_lang", lang).apply()
    }

    /** TTS speech rate (0.75f .. 1.5f, default 1.05f). */
    fun ttsSpeed(c: Context): Float =
        snapStep05(p(c).getFloat("tts_speed", 1.05f), 0.75f, 1.50f)

    fun setTtsSpeed(c: Context, speed: Float) {
        p(c).edit().putFloat("tts_speed", snapStep05(speed, 0.75f, 1.50f)).apply()
    }

    fun ttsVoice(c: Context): String = p(c).getString("tts_voice", "").orEmpty()
    fun setTtsVoice(c: Context, name: String) {
        p(c).edit().putString("tts_voice", name).apply()
    }

    fun soundFeedback(c: Context): Boolean = p(c).getBoolean("sound_feedback", true)
    fun setSoundFeedback(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("sound_feedback", enabled).apply()
    }

    fun batterySaver(c: Context): Boolean = p(c).getBoolean("battery_saver", false)
    fun setBatterySaver(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("battery_saver", enabled).apply()
    }

    fun lowBatteryAlert(c: Context): Boolean = p(c).getBoolean("low_battery_alert", true)
    fun setLowBatteryAlert(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("low_battery_alert", enabled).apply()
    }

    fun saveHistory(c: Context): Boolean = !privacyPaused(c) && p(c).getBoolean("save_history", true)
    fun saveHistoryRaw(c: Context): Boolean = p(c).getBoolean("save_history", true)
    fun setSaveHistory(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("save_history", enabled).apply()
    }

    /** Persisted diagnostic reason whenever background service stops or encounters an error. */
    fun lastServiceFailure(c: Context): String = p(c).getString("last_service_failure", "").orEmpty()
    fun setLastServiceFailure(c: Context, reason: String) {
        p(c).edit().putString("last_service_failure", reason.trim()).apply()
    }

    fun geminiKey(c: Context): String = SecureVault.decrypt(p(c).getString("gemini_key", ""))

    fun geminiModel(c: Context): String {
        val m = p(c).getString("gemini_model", "")?.trim().orEmpty()
        val deprecated = setOf(
            "",
            "gemini-4-hydrogen", "gemini-4-hydrogen-preview",
            "gemini-3.5-flash",
            "gemini-2.0-flash", "gemini-2.0-flash-001", "gemini-2.0-flash-lite",
            "gemini-1.5-flash", "gemini-1.5-pro", "gemini-1.5-flash-8b", "gemini-pro", "gemini-1.0-pro"
        )
        return if (m.lowercase() in deprecated) GeminiClient.DEFAULT_MODEL else m
    }

    fun setGemini(c: Context, key: String, model: String) {
        val cleanModel = model.trim().ifEmpty { GeminiClient.DEFAULT_MODEL }
        p(c).edit()
            .putString("gemini_key", SecureVault.encrypt(key.trim()))
            .putString("gemini_model", cleanModel)
            .apply()
    }

    // ---- Onboarding State ----
    fun onboardingDone(c: Context): Boolean = p(c).getBoolean("onboarding_v12_done", false)
    fun setOnboardingDone(c: Context, done: Boolean) {
        p(c).edit().putBoolean("onboarding_v12_done", done).apply()
    }

    // ---- 7 AI Providers: Gemini / OpenAI / Groq / Claude / OpenRouter / Grok / Custom ----
    private val validProviders = setOf(
        OpenAiCompat.GEMINI,
        OpenAiCompat.OPENAI,
        OpenAiCompat.GROQ,
        OpenAiCompat.CLAUDE,
        OpenAiCompat.OPENROUTER,
        OpenAiCompat.GROK,
        OpenAiCompat.CUSTOM
    )

    fun aiProvider(c: Context): String {
        val v = p(c).getString("ai_provider", OpenAiCompat.GEMINI) ?: OpenAiCompat.GEMINI
        return if (v in validProviders) v else OpenAiCompat.GEMINI
    }

    fun setAiProvider(c: Context, provider: String) {
        val clean = if (provider in validProviders) provider else OpenAiCompat.GEMINI
        p(c).edit().putString("ai_provider", clean).apply()
    }

    fun customAiBaseUrl(c: Context): String =
        p(c).getString("custom_ai_base_url", "")?.trim()?.trimEnd('/').orEmpty()
            .ifEmpty { OpenAiCompat.CUSTOM_DEFAULT_BASE_URL }

    fun setCustomAiBaseUrl(c: Context, url: String) {
        val clean = url.trim().trimEnd('/').ifEmpty { OpenAiCompat.CUSTOM_DEFAULT_BASE_URL }
        p(c).edit().putString("custom_ai_base_url", clean).apply()
    }

    fun aiKey(c: Context, provider: String): String = when (provider) {
        OpenAiCompat.GROK -> SecureVault.decrypt(p(c).getString("grok_key", ""))
        OpenAiCompat.OPENROUTER -> SecureVault.decrypt(p(c).getString("openrouter_key", ""))
        OpenAiCompat.OPENAI -> SecureVault.decrypt(p(c).getString("openai_key", ""))
        OpenAiCompat.GROQ -> SecureVault.decrypt(p(c).getString("groq_key", ""))
        OpenAiCompat.CLAUDE -> SecureVault.decrypt(p(c).getString("claude_key", ""))
        OpenAiCompat.CUSTOM -> SecureVault.decrypt(p(c).getString("custom_ai_key", ""))
        else -> geminiKey(c)
    }

    fun aiModel(c: Context, provider: String): String = when (provider) {
        OpenAiCompat.GROK -> p(c).getString("grok_model", "")?.trim().orEmpty().ifEmpty { OpenAiCompat.GROK_DEFAULT_MODEL }
        OpenAiCompat.OPENROUTER -> p(c).getString("openrouter_model", "")?.trim().orEmpty().ifEmpty { OpenAiCompat.OPENROUTER_DEFAULT_MODEL }
        OpenAiCompat.OPENAI -> p(c).getString("openai_model", "")?.trim().orEmpty().ifEmpty { OpenAiCompat.OPENAI_DEFAULT_MODEL }
        OpenAiCompat.GROQ -> p(c).getString("groq_model", "")?.trim().orEmpty().ifEmpty { OpenAiCompat.GROQ_DEFAULT_MODEL }
        OpenAiCompat.CLAUDE -> p(c).getString("claude_model", "")?.trim().orEmpty().ifEmpty { OpenAiCompat.CLAUDE_DEFAULT_MODEL }
        OpenAiCompat.CUSTOM -> p(c).getString("custom_ai_model", "")?.trim().orEmpty().ifEmpty { OpenAiCompat.CUSTOM_DEFAULT_MODEL }
        else -> geminiModel(c)
    }

    fun setAiKeyModel(c: Context, provider: String, key: String, model: String) {
        when (provider) {
            OpenAiCompat.GROK -> p(c).edit()
                .putString("grok_key", SecureVault.encrypt(key.trim()))
                .putString("grok_model", model.trim().ifEmpty { OpenAiCompat.GROK_DEFAULT_MODEL })
                .apply()
            OpenAiCompat.OPENROUTER -> p(c).edit()
                .putString("openrouter_key", SecureVault.encrypt(key.trim()))
                .putString("openrouter_model", model.trim().ifEmpty { OpenAiCompat.OPENROUTER_DEFAULT_MODEL })
                .apply()
            OpenAiCompat.OPENAI -> p(c).edit()
                .putString("openai_key", SecureVault.encrypt(key.trim()))
                .putString("openai_model", model.trim().ifEmpty { OpenAiCompat.OPENAI_DEFAULT_MODEL })
                .apply()
            OpenAiCompat.GROQ -> p(c).edit()
                .putString("groq_key", SecureVault.encrypt(key.trim()))
                .putString("groq_model", model.trim().ifEmpty { OpenAiCompat.GROQ_DEFAULT_MODEL })
                .apply()
            OpenAiCompat.CLAUDE -> p(c).edit()
                .putString("claude_key", SecureVault.encrypt(key.trim()))
                .putString("claude_model", model.trim().ifEmpty { OpenAiCompat.CLAUDE_DEFAULT_MODEL })
                .apply()
            OpenAiCompat.CUSTOM -> p(c).edit()
                .putString("custom_ai_key", SecureVault.encrypt(key.trim()))
                .putString("custom_ai_model", model.trim().ifEmpty { OpenAiCompat.CUSTOM_DEFAULT_MODEL })
                .apply()
            else -> setGemini(c, key, model)
        }
    }

    /** Key / model of the provider selected in Settings. */
    fun activeKey(c: Context): String = aiKey(c, aiProvider(c))
    fun activeModel(c: Context): String = aiModel(c, aiProvider(c))
    fun hasAi(c: Context): Boolean = AiRouter.resolveProviderChain(c, AiTaskType.GENERAL_CHAT).isNotEmpty()

    fun emergencyName(c: Context): String = p(c).getString("emergency_name", "").orEmpty()
    fun emergencyNumber(c: Context): String = p(c).getString("emergency_number", "").orEmpty()
    fun setEmergencyContact(c: Context, name: String, number: String) {
        p(c).edit()
            .putString("emergency_name", name.trim())
            .putString("emergency_number", number.trim())
            .apply()
    }

    // RailRadar Live Train API settings (encrypted on-device)
    fun railRadarKey(c: Context): String = SecureVault.decrypt(p(c).getString("railradar_key", ""))
    fun railRadarBaseUrl(c: Context): String =
        p(c).getString("railradar_base_url", "")?.trim()?.trimEnd('/').orEmpty()
            .ifEmpty { RailRadarHelper.DEFAULT_BASE_URL }

    fun setRailRadar(c: Context, key: String, baseUrl: String) {
        val cleanUrl = baseUrl.trim().trimEnd('/').ifEmpty { RailRadarHelper.DEFAULT_BASE_URL }
        p(c).edit()
            .putString("railradar_key", SecureVault.encrypt(key.trim()))
            .putString("railradar_base_url", cleanUrl)
            .apply()
    }

    fun preferredMusicPkg(c: Context): String = p(c).getString("pref_music_pkg", "").orEmpty()
    fun setPreferredMusicPkg(c: Context, pkg: String) {
        p(c).edit().putString("pref_music_pkg", pkg.trim()).apply()
    }

    /** Two-stage full-vocabulary anti-false-trigger verification (default ON). */
    fun strictWakeVerify(c: Context): Boolean = p(c).getBoolean("strict_wake_verify", true)
    fun setStrictWakeVerify(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("strict_wake_verify", enabled).apply()
    }

    /** Smart TV (Android TV / Google TV) ADB-over-Wi-Fi settings. */
    fun tvIp(c: Context): String = p(c).getString("smart_tv_ip", "").orEmpty().trim()
    fun setTvIp(c: Context, ip: String) {
        p(c).edit().putString("smart_tv_ip", ip.trim()).apply()
    }

    fun tvPort(c: Context): Int = p(c).getInt("smart_tv_port", 5555).coerceIn(1, 65535)
    fun setTvPort(c: Context, port: Int) {
        p(c).edit().putInt("smart_tv_port", port.coerceIn(1, 65535)).apply()
    }

    // ---- 3 Power Modes: battery_saver | balanced | high ----
    const val POWER_BATTERY_SAVER = "battery_saver"
    const val POWER_BALANCED = "balanced"
    const val POWER_HIGH = "high"

    fun powerMode(c: Context): String {
        val saved = p(c).getString("power_mode", "")
        if (saved == POWER_BATTERY_SAVER || saved == POWER_BALANCED || saved == POWER_HIGH) return saved
        return if (batterySaver(c)) POWER_BATTERY_SAVER else POWER_BALANCED
    }

    fun setPowerMode(c: Context, mode: String) {
        val clean = when (mode) {
            POWER_BATTERY_SAVER, POWER_HIGH -> mode
            else -> POWER_BALANCED
        }
        p(c).edit()
            .putString("power_mode", clean)
            .putBoolean("battery_saver", clean == POWER_BATTERY_SAVER)
            .apply()
    }

    // ---- Secondary & Tertiary Fallback AI Providers, Clear Key & Daily Quota ----
    fun secondaryAiProvider(c: Context): String {
        val v = p(c).getString("secondary_ai_provider", "none") ?: "none"
        return if (v in validProviders) v else "none"
    }

    fun setSecondaryAiProvider(c: Context, provider: String) {
        val clean = if (provider in validProviders) provider else "none"
        p(c).edit().putString("secondary_ai_provider", clean).apply()
    }

    fun tertiaryAiProvider(c: Context): String {
        val v = p(c).getString("tertiary_ai_provider", "none") ?: "none"
        return if (v in validProviders) v else "none"
    }

    fun setTertiaryAiProvider(c: Context, provider: String) {
        val clean = if (provider in validProviders) provider else "none"
        p(c).edit().putString("tertiary_ai_provider", clean).apply()
    }

    fun clearAiKey(c: Context, provider: String) {
        val ed = p(c).edit()
        when (provider) {
            OpenAiCompat.GROK -> ed.remove("grok_key")
            OpenAiCompat.OPENROUTER -> ed.remove("openrouter_key")
            OpenAiCompat.OPENAI -> ed.remove("openai_key")
            OpenAiCompat.GROQ -> ed.remove("groq_key")
            OpenAiCompat.CLAUDE -> ed.remove("claude_key")
            OpenAiCompat.CUSTOM -> ed.remove("custom_ai_key")
            else -> ed.remove("gemini_key")
        }
        ed.apply()
    }

    fun dailyAiLimit(c: Context): Int = p(c).getInt("daily_ai_limit", 0).coerceIn(0, 10000)
    fun setDailyAiLimit(c: Context, limit: Int) {
        p(c).edit().putInt("daily_ai_limit", limit.coerceIn(0, 10000)).apply()
    }

    fun trustedTvsJson(c: Context): String = p(c).getString("trusted_tvs_json", "[]") ?: "[]"
    fun setTrustedTvsJson(c: Context, json: String) {
        p(c).edit().putString("trusted_tvs_json", json).apply()
    }

    // ---- Nova Pro Features ----
    fun headsetAutoMusic(c: Context): Boolean = p(c).getBoolean("headset_auto_music", false)
    fun setHeadsetAutoMusic(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("headset_auto_music", enabled).apply()
    }

    fun headsetReadNotifs(c: Context): Boolean = p(c).getBoolean("headset_read_notifs", true)
    fun setHeadsetReadNotifs(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("headset_read_notifs", enabled).apply()
    }

    /** Hands-free voice barge-in during long TTS (active when earbuds/headset connected to avoid speaker echo). */
    fun bargeInEnabled(c: Context): Boolean = p(c).getBoolean("barge_in_enabled", true)
    fun setBargeInEnabled(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("barge_in_enabled", enabled).apply()
    }

    /** Incoming caller ID voice announcement: "off" | "headset" (default) | "always". */
    fun callerAnnounceMode(c: Context): String {
        val v = p(c).getString("caller_announce_mode", "headset") ?: "headset"
        return if (v in setOf("off", "headset", "always")) v else "headset"
    }

    fun setCallerAnnounceMode(c: Context, mode: String) {
        val clean = if (mode in setOf("off", "headset", "always")) mode else "headset"
        p(c).edit().putString("caller_announce_mode", clean).apply()
    }

    /** Hardware Volume-Down long-press (~550ms) voice trigger via Accessibility Service. */
    fun volumeTriggerEnabled(c: Context): Boolean = p(c).getBoolean("volume_trigger_enabled", false)
    fun setVolumeTriggerEnabled(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("volume_trigger_enabled", enabled).apply()
    }

    // ---- Nova v15.0 Ultra Editorial & Guardian Preferences ----
    fun tactileHaptics(c: Context): Boolean = p(c).getBoolean("tactile_haptics", true)
    fun setTactileHaptics(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("tactile_haptics", enabled).apply()
    }

    fun offlineDictationSync(c: Context): Boolean = p(c).getBoolean("offline_dictation_sync", false)
    fun setOfflineDictationSync(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("offline_dictation_sync", enabled).apply()
    }

    fun floatingOrb(c: Context): Boolean = p(c).getBoolean("floating_orb", true)
    fun setFloatingOrb(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("floating_orb", enabled).apply()
    }

    /** Companion character sprite style: "kibo" (default) | "mochi" | "sora". */
    fun companionCharacter(c: Context): String {
        val v = p(c).getString("companion_character", "kibo") ?: "kibo"
        return if (v in setOf("kibo", "mochi", "sora")) v else "kibo"
    }
    fun setCompanionCharacter(c: Context, style: String) {
        val clean = style.trim().lowercase()
        p(c).edit().putString("companion_character", if (clean in setOf("kibo", "mochi", "sora")) clean else "kibo").apply()
    }

    /** UI transition & spring motion feel: "snappy" (default) | "silky". */
    fun motionFeel(c: Context): String {
        val v = p(c).getString("motion_feel", "snappy") ?: "snappy"
        return if (v in setOf("snappy", "silky")) v else "snappy"
    }
    fun setMotionFeel(c: Context, feel: String) {
        val clean = feel.trim().lowercase()
        p(c).edit().putString("motion_feel", if (clean == "silky") "silky" else "snappy").apply()
    }

    /** Strictly 1-line-at-a-time kinetic subtitles next to the companion character. */
    fun singleLineSubtitlesEnabled(c: Context): Boolean = p(c).getBoolean("single_line_subtitles_enabled", true)
    fun setSingleLineSubtitlesEnabled(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("single_line_subtitles_enabled", enabled).apply()
    }

    fun focusModeActive(c: Context): Boolean = p(c).getBoolean("focus_mode_active", false)
    fun setFocusModeActive(c: Context, active: Boolean) {
        p(c).edit().putBoolean("focus_mode_active", active).apply()
    }

    /** Wake phrase mode: "hey_nova" (default) | "all" (Hey/Hi/Hello/Okay Nova) | "off". */
    fun wakeTriggerPhrase(c: Context): String {
        if (!wake(c)) return "off"
        val v = p(c).getString("wake_trigger_phrase", "all") ?: "all"
        return if (v in setOf("hey_nova", "all")) v else "all"
    }

    fun setWakeTriggerPhrase(c: Context, mode: String) {
        when (mode) {
            "off" -> setWake(c, false)
            "hey_nova" -> {
                p(c).edit().putString("wake_trigger_phrase", "hey_nova").apply()
                setWake(c, true)
            }
            else -> {
                p(c).edit().putString("wake_trigger_phrase", "all").apply()
                setWake(c, true)
            }
        }
    }

    /** Spoken cadence preset: "measured" (0.85x) | "natural" (1.00x) | "brisk" (1.25x). */
    fun spokenCadence(c: Context): String {
        val spd = ttsSpeed(c)
        return when {
            spd <= 0.92f -> "measured"
            spd >= 1.18f -> "brisk"
            else -> "natural"
        }
    }

    fun setSpokenCadence(c: Context, cadence: String) {
        val rate = when (cadence) {
            "measured" -> 0.85f
            "brisk" -> 1.25f
            else -> 1.00f
        }
        setTtsSpeed(c, rate)
    }

    fun monthlyBudgetInr(c: Context): Double = p(c).getFloat("monthly_budget_inr", 0f).toDouble().coerceAtLeast(0.0)
    fun setMonthlyBudgetInr(c: Context, amount: Double) {
        p(c).edit().putFloat("monthly_budget_inr", amount.coerceAtLeast(0.0).toFloat()).apply()
    }

    fun categoryBudgetInr(c: Context, category: String): Double =
        p(c).getFloat("cat_budget_${category.lowercase()}", 0f).toDouble().coerceAtLeast(0.0)

    fun setCategoryBudgetInr(c: Context, category: String, amount: Double) {
        p(c).edit().putFloat("cat_budget_${category.lowercase()}", amount.coerceAtLeast(0.0).toFloat()).apply()
    }

    fun lastMissedCaller(c: Context): Triple<String, String, Long>? {
        val raw = p(c).getString("last_missed_caller", "").orEmpty()
        if (raw.isBlank()) return null
        val parts = raw.split("|")
        if (parts.size < 3) return null
        return Triple(parts[0], parts[1], parts[2].toLongOrNull() ?: 0L)
    }

    fun setLastMissedCaller(c: Context, name: String, number: String, atMs: Long) {
        p(c).edit().putString("last_missed_caller", "${name.replace("|", " ")}|$number|$atMs").apply()
    }

    // ---- Next-Gen Studio, GitHub Coding Agent & Web Agent Credentials (Keystore Encrypted) ----
    fun imageProvider(c: Context): String = p(c).getString("image_provider", "auto") ?: "auto"
    fun setImageProvider(c: Context, mode: String) {
        p(c).edit().putString("image_provider", mode.trim().ifEmpty { "auto" }).apply()
    }

    fun huggingFaceKey(c: Context): String = SecureVault.decrypt(p(c).getString("hf_image_key", ""))
    fun setHuggingFaceKey(c: Context, key: String) {
        p(c).edit().putString("hf_image_key", SecureVault.encrypt(key.trim())).apply()
    }

    fun videoApiUrl(c: Context): String = p(c).getString("video_api_url", "").orEmpty().trim()
    fun videoApiKey(c: Context): String = SecureVault.decrypt(p(c).getString("video_api_key", ""))
    fun setVideoApi(c: Context, url: String, key: String) {
        p(c).edit()
            .putString("video_api_url", url.trim().trimEnd('/'))
            .putString("video_api_key", SecureVault.encrypt(key.trim()))
            .apply()
    }

    fun githubToken(c: Context): String = SecureVault.decrypt(p(c).getString("github_token", ""))
    fun githubRepo(c: Context): String = p(c).getString("github_repo", "").orEmpty().trim()
    fun setGithubConfig(c: Context, token: String, repoSlug: String) {
        val cleanSlug = repoSlug.trim()
            .removePrefix("https://github.com/")
            .removeSuffix(".git")
            .trim('/')
        p(c).edit()
            .putString("github_token", SecureVault.encrypt(token.trim()))
            .putString("github_repo", cleanSlug)
            .apply()
    }

    fun webRequireSensitiveConfirm(c: Context): Boolean = p(c).getBoolean("web_sensitive_confirm", true)
    fun setWebRequireSensitiveConfirm(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("web_sensitive_confirm", enabled).apply()
    }

    fun edgeGlowEnabled(c: Context): Boolean = p(c).getBoolean("edge_glow_enabled", true)
    fun setEdgeGlowEnabled(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("edge_glow_enabled", enabled).apply()
    }

    fun liveBubbleEnabled(c: Context): Boolean = p(c).getBoolean("live_bubble_enabled", true)
    fun setLiveBubbleEnabled(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("live_bubble_enabled", enabled).apply()
    }

    /**
     * Hands-Free Cross-App Auto-Send:
     * Default false = ask user confirmation before final Send/Post/Submit in WhatsApp/Outlook/Gmail/Web.
     * Even when true, payments, banking, OTPs, passwords, and deletions are ALWAYS blocked.
     */
    fun autoSendCrossApp(c: Context): Boolean = p(c).getBoolean("auto_send_cross_app", false)
    fun setAutoSendCrossApp(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("auto_send_cross_app", enabled).apply()
    }

    /** v17.0: Ask voice/tap confirmation before sensitive actions (calls, SMS, WhatsApp). Default true. */
    fun sensitiveActionGuard(c: Context): Boolean = p(c).getBoolean("sensitive_action_guard", true)
    fun setSensitiveActionGuard(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("sensitive_action_guard", enabled).apply()
    }

    /** v17.0: Automatically reduce wake-word polling aggressiveness when screen is off to save battery. */
    fun screenOffBatterySaver(c: Context): Boolean = p(c).getBoolean("screen_off_battery_saver", true)
    fun setScreenOffBatterySaver(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("screen_off_battery_saver", enabled).apply()
    }

    // ---- Nova v18.0 Ultra Autopilot & WhatsApp Automation Preferences ----
    fun autopilotVoiceMuted(c: Context): Boolean = p(c).getBoolean("autopilot_voice_muted", false)
    fun setAutopilotVoiceMuted(c: Context, muted: Boolean) {
        p(c).edit().putBoolean("autopilot_voice_muted", muted).apply()
    }

    /** Opt-in WhatsApp Remote Command Trigger (default OFF for privacy). */
    fun whatsappRemoteTriggerEnabled(c: Context): Boolean = p(c).getBoolean("whatsapp_remote_trigger_enabled", false)
    fun setWhatsappRemoteTriggerEnabled(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("whatsapp_remote_trigger_enabled", enabled).apply()
    }

    fun whatsappTrustedSenders(c: Context): String = p(c).getString("whatsapp_trusted_senders", "").orEmpty().trim()
    fun setWhatsappTrustedSenders(c: Context, rawCsv: String) {
        p(c).edit().putString("whatsapp_trusted_senders", rawCsv.trim().take(400)).apply()
    }

    fun whatsappTrustedSenderList(c: Context): List<String> =
        whatsappTrustedSenders(c).split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** Opt-in WhatsApp Away Auto-Reply Mode (default OFF for privacy). */
    fun whatsappAwayAutoReplyEnabled(c: Context): Boolean = p(c).getBoolean("whatsapp_away_autoreply_enabled", false)
    fun setWhatsappAwayAutoReplyEnabled(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("whatsapp_away_autoreply_enabled", enabled).apply()
    }

    fun whatsappAwayAllowGroups(c: Context): Boolean = p(c).getBoolean("whatsapp_away_allow_groups", false)
    fun setWhatsappAwayAllowGroups(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("whatsapp_away_allow_groups", enabled).apply()
    }

    fun whatsappAwayCustomMessage(c: Context): String = p(c).getString("whatsapp_away_custom_msg", "").orEmpty().trim()
    fun setWhatsappAwayCustomMessage(c: Context, msg: String) {
        p(c).edit().putString("whatsapp_away_custom_msg", msg.trim().take(240)).apply()
    }

    /** v20.0: Explicit noise cancellation & AEC opt-in (default OFF so raw MIC stays clean unless user enables). */
    fun noiseCancellationEnabled(c: Context): Boolean = p(c).getBoolean("noise_cancellation_enabled", false)
    fun setNoiseCancellationEnabled(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("noise_cancellation_enabled", enabled).apply()
    }

    /** v20.0: Continuous Live Hands-Free Control Mode (default OFF). */
    fun liveHandsFreeMode(c: Context): Boolean = p(c).getBoolean("live_hands_free_mode", false)
    fun setLiveHandsFreeMode(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("live_hands_free_mode", enabled).apply()
    }

    /** v26.1: Optional automatic YouTube Skip Ad / Skip button tapper (default ON). */
    fun youtubeAutoSkipAd(c: Context): Boolean = p(c).getBoolean("yt_auto_skip_ad", true)
    fun setYoutubeAutoSkipAd(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("yt_auto_skip_ad", enabled).apply()
    }

    /** v26.1: Private Earbuds Mode — announce callers/WhatsApp only on connected Bluetooth/wired headset. */
    fun privateEarbudsMode(c: Context): Boolean = p(c).getBoolean("private_earbuds_mode", false)
    fun setPrivateEarbudsMode(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("private_earbuds_mode", enabled).apply()
    }

    /** v26.1: Secret Voice SOS trigger phrase (case-insensitive substring match). */
    fun voiceSosPhrase(c: Context): String =
        p(c).getString("voice_sos_phrase", "nova emergency sos")?.trim().orEmpty().ifEmpty { "nova emergency sos" }
    fun setVoiceSosPhrase(c: Context, phrase: String) {
        p(c).edit().putString("voice_sos_phrase", phrase.trim().take(60)).apply()
    }

    /** v27.0: Ambient Dial Motion on Home acoustic dial (default ON, respects OS reduced motion). */
    fun ambientDialMotion(c: Context): Boolean = p(c).getBoolean("ambient_dial_motion", true)
    fun setAmbientDialMotion(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("ambient_dial_motion", enabled).apply()
    }

    /** v27.0: Hands-free auto-speakerphone when answering calls by voice (default ON). */
    fun autoSpeakerphoneCalls(c: Context): Boolean = p(c).getBoolean("auto_speakerphone_calls", true)
    fun setAutoSpeakerphoneCalls(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("auto_speakerphone_calls", enabled).apply()
    }

    /** v27.0: 24/7 Background Service Watchdog alerts (default ON). */
    fun serviceWatchdogEnabled(c: Context): Boolean = p(c).getBoolean("service_watchdog_enabled", true)
    fun setServiceWatchdogEnabled(c: Context, enabled: Boolean) {
        p(c).edit().putBoolean("service_watchdog_enabled", enabled).apply()
    }

    // ---- v26.1 Multi-Profile Custom / Apinex / Ollama API Manager (Keystore-encrypted) ----
    data class CustomApiProfile(
        val id: String,
        val name: String,
        val baseUrl: String,
        val apiKey: String,
        val modelId: String,
        val authHeader: String = "Bearer" // "Bearer" or "x-api-key"
    )

    fun parseCustomProfilesJson(rawJson: String): List<CustomApiProfile> {
        if (rawJson.isBlank()) return emptyList()
        val out = ArrayList<CustomApiProfile>()
        runCatching {
            val arr = org.json.JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                val name = o.optString("name").trim()
                val baseUrl = o.optString("baseUrl").trim().trimEnd('/')
                val modelId = o.optString("modelId").trim()
                val apiKey = o.optString("apiKey").trim()
                val authHeader = o.optString("authHeader", "Bearer").let {
                    if (it.equals("x-api-key", ignoreCase = true)) "x-api-key" else "Bearer"
                }
                if (id.isNotBlank() && name.isNotBlank() && baseUrl.isNotBlank()) {
                    out.add(CustomApiProfile(id, name, baseUrl, apiKey, modelId, authHeader))
                }
            }
        }
        return out
    }

    fun encodeCustomProfilesJson(list: List<CustomApiProfile>): String {
        val arr = org.json.JSONArray()
        list.forEach { prof ->
            arr.put(
                org.json.JSONObject()
                    .put("id", prof.id)
                    .put("name", prof.name)
                    .put("baseUrl", prof.baseUrl.trim().trimEnd('/'))
                    .put("apiKey", prof.apiKey)
                    .put("modelId", prof.modelId)
                    .put("authHeader", prof.authHeader)
            )
        }
        return arr.toString()
    }

    fun customApiProfiles(c: Context): List<CustomApiProfile> {
        val dec = SecureVault.decrypt(p(c).getString("custom_profiles_enc", ""))
        return parseCustomProfilesJson(dec)
    }

    fun saveCustomApiProfile(c: Context, profile: CustomApiProfile) {
        val list = customApiProfiles(c).filterNot { it.id == profile.id }.toMutableList()
        list.add(profile)
        p(c).edit().putString("custom_profiles_enc", SecureVault.encrypt(encodeCustomProfilesJson(list))).apply()
    }

    fun deleteCustomApiProfile(c: Context, id: String) {
        val list = customApiProfiles(c).filterNot { it.id == id }
        p(c).edit().putString("custom_profiles_enc", SecureVault.encrypt(encodeCustomProfilesJson(list))).apply()
    }

    fun activeCustomProfileId(c: Context): String = p(c).getString("active_custom_profile_id", "").orEmpty()
    fun setActiveCustomProfile(c: Context, profile: CustomApiProfile) {
        p(c).edit().putString("active_custom_profile_id", profile.id).apply()
        setCustomAiBaseUrl(c, profile.baseUrl)
        setAiKeyModel(c, OpenAiCompat.CUSTOM, profile.apiKey, profile.modelId)
        setCustomAuthHeader(c, profile.authHeader)
    }

    fun customAuthHeader(c: Context): String =
        p(c).getString("custom_auth_header", "Bearer").let {
            if (it.equals("x-api-key", ignoreCase = true)) "x-api-key" else "Bearer"
        }

    fun setCustomAuthHeader(c: Context, authHeader: String) {
        val clean = if (authHeader.equals("x-api-key", ignoreCase = true)) "x-api-key" else "Bearer"
        p(c).edit().putString("custom_auth_header", clean).apply()
    }

    fun fastTextProfileId(c: Context): String = p(c).getString("fast_text_profile_id", "").orEmpty()
    fun setFastTextProfileId(c: Context, id: String) {
        p(c).edit().putString("fast_text_profile_id", id.trim()).apply()
    }

    fun visionProfileId(c: Context): String = p(c).getString("vision_profile_id", "").orEmpty()
    fun setVisionProfileId(c: Context, id: String) {
        p(c).edit().putString("vision_profile_id", id.trim()).apply()
    }

    /** Clears all locally stored keys, memories, history, expenses, vault docs, and user profile. */
    fun clearAllLocalData(c: Context) {
        runCatching { GeminiClient.clearChatHistory() }
        runCatching { FollowUpTracker.reset() }
        runCatching { SmartMemory.clearMemories(c) }
        runCatching { SmartMemory.clearHistory(c) }
        runCatching { NovaMemoryDb.get(c).clearExpenses() }
        runCatching { NovaMemoryDb.get(c).clearKbVault() }
        p(c).edit()
            .remove("user_name")
            .remove("user_subtitle")
            .remove("gemini_key")
            .remove("grok_key")
            .remove("openrouter_key")
            .remove("openai_key")
            .remove("groq_key")
            .remove("claude_key")
            .remove("custom_ai_key")
            .remove("custom_profiles_enc")
            .remove("railradar_key")
            .remove("hf_image_key")
            .remove("video_api_key")
            .remove("github_token")
            .remove("emergency_name")
            .remove("emergency_number")
            .remove("whatsapp_trusted_senders")
            .remove("whatsapp_away_custom_msg")
            .putBoolean("whatsapp_remote_trigger_enabled", false)
            .putBoolean("whatsapp_away_autoreply_enabled", false)
            .apply()
    }
}
