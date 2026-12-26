package com.nova.assistant

import android.content.Context
import java.util.Calendar

/**
 * Nova v26.0 Aura OS — Human Persona & Emotional Tone Engine.
 * Makes Nova feel warm, empathetic, natural, and genuinely human-like:
 *  - Detects user mood from Hinglish/Hindi/English cues (stressed, tired, excited, frustrated, calm)
 *  - Strips robotic AI boilerplate ("As an AI language model...", "Certainly! Here is...")
 *  - Provides dynamic TTS speech-rate / pitch calibration per mood
 *  - Generates time-aware & context-aware human greetings
 */
object HumanPersonaEngine {

    enum class UserMood(val label: String, val speechRateMult: Float, val pitchMult: Float) {
        CALM("Calm", 1.0f, 1.0f),
        EXCITED("Excited", 1.06f, 1.05f),
        STRESSED("Supportive", 0.92f, 0.96f),
        TIRED("Gentle", 0.90f, 0.94f),
        URGENT("Crisp", 1.10f, 1.02f)
    }

    private val stressedCues = listOf(
        "tension", "stress", "pareshan", "dar lag", "exam", "fail", "sad", "akela",
        "bura lag", "mood off", "depressed", "ro raha", "confused", "overwhelmed"
    )
    private val tiredCues = listOf(
        "thak gaya", "thak gayi", "neend", "so raha", "so jaun", "tired", "sleepy", "exhausted", "good night"
    )
    private val excitedCues = listOf(
        "maza aa", "awesome", "yay", "jeet gaya", "pass ho", "happy", "mast", "badiya", "insane", "amazing", "congrats"
    )
    private val urgentCues = listOf(
        "jaldi", "turant", "abhi", "fast", "urgent", "quick", "emergency", "hurry"
    )

    fun detectMood(input: String): UserMood {
        val low = input.lowercase()
        return when {
            urgentCues.any { it in low } -> UserMood.URGENT
            stressedCues.any { it in low } -> UserMood.STRESSED
            tiredCues.any { it in low } -> UserMood.TIRED
            excitedCues.any { it in low } -> UserMood.EXCITED
            else -> UserMood.CALM
        }
    }

    /** Builds a concise system-prompt persona hint so Gemini replies like a real human companion. */
    fun buildPersonaDirective(context: Context, userInput: String): String {
        val mood = detectMood(userInput)
        val name = Prefs.userName(context).ifBlank { "Chandan" }
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val timeNote = when (hour) {
            in 5..11 -> "morning"
            in 12..16 -> "afternoon"
            in 17..21 -> "evening"
            else -> "late night"
        }
        val toneHint = when (mood) {
            UserMood.STRESSED -> "User sounds stressed or worried — be warm, reassuring, calm, and practical like a close friend."
            UserMood.TIRED -> "User sounds tired or sleepy — keep the reply gentle, brief, and soothing."
            UserMood.EXCITED -> "User sounds excited — match their upbeat energy naturally without overdoing it."
            UserMood.URGENT -> "User wants speed — give an ultra-direct, crisp action-first answer in 1 short sentence."
            UserMood.CALM -> "Speak naturally like a warm, sharp friend in concise Hinglish."
        }
        return "[Nova Human Persona | User: $name | Time: $timeNote | Mood: ${mood.label}] $toneHint Never say 'As an AI' or sound robotic."
    }

    /** Strips stiff robotic AI prefixes from outgoing replies so voice & chat sound human. */
    fun humanizeReply(raw: String): String {
        var text = raw.trim()
        val roboticPrefixes = listOf(
            "As an AI language model,", "As an AI,", "Certainly!", "Of course!",
            "Sure, I can help with that.", "Here is the information you requested:",
            "I would be happy to help you with that."
        )
        for (prefix in roboticPrefixes) {
            if (text.startsWith(prefix, ignoreCase = true)) {
                text = text.substring(prefix.length).trimStart(' ', '\n', '-', ':')
            }
        }
        return text.ifBlank { raw.trim() }
    }

    /** Returns a clean, warm Aura OS greeting for the Home screen. */
    fun homeGreeting(context: Context): String {
        val name = Prefs.userName(context).ifBlank { "Chandan" }
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 5..11 -> "Good morning, $name"
            in 12..16 -> "Hey, $name"
            in 17..21 -> "Good evening, $name"
            else -> "Still up, $name?"
        }
    }
}
