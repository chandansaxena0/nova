package com.nova.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Natural Neural TTS Voice Engine with 2.5s Latency Guard & Instant Offline Fallback (Nova v21.0 Apex):
 * - Supports System Android TTS (default offline), OpenAI `/v1/audio/speech`, ElevenLabs, or Custom TTS endpoints.
 * - Uses pooled OkHttp HTTP/2 over [HttpClient] with encrypted keys in [SecureVault].
 * - Strips markdown via [MarkdownFormatter.stripForSpeech].
 * - Falls back automatically to on-device Android TTS if offline, unconfigured, or response exceeds 2.5 seconds.
 * - Auto-mutes autopilot narration when music/video playback is active.
 */
object NeuralTtsEngine {

    const val PROVIDER_SYSTEM = "system"
    const val PROVIDER_OPENAI = "openai"
    const val PROVIDER_ELEVENLABS = "elevenlabs"
    const val PROVIDER_CUSTOM = "custom"
    const val MAX_NEURAL_LATENCY_MS = 2500L

    private val MEDIA_PACKAGES = setOf(
        "com.google.android.youtube",
        "com.google.android.apps.youtube.music",
        "com.spotify.music",
        "com.jio.media.jiobeats",
        "com.gaana",
        "com.bsbportal.music",
        "in.startv.hotstar",
        "com.netflix.mediaclient"
    )

    enum class TtsBackend {
        SYSTEM,
        OPENAI,
        ELEVENLABS,
        CUSTOM
    }

    private val activePlayer = AtomicReference<MediaPlayer?>(null)
    private val main: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let { Handler(it) } }.getOrNull()
    }

    /** Pure JVM decision helper: selects the effective TTS backend, automatically degrading to SYSTEM offline/missing key. */
    fun resolveEffectiveBackend(
        requestedProvider: String,
        isOnline: Boolean,
        hasApiKey: Boolean,
        hasCustomUrl: Boolean
    ): TtsBackend {
        if (!isOnline) return TtsBackend.SYSTEM
        return when (requestedProvider.trim().lowercase(Locale.ROOT)) {
            PROVIDER_OPENAI -> if (hasApiKey) TtsBackend.OPENAI else TtsBackend.SYSTEM
            PROVIDER_ELEVENLABS -> if (hasApiKey) TtsBackend.ELEVENLABS else TtsBackend.SYSTEM
            PROVIDER_CUSTOM -> if (hasCustomUrl) TtsBackend.CUSTOM else TtsBackend.SYSTEM
            else -> TtsBackend.SYSTEM
        }
    }

    /** Pure JVM helper: auto-mutes narration TTS once music/video playback starts on media apps. */
    fun shouldAutoMuteForMedia(
        isMusicActive: Boolean,
        foregroundPackage: String,
        respectMedia: Boolean = true
    ): Boolean {
        if (!respectMedia || !isMusicActive) return false
        val pkg = foregroundPackage.trim().lowercase(Locale.ROOT)
        return pkg.isEmpty() || pkg in MEDIA_PACKAGES || pkg.contains("music") || pkg.contains("spotify") || pkg.contains("youtube")
    }

    fun sanitizeSpeech(raw: String): String =
        MarkdownFormatter.stripForSpeech(raw).replace(Regex("\\s+"), " ").trim()

    fun stop() {
        runCatching {
            activePlayer.getAndSet(null)?.apply {
                if (isPlaying) stop()
                reset()
                release()
            }
        }
    }

    fun providerLabel(id: String): String = when (id.trim().lowercase(Locale.ROOT)) {
        PROVIDER_OPENAI -> "OpenAI Neural TTS"
        PROVIDER_ELEVENLABS -> "ElevenLabs Neural"
        PROVIDER_CUSTOM -> "Custom Neural TTS"
        else -> "System Android TTS (Offline)"
    }

    /**
     * Attempts neural cloud synthesis within [MAX_NEURAL_LATENCY_MS] and plays MP3 audio via [MediaPlayer].
     * If configured for System TTS, offline, unconfigured, or >2.5s latency, invokes [fallbackToSystemTts] cleanly.
     */
    fun speakOrFallback(
        context: Context,
        rawText: String,
        fallbackToSystemTts: (cleanText: String) -> Unit,
        onComplete: () -> Unit
    ) {
        val clean = sanitizeSpeech(rawText)
        if (clean.isBlank()) {
            onComplete()
            return
        }

        val am = runCatching { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }.getOrNull()
        val isMusicPlaying = am?.isMusicActive == true
        if (NovaState.autopilotActive && shouldAutoMuteForMedia(isMusicPlaying, "", Prefs.autoMuteTtsOnMedia(context))) {
            onComplete()
            return
        }

        val requested = Prefs.ttsProvider(context)
        val online = runCatching { PhoneInfoHelper.isOnline(context) }.getOrDefault(false)
        val apiKey = resolveApiKey(context, requested)
        val customUrl = Prefs.ttsCustomUrl(context)
        val backend = resolveEffectiveBackend(requested, online, apiKey.isNotBlank(), customUrl.isNotBlank())

        if (backend == TtsBackend.SYSTEM) {
            fallbackToSystemTts(clean)
            return
        }

        thread {
            val audioBytes = runCatching {
                synthesizeAudioBytes(context, backend, apiKey, customUrl, clean.take(650))
            }.getOrNull()

            if (audioBytes == null || audioBytes.size < 128) {
                main?.post { fallbackToSystemTts(clean) } ?: fallbackToSystemTts(clean)
                return@thread
            }

            playAudioBytes(context, audioBytes, onError = {
                main?.post { fallbackToSystemTts(clean) } ?: fallbackToSystemTts(clean)
            }, onFinished = {
                main?.post { onComplete() } ?: onComplete()
            })
        }
    }

    private fun resolveApiKey(context: Context, requested: String): String {
        val dedicated = Prefs.neuralTtsApiKey(context)
        if (dedicated.isNotBlank()) return dedicated
        return when (requested.trim().lowercase(Locale.ROOT)) {
            PROVIDER_OPENAI -> Prefs.aiKey(context, OpenAiCompat.OPENAI)
            else -> ""
        }
    }

    private fun synthesizeAudioBytes(
        context: Context,
        backend: TtsBackend,
        apiKey: String,
        customUrl: String,
        text: String
    ): ByteArray? {
        val voice = Prefs.ttsNeuralVoice(context)
        return when (backend) {
            TtsBackend.OPENAI -> {
                val selectedVoice = voice.ifBlank { "nova" }
                val body = JSONObject()
                    .put("model", "gpt-4o-mini-tts")
                    .put("voice", selectedVoice)
                    .put("input", text)
                    .put("response_format", "mp3")
                    .toString()
                HttpClient.postBinaryWithTimeout(
                    url = "https://api.openai.com/v1/audio/speech",
                    jsonBody = body,
                    headers = mapOf("Authorization" to "Bearer $apiKey"),
                    timeoutMs = MAX_NEURAL_LATENCY_MS
                )
            }
            TtsBackend.ELEVENLABS -> {
                val voiceId = voice.ifBlank { "EXAVITQu4vr4xnSDxMaL" }
                val body = JSONObject()
                    .put("text", text)
                    .put("model_id", "eleven_multilingual_v2")
                    .toString()
                HttpClient.postBinaryWithTimeout(
                    url = "https://api.elevenlabs.io/v1/text-to-speech/$voiceId",
                    jsonBody = body,
                    headers = mapOf(
                        "xi-api-key" to apiKey,
                        "Accept" to "audio/mpeg"
                    ),
                    timeoutMs = MAX_NEURAL_LATENCY_MS
                )
            }
            TtsBackend.CUSTOM -> {
                val headers = if (apiKey.isNotBlank()) mapOf("Authorization" to "Bearer $apiKey") else emptyMap()
                val body = JSONObject()
                    .put("text", text)
                    .put("voice", voice.ifBlank { "default" })
                    .toString()
                HttpClient.postBinaryWithTimeout(
                    url = customUrl.trim(),
                    jsonBody = body,
                    headers = headers,
                    timeoutMs = MAX_NEURAL_LATENCY_MS
                )
            }
            TtsBackend.SYSTEM -> null
        }
    }

    private fun playAudioBytes(
        context: Context,
        bytes: ByteArray,
        onError: () -> Unit,
        onFinished: () -> Unit
    ) {
        stop()
        val tempFile = runCatching {
            File(context.cacheDir, "nova_neural_tts.mp3").apply {
                writeBytes(bytes)
            }
        }.getOrNull()
        if (tempFile == null) {
            onError()
            return
        }

        main?.post {
            runCatching {
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    setDataSource(tempFile.absolutePath)
                    setOnCompletionListener { player ->
                        runCatching { player.release() }
                        activePlayer.compareAndSet(player, null)
                        runCatching { tempFile.delete() }
                        onFinished()
                    }
                    setOnErrorListener { player, _, _ ->
                        runCatching { player.release() }
                        activePlayer.compareAndSet(player, null)
                        runCatching { tempFile.delete() }
                        onError()
                        true
                    }
                    prepare()
                    activePlayer.set(this)
                    start()
                }
            }.onFailure {
                runCatching { tempFile.delete() }
                onError()
            }
        }
    }
}
