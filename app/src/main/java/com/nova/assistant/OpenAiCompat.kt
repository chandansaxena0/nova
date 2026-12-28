package com.nova.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Chat & SSE streaming client for all non-Gemini AI providers:
 * - Anthropic Claude (/v1/messages with x-api-key + anthropic-version + SSE content_block_delta)
 * - OpenAI, Groq, Grok (xAI), OpenRouter, and Custom OpenAI-Compatible Endpoints (Ollama / vLLM / gateways)
 * Gemini keeps its dedicated REST/SSE client in [GeminiClient].
 */
object OpenAiCompat {
    const val GEMINI = "gemini"
    const val GROK = "grok"
    const val OPENROUTER = "openrouter"
    const val OPENAI = "openai"
    const val GROQ = "groq"
    const val CLAUDE = "claude"
    const val CUSTOM = "custom"

    const val GROK_DEFAULT_MODEL = "grok-4-fast"
    const val OPENROUTER_DEFAULT_MODEL = "openrouter/free"
    val OPENROUTER_FREE_FALLBACKS = listOf(
        "openrouter/free",
        "google/gemma-4-31b-it:free",
        "google/gemma-4-26b-a4b-it:free",
        "nvidia/nemotron-3.5-lightning:free",
        "nvidia/nemotron-3.5-super-vl:free"
    )
    const val OPENAI_DEFAULT_MODEL = "gpt-4o-mini"
    const val GROQ_DEFAULT_MODEL = "llama-3.3-70b-versatile"
    const val CLAUDE_DEFAULT_MODEL = "claude-3-7-sonnet-latest"
    const val CUSTOM_DEFAULT_MODEL = "gpt-4o-mini"
    const val CUSTOM_DEFAULT_BASE_URL = "https://api.openai.com/v1"

    fun label(p: String) = when (p) {
        GROK -> "Grok (xAI)"
        OPENROUTER -> "OpenRouter"
        OPENAI -> "OpenAI"
        GROQ -> "Groq"
        CLAUDE -> "Claude (Anthropic)"
        CUSTOM -> "Custom / Ollama"
        else -> "Gemini"
    }

    /** Official developer console URL where users can generate their own API key (no auto-fill). */
    fun apiKeyPageUrl(providerId: String): String? = when (providerId) {
        GEMINI -> "https://aistudio.google.com/app/apikey"
        GROQ -> "https://console.groq.com/keys"
        OPENROUTER -> "https://openrouter.ai/keys"
        else -> null
    }

    fun defaultModel(p: String) = when (p) {
        GROK -> GROK_DEFAULT_MODEL
        OPENROUTER -> OPENROUTER_DEFAULT_MODEL
        OPENAI -> OPENAI_DEFAULT_MODEL
        GROQ -> GROQ_DEFAULT_MODEL
        CLAUDE -> CLAUDE_DEFAULT_MODEL
        CUSTOM -> CUSTOM_DEFAULT_MODEL
        else -> GeminiClient.DEFAULT_MODEL
    }

    fun resolveBaseUrl(p: String, customBaseUrl: String = CUSTOM_DEFAULT_BASE_URL): String = when (p) {
        GROK -> "https://api.x.ai/v1"
        OPENAI -> "https://api.openai.com/v1"
        GROQ -> "https://api.groq.com/openai/v1"
        CLAUDE -> "https://api.anthropic.com/v1"
        CUSTOM -> customBaseUrl.trim().trimEnd('/').ifEmpty { CUSTOM_DEFAULT_BASE_URL }
        else -> "https://openrouter.ai/api/v1"
    }

    private data class Resp(val code: Int, val body: String)

    fun isRateLimitError(raw: String?): Boolean {
        val m = raw.orEmpty().lowercase()
        return m.contains("http 429") || m.contains("rate limit") || m.contains("too many requests") || m.contains("quota")
    }

    private fun openConn(
        provider: String,
        key: String,
        method: String,
        path: String,
        hasPayload: Boolean,
        customBaseUrl: String,
        accept: String,
        authHeader: String = "Bearer"
    ): HttpURLConnection = (URL(resolveBaseUrl(provider, customBaseUrl) + path).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 10000
        readTimeout = 45000
        if (key.isNotBlank()) {
            if (provider == CLAUDE || (provider == CUSTOM && authHeader.equals("x-api-key", ignoreCase = true))) {
                setRequestProperty("x-api-key", key)
                if (provider == CLAUDE) setRequestProperty("anthropic-version", "2023-06-01")
            } else {
                setRequestProperty("Authorization", "Bearer $key")
            }
        } else if (provider == CLAUDE) {
            setRequestProperty("anthropic-version", "2023-06-01")
        }
        setRequestProperty("Accept", accept)
        if (provider == OPENROUTER) {
            setRequestProperty("HTTP-Referer", "https://github.com/chandansaxena0/nova")
            setRequestProperty("X-Title", "Nova Assistant")
        }
        if (hasPayload) {
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
    }

    private fun buildHeaders(
        provider: String,
        key: String,
        accept: String = "application/json",
        authHeader: String = "Bearer"
    ): Map<String, String> {
        val h = LinkedHashMap<String, String>()
        if (key.isNotBlank()) {
            if (provider == CLAUDE || (provider == CUSTOM && authHeader.equals("x-api-key", ignoreCase = true))) {
                h["x-api-key"] = key
                if (provider == CLAUDE) h["anthropic-version"] = "2023-06-01"
            } else {
                h["Authorization"] = "Bearer $key"
            }
        } else if (provider == CLAUDE) {
            h["anthropic-version"] = "2023-06-01"
        }
        h["Accept"] = accept
        if (provider == OPENROUTER) {
            h["HTTP-Referer"] = "https://github.com/chandansaxena0/nova"
            h["X-Title"] = "Nova Assistant"
        }
        return h
    }

    private fun http(
        provider: String,
        key: String,
        method: String,
        path: String,
        payload: ByteArray?,
        customBaseUrl: String = CUSTOM_DEFAULT_BASE_URL,
        authHeader: String = "Bearer"
    ): Resp {
        val url = resolveBaseUrl(provider, customBaseUrl) + path
        val headers = buildHeaders(provider, key, "application/json", authHeader)
        val r = if (method.equals("GET", ignoreCase = true) || payload == null) {
            HttpClient.get(url, headers, trackActive = true)
        } else {
            HttpClient.postJson(url, String(payload, Charsets.UTF_8), headers, trackActive = true)
        }
        return Resp(r.code, r.body)
    }

    private fun errorText(body: String): String = try {
        val j = JSONObject(body)
        when (val e = j.opt("error")) {
            is JSONObject -> e.optString("message", body)
            is String -> e
            else -> j.optString("message", body)
        }
    } catch (_: Exception) {
        body
    }

    private fun extractContent(provider: String, body: String): String {
        if (provider == CLAUDE) {
            val content = JSONObject(body).optJSONArray("content") ?: return ""
            return buildString {
                for (i in 0 until content.length()) {
                    val part = content.optJSONObject(i) ?: continue
                    if (part.optString("type") == "text") {
                        append(part.optString("text"))
                    }
                }
            }.trim()
        }
        val msg = JSONObject(body).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?: return ""
        val text = when (val c = msg.opt("content")) {
            is String -> c
            is JSONArray -> buildString {
                for (i in 0 until c.length()) append(c.optJSONObject(i)?.optString("text").orEmpty())
            }
            else -> ""
        }
        return text.replace(Regex("(?s)<think>.*?</think>"), "").trim()
    }

    /** Pure JVM-testable SSE delta parser for OpenAI / Groq / Grok / OpenRouter / Custom chat completions. */
    fun parseSseDeltaLine(line: String): String? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("data:")) return null
        val payload = trimmed.removePrefix("data:").trim()
        if (payload.isEmpty() || payload == "[DONE]") return null
        return try {
            val j = JSONObject(payload)
            val delta = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: return null
            val content = delta.opt("content")
            if (content is String) content else null
        } catch (_: Exception) {
            null
        }
    }

    /** Pure JVM-testable SSE delta parser for Anthropic Claude /v1/messages streaming events. */
    fun parseClaudeSseDeltaLine(line: String): String? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("data:")) return null
        val payload = trimmed.removePrefix("data:").trim()
        if (payload.isEmpty() || payload == "[DONE]") return null
        return try {
            val j = JSONObject(payload)
            if (j.optString("type") != "content_block_delta") return null
            val delta = j.optJSONObject("delta") ?: return null
            if (delta.optString("type") == "text_delta") delta.optString("text").takeIf { it.isNotEmpty() } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun buildClaudeBody(
        model: String,
        system: String,
        turns: List<Pair<String, String>>,
        temp: Double,
        maxTokens: Int,
        imageDataUri: String?,
        stream: Boolean
    ): ByteArray {
        val messages = JSONArray()
        turns.forEachIndexed { i, (role, text) ->
            val r = if (role == "model" || role == "assistant") "assistant" else "user"
            if (i == turns.lastIndex && imageDataUri != null && imageDataUri.startsWith("data:")) {
                val metaAndData = imageDataUri.removePrefix("data:").split(";base64,", limit = 2)
                val mime = metaAndData.getOrNull(0)?.ifBlank { "image/jpeg" } ?: "image/jpeg"
                val b64 = metaAndData.getOrNull(1).orEmpty()
                val contentArr = JSONArray()
                    .put(
                        JSONObject().put("type", "image").put(
                            "source",
                            JSONObject().put("type", "base64").put("media_type", mime).put("data", b64)
                        )
                    )
                    .put(JSONObject().put("type", "text").put("text", text))
                messages.put(JSONObject().put("role", r).put("content", contentArr))
            } else {
                messages.put(JSONObject().put("role", r).put("content", text))
            }
        }
        val body = JSONObject()
            .put("model", model.trim().ifEmpty { CLAUDE_DEFAULT_MODEL })
            .put("max_tokens", maxOf(maxTokens, 768))
            .put("temperature", temp.coerceIn(0.0, 1.0))
            .put("messages", messages)
        if (system.isNotBlank()) body.put("system", system)
        if (stream) body.put("stream", true)
        return body.toString().toByteArray(Charsets.UTF_8)
    }

    private fun buildChatBody(
        provider: String,
        model: String,
        system: String,
        turns: List<Pair<String, String>>,
        temp: Double,
        maxTokens: Int,
        imageDataUri: String?,
        stream: Boolean
    ): ByteArray {
        if (provider == CLAUDE) return buildClaudeBody(model, system, turns, temp, maxTokens, imageDataUri, stream)
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        turns.forEachIndexed { i, (role, text) ->
            val r = if (role == "model") "assistant" else role
            if (i == turns.lastIndex && imageDataUri != null) {
                val parts = JSONArray()
                    .put(JSONObject().put("type", "text").put("text", text))
                    .put(
                        JSONObject().put("type", "image_url")
                            .put("image_url", JSONObject().put("url", imageDataUri))
                    )
                messages.put(JSONObject().put("role", r).put("content", parts))
            } else {
                messages.put(JSONObject().put("role", r).put("content", text))
            }
        }
        val resolvedModel = model.trim().ifEmpty { defaultModel(provider) }
        val lowerModel = resolvedModel.lowercase()
        val body = JSONObject()
            .put("model", resolvedModel)
            .put("messages", messages)
            .put("temperature", temp)
            .put("max_tokens", maxOf(maxTokens, 1024))
        if (provider == GROQ && (lowerModel.contains("qwen") || lowerModel.contains("gpt-oss") || lowerModel.contains("deepseek") || lowerModel.contains("muse"))) {
            body.put("reasoning_format", "hidden")
        }
        if (stream) body.put("stream", true)
        return body.toString().toByteArray(Charsets.UTF_8)
    }

    /** Streaming SSE completion; falls back gracefully if server returns non-SSE JSON. */
    fun chatStream(
        provider: String,
        rawKey: String,
        model: String,
        system: String,
        turns: List<Pair<String, String>>,
        temp: Double,
        maxTokens: Int,
        customBaseUrl: String = CUSTOM_DEFAULT_BASE_URL,
        onDelta: (String) -> Unit,
        authHeader: String = "Bearer"
    ): String {
        val key = rawKey.trim()
        val payload = buildChatBody(provider, model, system, turns, temp, maxTokens, null, stream = true)
        val path = if (provider == CLAUDE) "/messages" else "/chat/completions"
        val conn = openConn(provider, key, "POST", path, true, customBaseUrl, "text/event-stream", authHeader)
        AiRouter.registerActiveConnection(conn)
        try {
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw RuntimeException("HTTP $code: ${errorText(errBody).take(200)}")
            }
            val ct = conn.contentType.orEmpty().lowercase()
            if (!ct.contains("text/event-stream")) {
                val full = conn.inputStream.bufferedReader().use { it.readText() }
                val text = extractContent(provider, full)
                if (text.isNotEmpty()) onDelta(text)
                return text
            }
            val sb = StringBuilder()
            var inThink = false
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    if (AiRouter.isCancelled()) throw RuntimeException("Request cancelled")
                    val line = reader.readLine() ?: break
                    val chunk = if (provider == CLAUDE) {
                        parseClaudeSseDeltaLine(line)
                    } else {
                        parseSseDeltaLine(line)
                    } ?: continue
                    if (chunk.contains("<think>")) inThink = true
                    if (inThink) {
                        if (chunk.contains("</think>")) {
                            inThink = false
                            val after = chunk.substringAfter("</think>")
                            if (after.isNotEmpty()) {
                                sb.append(after)
                                onDelta(after)
                            }
                        }
                        continue
                    }
                    sb.append(chunk)
                    onDelta(chunk)
                }
            }
            return sb.toString().trim()
        } finally {
            AiRouter.clearActiveConnection(conn)
            conn.disconnect()
        }
    }

    /** turns = list of (role, text), role is "user" or "model"/"assistant". Throws RuntimeException("HTTP code: msg"). */
    fun chat(
        provider: String,
        rawKey: String,
        model: String,
        system: String,
        turns: List<Pair<String, String>>,
        temp: Double,
        maxTokens: Int,
        imageDataUri: String? = null,
        customBaseUrl: String = CUSTOM_DEFAULT_BASE_URL,
        authHeader: String = "Bearer"
    ): String {
        val key = rawKey.trim()
        val path = if (provider == CLAUDE) "/messages" else "/chat/completions"
        val modelsToTry = if (provider == OPENROUTER) {
            (listOf(model.trim().ifEmpty { OPENROUTER_DEFAULT_MODEL }) + OPENROUTER_FREE_FALLBACKS).distinct()
        } else {
            listOf(model)
        }

        var last: Exception? = null
        for ((idx, candidateModel) in modelsToTry.withIndex()) {
            val payload = buildChatBody(provider, candidateModel, system, turns, temp, maxTokens, imageDataUri, stream = false)
            for (attempt in 0..2) {
                if (AiRouter.isCancelled()) throw RuntimeException("Request cancelled")
                try {
                    val r = http(provider, key, "POST", path, payload, customBaseUrl, authHeader)
                    if (r.code in 200..299) return extractContent(provider, r.body)
                    throw RuntimeException("HTTP ${r.code}: ${errorText(r.body).take(200)}")
                } catch (e: Exception) {
                    last = e
                    if (AiRouter.isCancelled()) throw e
                    val m = e.message.orEmpty()
                    val canCascadeOpenRouter = provider == OPENROUTER && idx < modelsToTry.lastIndex && (
                        m.contains("HTTP 429") || m.contains("HTTP 503") ||
                        m.contains("HTTP 404") || m.contains("HTTP 402")
                    )
                    if (canCascadeOpenRouter) break
                    val retry = e is SocketTimeoutException || m.contains("HTTP 429") ||
                        m.contains("HTTP 502") || m.contains("HTTP 503") || m.contains("HTTP 529")
                    if (attempt == 2 || !retry) throw e
                    Thread.sleep(AiRouter.backoffDelayMs(attempt))
                }
            }
        }
        throw last ?: RuntimeException("Request failed")
    }

    fun fetchAvailableModels(
        provider: String,
        rawKey: String,
        customBaseUrl: String = CUSTOM_DEFAULT_BASE_URL,
        authHeader: String = "Bearer"
    ): List<String> {
        val key = rawKey.trim().replace("\"", "").replace("'", "").replace("\\s+".toRegex(), "")
        val r = http(provider, key, "GET", "/models", null, customBaseUrl, authHeader)
        if (r.code !in 200..299) throw RuntimeException("HTTP ${r.code}: ${errorText(r.body).take(200)}")
        val root = JSONObject(r.body)
        val out = LinkedHashSet<String>()
        root.optJSONArray("data")?.let { arr ->
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optString("id")?.trim().orEmpty()
                if (id.isNotBlank()) out.add(id)
            }
        }
        root.optJSONArray("models")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = (obj.optString("id").ifBlank { obj.optString("name") }).trim()
                if (id.isNotBlank()) out.add(id)
            }
        }
        return out.toList()
    }

    private fun listModels(
        provider: String,
        key: String,
        customBaseUrl: String = CUSTOM_DEFAULT_BASE_URL,
        authHeader: String = "Bearer"
    ): List<String> = fetchAvailableModels(provider, key, customBaseUrl, authHeader)

    /** Used by "Save & Test". Picks a working model automatically when the typed one does not exist. */
    fun test(
        provider: String,
        rawKey: String,
        preferred: String,
        customBaseUrl: String = CUSTOM_DEFAULT_BASE_URL,
        authHeader: String = "Bearer"
    ): GeminiClient.TestOutcome {
        val key = rawKey.trim().replace("\"", "").replace("'", "").replace("\\s+".toRegex(), "")
        if (key.isEmpty() && provider != CUSTOM) return GeminiClient.TestOutcome(false, preferred, "API key is empty.")
        var model = preferred.trim().ifEmpty { defaultModel(provider) }
        try {
            if (provider == GROK || provider == CUSTOM) {
                val ids = runCatching { listModels(provider, key, customBaseUrl, authHeader) }.getOrDefault(emptyList())
                if (ids.isNotEmpty() && model !in ids) {
                    val bad = listOf("image", "imagine", "vision", "reasoning", "embed")
                    model = if (provider == GROK) {
                        ids.firstOrNull { it.contains("grok") && it.contains("fast") && bad.none { b -> it.contains(b) } }
                            ?: ids.firstOrNull { it.startsWith("grok") && bad.none { b -> it.contains(b) } }
                            ?: model
                    } else {
                        ids.firstOrNull { bad.none { b -> it.contains(b, ignoreCase = true) } } ?: ids.first()
                    }
                }
            }
            val candidates = if (provider == OPENROUTER) {
                (listOf(model) + OPENROUTER_FREE_FALLBACKS).distinct()
            } else listOf(model)
            var lastErr: Exception? = null
            var succeeded = false
            for (cand in candidates) {
                try {
                    model = cand
                    chat(provider, key, cand, "Reply with OK.", listOf("user" to "Say OK"), 0.0, 20, null, customBaseUrl, authHeader)
                    succeeded = true
                    break
                } catch (e: RuntimeException) {
                    lastErr = e
                    val msg = e.message.orEmpty()
                    val retryable = provider == OPENROUTER && (
                        msg.contains("HTTP 429") || msg.contains("HTTP 503") ||
                        msg.contains("HTTP 404") || msg.contains("HTTP 402")
                    )
                    if (!retryable) throw e
                }
            }
            if (!succeeded) throw (lastErr ?: RuntimeException("All fallback models failed."))
            return GeminiClient.TestOutcome(true, model, "Connected! ${label(provider)} ($model) is working.")
        } catch (_: java.net.UnknownHostException) {
            return GeminiClient.TestOutcome(false, preferred, "No internet. Check your network.")
        } catch (e: Exception) {
            return GeminiClient.TestOutcome(false, preferred, friendly(provider, e.message))
        }
    }

    fun friendly(provider: String, raw: String?): String {
        val m = raw.orEmpty()
        val n = label(provider)
        return when {
            m.contains("HTTP 401") -> "$n API key is invalid or expired. Create a fresh key and save it again."
            m.contains("HTTP 402") -> "$n says there are not enough credits (HTTP 402). Add credits or use a free model."
            m.contains("HTTP 403") -> "$n refused the key (HTTP 403). The account may need credits or permission. ${m.take(120)}"
            m.contains("HTTP 404") -> "$n model not found (HTTP 404). Clear the model box and save to use the default."
            m.contains("HTTP 429") -> "$n rate limit reached (HTTP 429). Try again in a moment."
            else -> "$n error: ${m.take(150)}"
        }
    }
}
