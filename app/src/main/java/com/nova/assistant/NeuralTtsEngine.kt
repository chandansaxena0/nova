package com.nova.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Nova v28.0 J.A.R.V.I.S. Edition — Real Gemini Native Neural TTS Engine.
 * Uses the user's existing Gemini API key (`gemini-2.5-flash-preview-tts`, voice "Kore")
 * to synthesize warm, natural human Hinglish speech (24kHz 16-bit mono PCM) played via AudioTrack.
 * Falls back cleanly and immediately to Android TextToSpeech if offline, unconfigured, or timed out.
 */
object NeuralTtsEngine {

    private const val TTS_MODEL = "gemini-2.5-flash-preview-tts"
    private const val SAMPLE_RATE = 24000
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val ttsClient by lazy {
        HttpClient.shared.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    private val activeCall = AtomicReference<Call?>(null)
    private val activeTrack = AtomicReference<AudioTrack?>(null)
    private val cancelled = AtomicBoolean(false)

    fun isConfigured(context: Context): Boolean {
        val key = Prefs.aiKey(context, OpenAiCompat.GEMINI).trim()
        return key.length >= 16 && PhoneInfoHelper.isOnline(context)
    }

    fun stop() {
        cancelled.set(true)
        runCatching { activeCall.getAndSet(null)?.cancel() }
        runCatching {
            activeTrack.getAndSet(null)?.let { tr ->
                if (tr.playState == AudioTrack.PLAYSTATE_PLAYING) tr.stop()
                tr.flush()
                tr.release()
            }
        }
    }

    /**
     * Attempts to synthesize & play [text] via Gemini Native Neural TTS.
     * Calls [onFallback] on the main thread if synthesis fails so the caller can fall back to Android TTS.
     * Calls [onDone] on the main thread when playback finishes or is stopped.
     */
    fun speak(
        context: Context,
        text: String,
        voiceName: String = "Kore",
        onDone: (() -> Unit)? = null,
        onFallback: (() -> Unit)? = null
    ): Boolean {
        val key = Prefs.aiKey(context, OpenAiCompat.GEMINI).trim()
        val clean = MarkdownFormatter.stripForSpeech(text).trim()
        if (key.length < 16 || clean.isBlank() || clean.length > 420 || !PhoneInfoHelper.isOnline(context)) {
            return false
        }

        stop()
        cancelled.set(false)

        thread(name = "nova-neural-tts") {
            try {
                val payload = JSONObject()
                    .put(
                        "contents",
                        JSONArray().put(
                            JSONObject().put(
                                "parts",
                                JSONArray().put(
                                    JSONObject().put(
                                        "text",
                                        "Speak naturally and warmly in conversational Hinglish like a human friend: $clean"
                                    )
                                )
                            )
                        )
                    )
                    .put(
                        "generationConfig",
                        JSONObject()
                            .put("responseModalities", JSONArray().put("AUDIO"))
                            .put(
                                "speechConfig",
                                JSONObject().put(
                                    "voiceConfig",
                                    JSONObject().put(
                                        "prebuiltVoiceConfig",
                                        JSONObject().put("voiceName", voiceName)
                                    )
                                )
                            )
                    )

                val url = "https://generativelanguage.googleapis.com/v1beta/models/$TTS_MODEL:generateContent"
                val reqBuilder = Request.Builder()
                    .url(url)
                    .post(payload.toString().toRequestBody(JSON_MEDIA))
                    .header("Content-Type", "application/json")
                if (key.startsWith("AQ.")) {
                    reqBuilder.header("Authorization", "Bearer $key")
                } else {
                    reqBuilder.header("x-goog-api-key", key)
                }

                val call = ttsClient.newCall(reqBuilder.build())
                activeCall.set(call)
                val resp = call.execute()
                val body = resp.body?.string().orEmpty()
                val code = resp.code
                resp.close()

                if (cancelled.get()) {
                    mainHandler.post { onDone?.invoke() }
                    return@thread
                }
                if (code !in 200..299 || body.isBlank()) {
                    mainHandler.post { onFallback?.invoke() ?: onDone?.invoke() }
                    return@thread
                }

                val root = JSONObject(body)
                val parts = root.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                var b64Audio = ""
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val inline = parts.optJSONObject(i)?.optJSONObject("inlineData")
                        val data = inline?.optString("data").orEmpty()
                        if (data.isNotBlank()) {
                            b64Audio = data
                            break
                        }
                    }
                }

                if (b64Audio.isBlank()) {
                    mainHandler.post { onFallback?.invoke() ?: onDone?.invoke() }
                    return@thread
                }

                val pcm = Base64.decode(b64Audio, Base64.DEFAULT)
                if (pcm.size < 64 || cancelled.get()) {
                    mainHandler.post { onDone?.invoke() }
                    return@thread
                }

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
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(minBuf * 2)
                    .build()

                activeTrack.set(track)
                track.play()

                var offset = 0
                val chunkSize = 4096
                while (offset < pcm.size && !cancelled.get()) {
                    val toWrite = minOf(chunkSize, pcm.size - offset)
                    val written = track.write(pcm, offset, toWrite)
                    if (written <= 0) break
                    offset += written
                }

                if (!cancelled.get()) {
                    // Let tail buffer drain cleanly (~180ms)
                    runCatching { Thread.sleep(180L) }
                }
                runCatching {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
                    track.release()
                }
                activeTrack.compareAndSet(track, null)
                mainHandler.post { onDone?.invoke() }
            } catch (_: Exception) {
                if (cancelled.get()) {
                    mainHandler.post { onDone?.invoke() }
                } else {
                    mainHandler.post { onFallback?.invoke() ?: onDone?.invoke() }
                }
            }
        }
        return true
    }
}
