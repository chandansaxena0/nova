package com.nova.assistant

import android.content.Context

/**
 * Clean self-contained Neural TTS facade (Nova v22.2).
 * Safely falls back to Android system TextToSpeech without external Prefs/HttpClient mismatches.
 */
object NeuralTtsEngine {
    fun isConfigured(context: Context): Boolean = false
    fun stop() {}
    fun speak(context: Context, text: String, onDone: (() -> Unit)? = null): Boolean {
        onDone?.invoke()
        return false
    }
}
