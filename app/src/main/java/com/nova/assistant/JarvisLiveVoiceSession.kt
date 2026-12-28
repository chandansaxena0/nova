package com.nova.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Nova v28.0 J.A.R.V.I.S. Live Voice Session.
 * Lightweight OkHttp WebSocket client for `gemini-3.8-live` bidirectional native audio
 * with instant barge-in interruption and live status callbacks.
 */
class JarvisLiveVoiceSession(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onSessionStateChanged(active: Boolean, status: String)
        fun onTranscript(text: String)
        fun onError(message: String)
    }

    companion object {
        private const val TAG = "JarvisLiveVoice"
        const val LIVE_MODEL = "models/gemini-3.8-live"
        private const val OUTPUT_SAMPLE_RATE = 24000
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val active = AtomicBoolean(false)
    private var webSocket: WebSocket? = null
    private var audioTrack: AudioTrack? = null

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    fun isActive(): Boolean = active.get()

    fun start(voiceName: String = "Kore", systemInstruction: String = "You are J.A.R.V.I.S. (Nova), a warm, sharp Indian AI assistant speaking concise natural Roman Hinglish.") {
        if (active.get()) return
        val apiKey = Prefs.aiKey(context, OpenAiCompat.GEMINI).trim()
        if (apiKey.isEmpty()) {
            listener.onError("Gemini API key missing for JARVIS Live Voice.")
            return
        }
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        val req = Request.Builder().url(url).build()
        active.set(true)
        mainHandler.post { listener.onSessionStateChanged(true, "Connecting to JARVIS Live...") }

        webSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                val setup = JSONObject().put(
                    "setup", JSONObject()
                        .put("model", LIVE_MODEL)
                        .put("generationConfig", JSONObject()
                            .put("responseModalities", JSONArray().put("AUDIO"))
                            .put("speechConfig", JSONObject()
                                .put("voiceConfig", JSONObject()
                                    .put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))
                                )
                            )
                        )
                        .put("systemInstruction", JSONObject()
                            .put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
                        )
                )
                ws.send(setup.toString())
                mainHandler.post { listener.onSessionStateChanged(true, "JARVIS Live Ready") }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleServerFrame(text)
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                cleanup("JARVIS Live disconnected")
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "Live WS error: ${t.message}")
                mainHandler.post { listener.onError("JARVIS Live error: ${t.message ?: "connection lost"}") }
                cleanup("Disconnected")
            }
        })
    }

    /** Sends raw 16kHz 16-bit mono PCM microphone audio chunk. */
    fun sendAudioChunk(pcm16k: ByteArray) {
        if (!active.get()) return
        val b64 = Base64.encodeToString(pcm16k, Base64.NO_WRAP)
        val msg = JSONObject().put(
            "realtimeInput", JSONObject().put(
                "mediaChunks", JSONArray().put(
                    JSONObject()
                        .put("mimeType", "audio/pcm;rate=16000")
                        .put("data", b64)
                )
            )
        )
        webSocket?.send(msg.toString())
    }

    /** Sends a barge-in text turn immediately interrupting any active model output. */
    fun sendTextTurn(text: String) {
        if (!active.get() || text.isBlank()) return
        interruptPlayback()
        val msg = JSONObject().put(
            "clientContent", JSONObject()
                .put("turns", JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", text.trim())))
                ))
                .put("turnComplete", true)
        )
        webSocket?.send(msg.toString())
    }

    fun interruptPlayback() {
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
        }
    }

    fun stop() {
        cleanup("JARVIS Live stopped")
    }

    private fun handleServerFrame(raw: String) {
        runCatching {
            val root = JSONObject(raw)
            val serverContent = root.optJSONObject("serverContent") ?: return
            if (serverContent.optBoolean("interrupted", false)) {
                interruptPlayback()
            }
            val modelTurn = serverContent.optJSONObject("modelTurn") ?: return
            val parts = modelTurn.optJSONArray("parts") ?: return
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                val t = p.optString("text")
                if (t.isNotBlank()) mainHandler.post { listener.onTranscript(t) }
                val inline = p.optJSONObject("inlineData")
                val data = inline?.optString("data").orEmpty()
                if (data.isNotBlank()) {
                    playPcmChunk(Base64.decode(data, Base64.DEFAULT))
                }
            }
        }
    }

    private fun playPcmChunk(pcm: ByteArray) {
        var track = audioTrack
        if (track == null) {
            val minBuf = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUTPUT_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            audioTrack = track
            track.play()
        }
        runCatching { track.write(pcm, 0, pcm.size) }
    }

    private fun cleanup(status: String) {
        if (!active.getAndSet(false)) return
        runCatching { webSocket?.close(1000, "closed") }
        webSocket = null
        val t = audioTrack
        audioTrack = null
        runCatching {
            t?.stop()
            t?.release()
        }
        mainHandler.post { listener.onSessionStateChanged(false, status) }
    }
}
