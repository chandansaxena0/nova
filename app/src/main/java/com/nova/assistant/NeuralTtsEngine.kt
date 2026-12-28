package com.nova.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Gemini Native Neural TTS Engine (Nova v28.0 J.A.R.V.I.S. Edition).
 * Uses the user's existing Gemini API key (`Prefs.aiKey(context, OpenAiCompat.GEMINI)`)
 * to synthesize warm, natural Roman Hinglish speech via `gemini-2.5-flash-preview-tts`
 * and plays 24000 Hz 16-bit mono PCM directly through [AudioTrack].
 */
object NeuralTtsEngine {

    private const val TAG = "NeuralTtsEngine"
    private const val TTS_MODEL = "gemini-2.5-flash-preview-tts"
    private const val SAMPLE_RATE = 24000
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val VALID_VOICES = setOf("Kore", "Puck", "Aoede")

    private val mainHandler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .build()

    private val playToken = AtomicInteger(0)
    private val isSpeakingFlag = AtomicBoolean(false)
    @Volatile private var activeTrack: AudioTrack? = null

    fun isConfigured(context: Context): Boolean =
        Prefs.aiKey(context, OpenAiCompat.GEMINI).isNotBlank()

    fun isSpeaking(): Boolean = isSpeakingFlag.get()

    fun stop() {
        playToken.incrementAndGet()
        isSpeakingFlag.set(false)
        val t = activeTrack
        activeTrack = null
        if (t != null) {
            runCatching {
                t.pause()
                t.flush()
                t.stop()
                t.release()
            }
        }
    }

    /**
     * Synthesizes [text] on a background thread and plays it via [AudioTrack].
     * Returns `true` if a Gemini TTS request was dispatched (and [onDone] will be invoked on main thread);
     * returns `false` if unavailable so caller can immediately fall back to Android [android.speech.tts.TextToSpeech].
     */
    fun speak(
        context: Context,
        text: String,
        voiceName: String = "Kore",
        onDone: (() -> Unit)? = null,
        onFallbackNeeded: (() -> Unit)? = null
    ): Boolean {
        val clean = text.trim()
        if (clean.isEmpty() || clean.length > 450) return false
        val apiKey = Prefs.aiKey(context, OpenAiCompat.GEMINI).trim()
        if (apiKey.isEmpty() || !PhoneInfoHelper.isOnline(context)) return false

        stop()
        val token = playToken.incrementAndGet()
        val chosenVoice = if (voiceName in VALID_VOICES) voiceName else "Kore"
        isSpeakingFlag.set(true)

        Thread({
            var fallbackTriggered = false
            try {
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$TTS_MODEL:generateContent?key=$apiKey"
                val payload = JSONObject()
                    .put("contents", JSONArray().put(
                        JSONObject().put("parts", JSONArray().put(
                            JSONObject().put("text", clean)
                        ))
                    ))
                    .put("generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put("speechConfig", JSONObject()
                            .put("voiceConfig", JSONObject()
                                .put("prebuiltVoiceConfig", JSONObject()
                                    .put("voiceName", chosenVoice)
                                )
                            )
                        )
                    )

                val req = Request.Builder()
                    .url(url)
                    .post(payload.toString().toRequestBody(JSON_MEDIA))
                    .build()

                val pcmBytes: ByteArray? = httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "Gemini TTS HTTP ${resp.code}")
                        null
                    } else {
                        val body = resp.body?.string().orEmpty()
                        extractPcmBase64(body)
                    }
                }

                if (playToken.get() != token) return@Thread

                if (pcmBytes == null || pcmBytes.isEmpty()) {
                    fallbackTriggered = true
                    isSpeakingFlag.set(false)
                    mainHandler.post { onFallbackNeeded?.invoke() ?: onDone?.invoke() }
                    return@Thread
                }

                playPcm(pcmBytes, token)
                if (playToken.get() == token) {
                    isSpeakingFlag.set(false)
                    mainHandler.post { onDone?.invoke() }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Gemini TTS failed: ${e.message}")
                if (playToken.get() == token && !fallbackTriggered) {
                    isSpeakingFlag.set(false)
                    mainHandler.post { onFallbackNeeded?.invoke() ?: onDone?.invoke() }
                }
            }
        }, "NovaNeuralTts").start()

        return true
    }

    internal fun extractPcmBase64(responseJson: String): ByteArray? = runCatching {
        val root = JSONObject(responseJson)
        val candidates = root.optJSONArray("candidates") ?: return@runCatching null
        val parts = candidates.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts") ?: return@runCatching null
        for (i in 0 until parts.length()) {
            val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
            val b64 = inline.optString("data")
            if (b64.isNotBlank()) return@runCatching Base64.decode(b64, Base64.DEFAULT)
        }
        null
    }.getOrNull()

    private fun playPcm(pcm: ByteArray, token: Int) {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf.coerceAtLeast(pcm.size.coerceAtMost(32768)))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        activeTrack = track
        try {
            track.play()
            var offset = 0
            val chunk = 4096
            while (offset < pcm.size && playToken.get() == token) {
                val len = (pcm.size - offset).coerceAtMost(chunk)
                val written = track.write(pcm, offset, len)
                if (written <= 0) break
                offset += written
            }
            if (playToken.get() == token) {
                val drainMs = ((pcm.size.toLong() * 1000L) / (SAMPLE_RATE * 2L)).coerceIn(80L, 600L)
                Thread.sleep(drainMs.coerceAtMost(250L))
            }
        } finally {
            if (activeTrack === track) activeTrack = null
            runCatching {
                track.stop()
                track.release()
            }
        }
    }
}
