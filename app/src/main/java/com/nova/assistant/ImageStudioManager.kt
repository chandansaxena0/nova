package com.nova.assistant

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * AI Image Generation Studio Engine:
 * - Multi-provider generation & editing: Gemini Image Gen / Imagen, OpenAI gpt-image-1 / dall-e-3,
 *   Custom OpenAI-compatible /images/generations, and optional HuggingFace Inference FLUX.1-schnell.
 * - Studio Presets: Realistic, Logo, Thumbnail, Poster, Banner, and Multi-Variations.
 * - On-device Bitmap tools: Enhancement (ColorMatrix), Smart Edge-Flood Background Removal (transparent PNG),
 *   Save to Pictures/Nova Studio, Share via FileProvider, and direct handoff to Autonomous Web Agent for upload.
 */
object ImageStudioManager {

    enum class StudioPreset(val label: String, val promptPrefix: String) {
        REALISTIC("Realistic Photo", "Photorealistic, crisp natural lighting, ultra detailed, 8k DSLR photography: "),
        LOGO("Logo", "Clean minimalist vector brand logo design, centered mark on solid neutral background, sharp edges: "),
        THUMBNAIL("Thumbnail", "High-contrast 16:9 YouTube thumbnail artwork, bold focal subject, vibrant cinematic lighting: "),
        POSTER("Poster", "Editorial graphic design poster composition, balanced typography space, rich visual hierarchy: "),
        BANNER("Banner", "Wide 16:9 modern website hero banner graphic, clean negative space, refined aesthetic: ")
    }

    data class GeneratedImage(
        val file: File,
        val promptUsed: String,
        val providerLabel: String,
        val width: Int,
        val height: Int
    )

    data class GenerationOutcome(
        val ok: Boolean,
        val images: List<GeneratedImage> = emptyList(),
        val message: String
    )

    @Volatile
    var lastGeneratedFile: File? = null
        private set

    fun imagesDir(context: Context): File = File(context.filesDir, "nova_images").apply { mkdirs() }

    fun listSavedImages(context: Context): List<File> =
        imagesDir(context).listFiles()?.filter { it.isFile && (it.extension.equals("png", true) || it.extension.equals("jpg", true)) }
            ?.sortedByDescending { it.lastModified() }.orEmpty()

    fun buildPromptWithPreset(rawPrompt: String, preset: StudioPreset, variationIndex: Int = 0): String {
        val base = rawPrompt.trim()
        val varNote = when (variationIndex) {
            1 -> " (alternative angle and lighting variation)"
            2 -> " (minimal refined composition variation)"
            else -> ""
        }
        return if (base.startsWith(preset.promptPrefix, ignoreCase = true)) base + varNote
        else "${preset.promptPrefix}$base$varNote"
    }

    fun generateImages(
        context: Context,
        rawPrompt: String,
        preset: StudioPreset = StudioPreset.REALISTIC,
        variations: Int = 1,
        sourceImageForEdit: File? = null
    ): GenerationOutcome {
        val cleanPrompt = HinglishConverter.toHinglish(rawPrompt).trim()
        if (cleanPrompt.isBlank()) {
            return GenerationOutcome(false, emptyList(), "Image prompt khali hai. Bolo ya type karo kya banana hai.")
        }
        if (!PhoneInfoHelper.isOnline(context)) {
            return GenerationOutcome(false, emptyList(), "Internet band hai. AI image generation ke liye internet ON karo.")
        }

        val count = variations.coerceIn(1, 3)
        val prefProvider = Prefs.imageProvider(context)
        val candidates = buildProviderOrder(context, prefProvider)
        if (candidates.isEmpty()) {
            return GenerationOutcome(
                false,
                emptyList(),
                "Image generation ke liye Gemini, OpenAI, Custom endpoint, ya HuggingFace API key Settings/Studio me save karo."
            )
        }

        val results = ArrayList<GeneratedImage>()
        var lastError = ""

        for (v in 0 until count) {
            if (AiRouter.isCancelled()) break
            val prompt = buildPromptWithPreset(cleanPrompt, preset, v)
            var generatedOne: GeneratedImage? = null

            for (prov in candidates) {
                if (AiRouter.isCancelled()) break
                try {
                    val bmpAndLabel = when (prov) {
                        OpenAiCompat.GEMINI -> generateWithGemini(context, prompt, sourceImageForEdit)
                        OpenAiCompat.OPENAI -> generateWithOpenAiCompatible(
                            "https://api.openai.com/v1",
                            Prefs.aiKey(context, OpenAiCompat.OPENAI),
                            prompt,
                            preferGptImage = true,
                            label = "OpenAI Image"
                        )
                        OpenAiCompat.CUSTOM -> generateWithOpenAiCompatible(
                            Prefs.customAiBaseUrl(context),
                            Prefs.aiKey(context, OpenAiCompat.CUSTOM),
                            prompt,
                            preferGptImage = false,
                            label = "Custom Endpoint"
                        )
                        "huggingface" -> generateWithHuggingFace(Prefs.huggingFaceKey(context), prompt)
                        "pollinations" -> if (sourceImageForEdit == null) generateWithPollinations(prompt) else null
                        else -> null
                    }
                    if (bmpAndLabel != null) {
                        val (bmp, providerName) = bmpAndLabel
                        val file = saveBitmapInternal(context, bmp, "${preset.name.lowercase()}_${v + 1}")
                        bmp.recycle()
                        generatedOne = GeneratedImage(file, prompt, providerName, 0, 0).let { gi ->
                            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(file.absolutePath, opts)
                            gi.copy(width = opts.outWidth, height = opts.outHeight)
                        }
                        lastGeneratedFile = file
                        break
                    }
                } catch (e: Exception) {
                    lastError = "${prov.uppercase(Locale.ROOT)}: ${e.message?.take(140)}"
                }
            }
            if (generatedOne != null) results.add(generatedOne)
        }

        return if (results.isNotEmpty()) {
            GenerationOutcome(
                true,
                results,
                "Generated ${results.size} image(s) via ${results.first().providerLabel}."
            )
        } else {
            GenerationOutcome(
                false,
                emptyList(),
                lastError.ifBlank { "Image generate nahi ho payi. Provider API key / billing / model permission check karo." }
            )
        }
    }

    private fun buildProviderOrder(context: Context, preferred: String): List<String> {
        val available = ArrayList<String>()
        if (Prefs.aiKey(context, OpenAiCompat.OPENAI).isNotEmpty()) available.add(OpenAiCompat.OPENAI)
        if (Prefs.aiKey(context, OpenAiCompat.GEMINI).isNotEmpty()) available.add(OpenAiCompat.GEMINI)
        if (Prefs.huggingFaceKey(context).isNotEmpty()) available.add("huggingface")
        if (Prefs.aiKey(context, OpenAiCompat.CUSTOM).isNotEmpty()) available.add(OpenAiCompat.CUSTOM)
        available.add("pollinations")

        if (preferred != "auto" && preferred in available) {
            return listOf(preferred) + available.filter { it != preferred }
        }
        return available
    }

    private fun generateWithPollinations(prompt: String): Pair<Bitmap, String>? {
        val encoded = URLEncoder.encode(prompt.take(360), "UTF-8")
        val seed = (System.currentTimeMillis() % 999999L).coerceAtLeast(1L)
        val url = "https://image.pollinations.ai/prompt/$encoded?width=1024&height=1024&nologo=true&seed=$seed"
        val bmp = downloadBitmap(url) ?: throw RuntimeException("Pollinations endpoint unavailable")
        return bmp to "Pollinations Free AI"
    }

    private fun generateWithGemini(context: Context, prompt: String, editSource: File?): Pair<Bitmap, String>? {
        val key = Prefs.aiKey(context, OpenAiCompat.GEMINI)
        if (key.isEmpty()) return null

        // 1) Gemini native multimodal image generation / editing models
        val genModels = listOf(
            "gemini-2.0-flash-exp-image-generation",
            "gemini-2.0-flash-preview-image-generation",
            "gemini-2.5-flash-image-preview"
        )
        var lastErr: Exception? = null
        for (model in genModels) {
            try {
                val parts = JSONArray().put(JSONObject().put("text", prompt))
                if (editSource != null && editSource.exists()) {
                    val bytes = editSource.readBytes()
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/png").put("data", b64)))
                }
                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                    .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE")))

                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
                val resp = postJsonWithGeminiAuth(url, key, body)
                if (resp.first in 200..299) {
                    val bmp = extractGeminiInlineImage(resp.second)
                    if (bmp != null) return bmp to "Gemini ($model)"
                } else {
                    lastErr = RuntimeException("HTTP ${resp.first}: ${resp.second.take(150)}")
                }
            } catch (e: Exception) {
                lastErr = e
            }
        }

        // 2) Imagen 3 predict endpoint (when no editSource)
        if (editSource == null) {
            val imagenUrl = "https://generativelanguage.googleapis.com/v1beta/models/imagen-3.0-generate-002:predict"
            val body = JSONObject()
                .put("instances", JSONArray().put(JSONObject().put("prompt", prompt)))
                .put("parameters", JSONObject().put("sampleCount", 1))
            val resp = postJsonWithGeminiAuth(imagenUrl, key, body)
            if (resp.first in 200..299) {
                val preds = JSONObject(resp.second).optJSONArray("predictions")
                val b64 = preds?.optJSONObject(0)?.optString("bytesBase64Encoded").orEmpty()
                if (b64.isNotEmpty()) {
                    val raw = Base64.decode(b64, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(raw, 0, raw.size)?.let { return it to "Gemini Imagen 3" }
                }
            } else {
                lastErr = RuntimeException("Imagen HTTP ${resp.first}: ${resp.second.take(150)}")
            }
        }

        throw lastErr ?: RuntimeException("Gemini image endpoint returned no image.")
    }

    private fun extractGeminiInlineImage(respBody: String): Bitmap? {
        val cands = JSONObject(respBody).optJSONArray("candidates") ?: return null
        val parts = cands.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return null
        for (i in 0 until parts.length()) {
            val p = parts.optJSONObject(i) ?: continue
            val inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data") ?: continue
            val b64 = inline.optString("data", "")
            if (b64.isNotEmpty()) {
                val raw = Base64.decode(b64, Base64.DEFAULT)
                val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                if (bmp != null) return bmp
            }
        }
        return null
    }

    private fun generateWithOpenAiCompatible(
        baseUrl: String,
        key: String,
        prompt: String,
        preferGptImage: Boolean,
        label: String
    ): Pair<Bitmap, String>? {
        if (key.isEmpty()) return null
        val models = if (preferGptImage) listOf("gpt-image-1", "dall-e-3") else listOf("dall-e-3", "gpt-image-1")
        var lastErr: Exception? = null
        for (m in models) {
            try {
                val body = JSONObject()
                    .put("model", m)
                    .put("prompt", prompt)
                    .put("n", 1)
                    .put("size", "1024x1024")
                if (m == "dall-e-3") body.put("response_format", "b64_json")

                val conn = (URL("${baseUrl.trimEnd('/')}/images/generations").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 12000
                    readTimeout = 60000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $key")
                    setRequestProperty("Content-Type", "application/json")
                }
                AiRouter.registerActiveConnection(conn)
                try {
                    conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                    if (code !in 200..299) {
                        lastErr = RuntimeException("HTTP $code: ${text.take(160)}")
                        continue
                    }
                    val first = JSONObject(text).optJSONArray("data")?.optJSONObject(0) ?: continue
                    val b64 = first.optString("b64_json", "")
                    if (b64.isNotEmpty()) {
                        val raw = Base64.decode(b64, Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(raw, 0, raw.size)?.let { return it to "$label ($m)" }
                    }
                    val imgUrl = first.optString("url", "")
                    if (imgUrl.startsWith("http")) {
                        downloadBitmap(imgUrl)?.let { return it to "$label ($m)" }
                    }
                } finally {
                    AiRouter.clearActiveConnection(conn)
                    conn.disconnect()
                }
            } catch (e: Exception) {
                lastErr = e
            }
        }
        throw lastErr ?: RuntimeException("$label image generation failed")
    }

    private fun generateWithHuggingFace(hfKey: String, prompt: String): Pair<Bitmap, String>? {
        if (hfKey.isEmpty()) return null
        val url = "https://router.huggingface.co/hf-inference/models/black-forest-labs/FLUX.1-schnell"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 65000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $hfKey")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "image/png")
        }
        AiRouter.registerActiveConnection(conn)
        try {
            val payload = JSONObject().put("inputs", prompt).toString().toByteArray(Charsets.UTF_8)
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw RuntimeException("HuggingFace HTTP $code: ${err.take(150)}")
            }
            val bytes = conn.inputStream.readBytes()
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw RuntimeException("HuggingFace returned invalid image bytes")
            return bmp to "HuggingFace FLUX.1"
        } finally {
            AiRouter.clearActiveConnection(conn)
            conn.disconnect()
        }
    }

    private fun postJsonWithGeminiAuth(urlStr: String, key: String, body: JSONObject): Pair<Int, String> {
        val payload = body.toString().toByteArray(Charsets.UTF_8)
        fun attempt(useBearer: Boolean): Pair<Int, String> {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12000
                readTimeout = 60000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                if (useBearer) setRequestProperty("Authorization", "Bearer $key")
                else setRequestProperty("x-goog-api-key", key)
            }
            AiRouter.registerActiveConnection(conn)
            return try {
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
            } finally {
                AiRouter.clearActiveConnection(conn)
                conn.disconnect()
            }
        }
        val first = attempt(false)
        return if (first.first == 401 || first.first == 403 || first.second.contains("ACCESS_TOKEN_TYPE_UNSUPPORTED", true)) {
            attempt(true)
        } else first
    }

    private fun downloadBitmap(urlStr: String): Bitmap? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 25000
        }
        return try {
            if (conn.responseCode in 200..299) BitmapFactory.decodeStream(conn.inputStream) else null
        } finally {
            conn.disconnect()
        }
    }

    // ------------------------------------------------------------------ On-Device Image Tools

    fun saveBitmapInternal(context: Context, bmp: Bitmap, prefix: String): File {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val slug = prefix.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_]+"), "_").take(24)
        val out = File(imagesDir(context), "nova_${slug}_${ts}.png")
        FileOutputStream(out).use { fos -> bmp.compress(Bitmap.CompressFormat.PNG, 96, fos) }
        lastGeneratedFile = out
        return out
    }

    /** Enhances contrast, vividness, and tonal clarity locally on-device. */
    fun enhanceImageFile(context: Context, sourceFile: File): File? {
        val src = BitmapFactory.decodeFile(sourceFile.absolutePath) ?: return null
        return try {
            val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val contrast = 1.14f
            val brightness = -10f
            val cm = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, brightness,
                    0f, contrast, 0f, 0f, brightness,
                    0f, 0f, contrast, 0f, brightness,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            val sat = ColorMatrix().apply { setSaturation(1.16f) }
            cm.postConcat(sat)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) }
            canvas.drawBitmap(src, 0f, 0f, paint)
            val saved = saveBitmapInternal(context, out, "enhanced")
            out.recycle()
            saved
        } finally {
            src.recycle()
        }
    }

    /**
     * On-device smart edge-flood background removal producing a transparent PNG.
     * Samples edge corners/borders and removes connected backdrop pixels within color tolerance.
     */
    fun removeBackgroundFile(context: Context, sourceFile: File, tolerance: Float = 44f): File? {
        val raw = BitmapFactory.decodeFile(sourceFile.absolutePath) ?: return null
        val maxDim = 720
        val scale = minOf(1f, maxDim.toFloat() / maxOf(raw.width, raw.height).coerceAtLeast(1))
        val w = (raw.width * scale).toInt().coerceAtLeast(1)
        val h = (raw.height * scale).toInt().coerceAtLeast(1)
        val bmp = if (scale < 0.99f) Bitmap.createScaledBitmap(raw, w, h, true).also { raw.recycle() }
        else raw.copy(Bitmap.Config.ARGB_8888, true).also { raw.recycle() }

        return try {
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)

            // Sample 4 corners to estimate backdrop color
            val corners = intArrayOf(
                pixels[0],
                pixels[w - 1],
                pixels[(h - 1) * w],
                pixels[h * w - 1]
            )
            val bgR = corners.sumOf { Color.red(it) } / 4f
            val bgG = corners.sumOf { Color.green(it) } / 4f
            val bgB = corners.sumOf { Color.blue(it) } / 4f

            val visited = BooleanArray(w * h)
            val queue = IntArray(w * h)
            var head = 0
            var tail = 0

            fun seedIfBg(idx: Int) {
                if (visited[idx]) return
                if (colorDist(pixels[idx], bgR, bgG, bgB) <= tolerance * 1.15f) {
                    visited[idx] = true
                    queue[tail++] = idx
                }
            }

            for (x in 0 until w) {
                seedIfBg(x)
                seedIfBg((h - 1) * w + x)
            }
            for (y in 0 until h) {
                seedIfBg(y * w)
                seedIfBg(y * w + (w - 1))
            }

            while (head < tail) {
                val cur = queue[head++]
                pixels[cur] = Color.TRANSPARENT
                val x = cur % w
                val y = cur / w
                val neighbors = intArrayOf(
                    if (x > 0) cur - 1 else -1,
                    if (x + 1 < w) cur + 1 else -1,
                    if (y > 0) cur - w else -1,
                    if (y + 1 < h) cur + w else -1
                )
                for (nb in neighbors) {
                    if (nb >= 0 && !visited[nb]) {
                        val d = colorDist(pixels[nb], bgR, bgG, bgB)
                        if (d <= tolerance) {
                            visited[nb] = true
                            queue[tail++] = nb
                        } else if (d <= tolerance * 1.45f) {
                            visited[nb] = true
                            val alpha = (((d - tolerance) / (tolerance * 0.45f)) * 255f).toInt().coerceIn(20, 220)
                            val c = pixels[nb]
                            pixels[nb] = Color.argb(alpha, Color.red(c), Color.green(c), Color.blue(c))
                        }
                    }
                }
            }

            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            out.setPixels(pixels, 0, w, 0, 0, w, h)
            val saved = saveBitmapInternal(context, out, "nobg")
            out.recycle()
            saved
        } finally {
            bmp.recycle()
        }
    }

    private fun colorDist(px: Int, r: Float, g: Float, b: Float): Float {
        val dr = Color.red(px) - r
        val dg = Color.green(px) - g
        val db = Color.blue(px) - b
        return sqrt(dr * dr + dg * dg + db * db)
    }

    fun exportToGallery(context: Context, file: File): String {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/NovaStudio")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return "Gallery save fail: MediaStore URI null."
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { inp -> inp.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                "Saved to Pictures/NovaStudio/${file.name}"
            } else {
                "Saved internally at ${file.name} (use Share to export)."
            }
        } catch (e: Exception) {
            "Gallery save error: ${e.message?.take(90)}"
        }
    }

    fun shareImage(context: Context, file: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "Share ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}
