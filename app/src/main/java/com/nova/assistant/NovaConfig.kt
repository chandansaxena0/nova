package com.nova.assistant

import android.content.Context
import java.util.Locale

/**
 * Validated configuration router for Dynamic Skills (zero arbitrary preference writes).
 * Strictly whitelists safe UX/assistant settings and permanently blocks API keys,
 * keystore/vault secrets, signing settings, and wake-word echo-lock internals.
 */
object NovaConfig {

    enum class ValueType { BOOLEAN, ENUM, FLOAT_RANGE, INT_SET }

    data class ConfigValidationResult(
        val ok: Boolean,
        val normalizedKey: String = "",
        val normalizedValue: String = "",
        val isHighImpact: Boolean = false,
        val error: String = ""
    )

    private data class Spec(
        val canonicalKey: String,
        val type: ValueType,
        val enumValues: Set<String> = emptySet(),
        val minFloat: Float = 0f,
        val maxFloat: Float = 0f,
        val allowedInts: Set<Int> = emptySet(),
        val highImpact: Boolean = false
    )

    private val KEY_ALIASES = mapOf(
        "language" to "reply_language",
        "reply_lang" to "reply_language",
        "speed" to "tts_speed",
        "speech_rate" to "tts_speed",
        "voice_speed" to "tts_speed",
        "cadence" to "spoken_cadence",
        "haptics" to "tactile_haptics",
        "orb" to "floating_orb",
        "glow" to "edge_glow",
        "subtitles" to "single_line_subtitles",
        "skip_ad" to "youtube_auto_skip_ad",
        "earbuds_privacy" to "private_earbuds_mode",
        "speakerphone" to "auto_speakerphone_calls",
        "history" to "save_history",
        "privacy" to "privacy_paused"
    )

    private val ALLOWED_SPECS: Map<String, Spec> = listOf(
        Spec("reply_language", ValueType.ENUM, enumValues = setOf("hinglish", "english", "hindi")),
        Spec("tts_speed", ValueType.FLOAT_RANGE, minFloat = 0.75f, maxFloat = 1.50f),
        Spec("spoken_cadence", ValueType.ENUM, enumValues = setOf("measured", "natural", "brisk")),
        Spec("continuous_mode", ValueType.BOOLEAN),
        Spec("battery_saver", ValueType.BOOLEAN, highImpact = true),
        Spec("power_mode", ValueType.ENUM, enumValues = setOf("battery_saver", "balanced", "high"), highImpact = true),
        Spec("floating_orb", ValueType.BOOLEAN),
        Spec("edge_glow", ValueType.BOOLEAN),
        Spec("tactile_haptics", ValueType.BOOLEAN),
        Spec("single_line_subtitles", ValueType.BOOLEAN),
        Spec("ambient_dial_motion", ValueType.BOOLEAN),
        Spec("focus_mode", ValueType.BOOLEAN),
        Spec("youtube_auto_skip_ad", ValueType.BOOLEAN),
        Spec("headset_auto_music", ValueType.BOOLEAN),
        Spec("headset_read_notifs", ValueType.BOOLEAN),
        Spec("barge_in_enabled", ValueType.BOOLEAN),
        Spec("session_seconds", ValueType.INT_SET, allowedInts = setOf(15, 30, 40)),
        Spec("listen_timeout_sec", ValueType.INT_SET, allowedInts = setOf(6, 10, 15, 20)),
        Spec("private_earbuds_mode", ValueType.BOOLEAN, highImpact = true),
        Spec("auto_speakerphone_calls", ValueType.BOOLEAN, highImpact = true),
        Spec("save_history", ValueType.BOOLEAN, highImpact = true),
        Spec("privacy_paused", ValueType.BOOLEAN, highImpact = true)
    ).associateBy { it.canonicalKey }

    private val FORBIDDEN_KEY_FRAGMENTS = listOf(
        "key", "token", "secret", "password", "pin", "vault",
        "auth", "echo", "wake_lock", "signing", "keystore"
    )

    fun supportedKeys(): Set<String> = ALLOWED_SPECS.keys

    fun isHighImpact(key: String): Boolean {
        val norm = normalizeKey(key)
        return ALLOWED_SPECS[norm]?.highImpact == true
    }

    private fun normalizeKey(rawKey: String): String {
        val low = rawKey.trim().lowercase(Locale.ROOT).replace("-", "_").replace(" ", "_")
        return KEY_ALIASES[low] ?: low
    }

    fun validate(rawKey: String, rawValue: String): ConfigValidationResult {
        val normKey = normalizeKey(rawKey)
        if (normKey.isBlank()) {
            return ConfigValidationResult(false, error = "Config key khali nahi ho sakta.")
        }
        if (FORBIDDEN_KEY_FRAGMENTS.any { normKey.contains(it) }) {
            return ConfigValidationResult(false, error = "Config key '$rawKey' security ke liye blocked hai.")
        }
        val spec = ALLOWED_SPECS[normKey]
            ?: return ConfigValidationResult(false, error = "Unsupported config key: '$rawKey'.")

        val trimmedVal = rawValue.trim()
        if (trimmedVal.isEmpty()) {
            return ConfigValidationResult(false, error = "Config '$normKey' ki value khali hai.")
        }

        val normalizedValue = when (spec.type) {
            ValueType.BOOLEAN -> when (trimmedVal.lowercase(Locale.ROOT)) {
                "true", "on", "yes", "haan", "1", "enable", "enabled" -> "true"
                "false", "off", "no", "nahi", "0", "disable", "disabled" -> "false"
                else -> return ConfigValidationResult(false, error = "'$normKey' ke liye boolean value (true/false) chahiye.")
            }
            ValueType.ENUM -> {
                val lowVal = trimmedVal.lowercase(Locale.ROOT)
                if (lowVal !in spec.enumValues) {
                    return ConfigValidationResult(
                        false,
                        error = "'$normKey' ki value ${spec.enumValues.joinToString("/")} me se honi chahiye."
                    )
                }
                lowVal
            }
            ValueType.FLOAT_RANGE -> {
                val parsed = trimmedVal.toFloatOrNull()
                    ?: return ConfigValidationResult(false, error = "'$normKey' ke liye numeric value chahiye.")
                if (parsed.isNaN() || parsed.isInfinite() || parsed < spec.minFloat || parsed > spec.maxFloat) {
                    return ConfigValidationResult(
                        false,
                        error = "'$normKey' ${spec.minFloat}..${spec.maxFloat} range me hona chahiye."
                    )
                }
                String.format(Locale.US, "%.2f", Prefs.snapStep05(parsed, spec.minFloat, spec.maxFloat))
            }
            ValueType.INT_SET -> {
                val parsed = trimmedVal.toIntOrNull()
                if (parsed == null || parsed !in spec.allowedInts) {
                    return ConfigValidationResult(
                        false,
                        error = "'$normKey' ki value ${spec.allowedInts.sorted().joinToString("/")} me se honi chahiye."
                    )
                }
                parsed.toString()
            }
        }

        return ConfigValidationResult(
            ok = true,
            normalizedKey = spec.canonicalKey,
            normalizedValue = normalizedValue,
            isHighImpact = spec.highImpact
        )
    }

    fun apply(context: Context, rawKey: String, rawValue: String): ConfigValidationResult {
        val v = validate(rawKey, rawValue)
        if (!v.ok) return v

        val boolVal = v.normalizedValue == "true"
        when (v.normalizedKey) {
            "reply_language" -> Prefs.setReplyLanguage(context, v.normalizedValue)
            "tts_speed" -> Prefs.setTtsSpeed(context, v.normalizedValue.toFloat())
            "spoken_cadence" -> Prefs.setSpokenCadence(context, v.normalizedValue)
            "continuous_mode" -> Prefs.setContinuousMode(context, boolVal)
            "battery_saver" -> Prefs.setBatterySaver(context, boolVal)
            "power_mode" -> Prefs.setPowerMode(context, v.normalizedValue)
            "floating_orb" -> Prefs.setFloatingOrb(context, boolVal)
            "edge_glow" -> Prefs.setEdgeGlowEnabled(context, boolVal)
            "tactile_haptics" -> Prefs.setTactileHaptics(context, boolVal)
            "single_line_subtitles" -> Prefs.setSingleLineSubtitlesEnabled(context, boolVal)
            "ambient_dial_motion" -> Prefs.setAmbientDialMotion(context, boolVal)
            "focus_mode" -> Prefs.setFocusModeActive(context, boolVal)
            "youtube_auto_skip_ad" -> Prefs.setYoutubeAutoSkipAd(context, boolVal)
            "headset_auto_music" -> Prefs.setHeadsetAutoMusic(context, boolVal)
            "headset_read_notifs" -> Prefs.setHeadsetReadNotifs(context, boolVal)
            "barge_in_enabled" -> Prefs.setBargeInEnabled(context, boolVal)
            "session_seconds" -> Prefs.setSessionDurationSeconds(context, v.normalizedValue.toInt())
            "listen_timeout_sec" -> Prefs.setListenTimeoutSeconds(context, v.normalizedValue.toInt())
            "private_earbuds_mode" -> Prefs.setPrivateEarbudsMode(context, boolVal)
            "auto_speakerphone_calls" -> Prefs.setAutoSpeakerphoneCalls(context, boolVal)
            "save_history" -> Prefs.setSaveHistory(context, boolVal)
            "privacy_paused" -> Prefs.setPrivacyPaused(context, boolVal)
            else -> return ConfigValidationResult(false, error = "Unsupported config key: ${v.normalizedKey}")
        }
        return v
    }
}
