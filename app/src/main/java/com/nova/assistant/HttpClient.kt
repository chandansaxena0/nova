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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Shared TLS connection-pooled networking client for Nova v24.0.
 * Uses HTTP/1.1 by default to permanently eliminate OkHttp HTTP/2 `stream was reset`
 * errors on mobile networks / OpenRouter / Gemini proxies, with automatic 1-time retry
 * on transient connection resets.
 */
object HttpClient {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    val shared: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(6, 3, TimeUnit.MINUTES))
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

    private fun isTransientReset(e: IOException): Boolean {
        val m = e.message.orEmpty().lowercase()
        return m.contains("stream was reset") ||
            m.contains("unexpected end of stream") ||
            m.contains("connection reset") ||
            m.contains("broken pipe")
    }

    fun get(url: String, headers: Map<String, String> = emptyMap(), trackActive: Boolean = false): HttpResponse {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        val req = builder.build()
        var lastErr: IOException? = null
        for (attempt in 0..1) {
            val call = shared.newCall(req)
            if (trackActive) activeCallRef.set(call)
            try {
                return call.execute().use { resp ->
                    HttpResponse(resp.code, resp.body?.string().orEmpty())
                }
            } catch (e: IOException) {
                lastErr = e
                if (attempt == 0 && !AiRouter.isCancelled() && isTransientReset(e)) {
                    runCatching { Thread.sleep(280) }
                    continue
                }
                throw e
            } finally {
                if (trackActive) activeCallRef.compareAndSet(call, null)
            }
        }
        throw lastErr ?: IOException("HTTP GET failed")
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
        val req = builder.build()
        var lastErr: IOException? = null
        for (attempt in 0..1) {
            val call = shared.newCall(req)
            if (trackActive) activeCallRef.set(call)
            try {
                return call.execute().use { resp ->
                    HttpResponse(resp.code, resp.body?.string().orEmpty())
                }
            } catch (e: IOException) {
                lastErr = e
                if (attempt == 0 && !AiRouter.isCancelled() && isTransientReset(e)) {
                    runCatching { Thread.sleep(320) }
                    continue
                }
                throw e
            } finally {
                if (trackActive) activeCallRef.compareAndSet(call, null)
            }
        }
        throw lastErr ?: IOException("HTTP POST failed")
    }

    /**
     * Streams Server-Sent Events (SSE) over pooled OkHttp connection.
     * Invokes [onDataLine] for every `data: ...` payload line until `[DONE]` or cancellation.
     * Returns HTTP status code and error body (empty string on 2xx).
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
        val call = streaming.newCall(builder.build())
        activeCallRef.set(call)
        return try {
            call.execute().use { resp ->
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
                        onDataLine(payload)
                    }
                }
                HttpResponse(resp.code, "")
            }
        } finally {
            activeCallRef.compareAndSet(call, null)
        }
    }
}
