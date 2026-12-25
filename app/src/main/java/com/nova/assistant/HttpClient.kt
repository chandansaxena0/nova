package com.nova.assistant

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Shared HTTP/1.1 + TLS connection-pooled networking client for Nova v25.0.
 * Eliminates HTTP/2 stream-reset failures across OpenRouter/Gemini/Groq/OpenAI while keeping
 * pooled TLS reuse and 1-time automatic retry on transient stream/socket resets.
 */
object HttpClient {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    val shared: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    val streaming: OkHttpClient by lazy {
        shared.newBuilder()
            .readTimeout(65, TimeUnit.SECONDS)
            .build()
    }

    private val activeCallRef = AtomicReference<Call?>(null)

    data class HttpResponse(val code: Int, val body: String)

    fun cancelActiveCall() {
        runCatching { activeCallRef.getAndSet(null)?.cancel() }
    }

    fun isTransientStreamError(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            val msg = cur.message?.lowercase(Locale.ROOT).orEmpty()
            if (msg.contains("stream was reset") ||
                msg.contains("unexpected end of stream") ||
                msg.contains("connection reset") ||
                msg.contains("reset by peer") ||
                msg.contains("broken pipe") ||
                msg.contains("protocol_error")
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun <T> executeWithRetry(
        buildCall: () -> Call,
        trackActive: Boolean,
        block: (Call) -> T
    ): T {
        var attempt = 0
        while (true) {
            val call = buildCall()
            if (trackActive) activeCallRef.set(call)
            try {
                return block(call)
            } catch (io: IOException) {
                if (attempt == 0 && !AiRouter.isCancelled() && isTransientStreamError(io)) {
                    attempt++
                    continue
                }
                throw io
            } finally {
                if (trackActive) activeCallRef.compareAndSet(call, null)
            }
        }
    }

    fun get(url: String, headers: Map<String, String> = emptyMap(), trackActive: Boolean = false): HttpResponse {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        val request = builder.build()
        return executeWithRetry({ shared.newCall(request) }, trackActive) { call ->
            call.execute().use { resp ->
                HttpResponse(resp.code, resp.body?.string().orEmpty())
            }
        }
    }

    fun postJson(
        url: String,
        jsonBody: String,
        headers: Map<String, String> = emptyMap(),
        trackActive: Boolean = true
    ): HttpResponse {
        val builder = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(JSON_MEDIA))
        headers.forEach { (k, v) -> builder.header(k, v) }
        val request = builder.build()
        return executeWithRetry({ shared.newCall(request) }, trackActive) { call ->
            call.execute().use { resp ->
                HttpResponse(resp.code, resp.body?.string().orEmpty())
            }
        }
    }

    /**
     * Streams Server-Sent Events (SSE) over HTTP/1.1 pooled OkHttp connection.
     * Invokes [onDataLine] for every `data: ...` payload line until `[DONE]` or cancellation.
     * Automatically retries once on transient IOException before any token has streamed.
     */
    fun postSseStream(
        url: String,
        jsonBody: String,
        headers: Map<String, String> = emptyMap(),
        onDataLine: (String) -> Unit
    ): HttpResponse {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "text/event-stream")
            .post(jsonBody.toRequestBody(JSON_MEDIA))
        headers.forEach { (k, v) -> builder.header(k, v) }
        val request = builder.build()
        var receivedAnyData = false
        var attempt = 0
        while (true) {
            val call = streaming.newCall(request)
            activeCallRef.set(call)
            try {
                return call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return HttpResponse(resp.code, resp.body?.string().orEmpty())
                    }
                    val stream = resp.body?.byteStream() ?: return HttpResponse(resp.code, "")
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { br ->
                        while (true) {
                            if (AiRouter.isCancelled()) {
                                call.cancel()
                                break
                            }
                            val line = br.readLine() ?: break
                            val trimmed = line.trim()
                            if (!trimmed.startsWith("data:")) continue
                            val payload = trimmed.removePrefix("data:").trim()
                            if (payload.isEmpty() || payload == "[DONE]") continue
                            receivedAnyData = true
                            onDataLine(payload)
                        }
                    }
                    HttpResponse(resp.code, "")
                }
            } catch (io: IOException) {
                if (attempt == 0 && !receivedAnyData && !AiRouter.isCancelled() && isTransientStreamError(io)) {
                    attempt++
                    continue
                }
                throw io
            } finally {
                activeCallRef.compareAndSet(call, null)
            }
        }
    }
}
