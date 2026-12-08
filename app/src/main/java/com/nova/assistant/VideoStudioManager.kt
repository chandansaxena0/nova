package com.nova.assistant

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.text.TextPaint
import android.util.Base64
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * AI Video Studio Engine:
 * - AI Video Script Writer & Scene Planner
 * - Real SRT & WebVTT (.srt / .vtt) Captions / Subtitles Generator
 * - On-Device Short-Form Reel MP4 Builder (Canvas -> MediaCodec Surface -> MediaMuxer) with burned-in captions
 * - Cloud Text-to-Video & Image-to-Video integration (Gemini Veo / Custom Runway-Replicate-Fal REST API)
 *   with honest capability & credential reporting (never simulates fake success).
 */
object VideoStudioManager {

    data class VideoOutcome(
        val ok: Boolean,
        val file: File? = null,
        val message: String
    )

    fun videosDir(context: Context): File = File(context.filesDir, "nova_videos").apply { mkdirs() }

    fun listSavedVideos(context: Context): List<File> =
        videosDir(context).listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()

    fun generateVideoScript(context: Context, topic: String, durationSec: Int = 30): String {
        val clean = HinglishConverter.toHinglish(topic).trim()
        if (clean.isBlank()) return "Video script ke liye topic likho ya bolo."
        if (!PhoneInfoHelper.isOnline(context) || !Prefs.hasAi(context)) {
            return buildOfflineScriptTemplate(clean, durationSec)
        }
        val sys = """
You are Nova's Short-Form Video Script Director.
Write a crisp ${durationSec}-second video script with:
1) Hook (0-3s)
2) 3-4 numbered visual scenes with B-roll/camera direction + spoken narration
3) Closing CTA.
Keep lines short so they map cleanly to video captions.
""".trimIndent()
        return GeminiClient.askWithAgentPrompt(
            context, sys, "Create a ${durationSec}s video script on: $clean",
            keepContext = false, maxTokens = 850, task = AiTaskType.GENERAL_CHAT
        )
    }

    private fun buildOfflineScriptTemplate(topic: String, durationSec: Int): String = """
Video Script (${durationSec}s): $topic
1) Hook (0-4s): Have you noticed how fast $topic is changing everything right now?
2) Scene 1 (4-12s): Show close-up visual of $topic in action. Explain the main benefit simply.
3) Scene 2 (12-22s): Highlight 2 key takeaways with bold on-screen text.
4) Outro (22-${durationSec}s): Save this reel and try $topic today.
""".trimIndent()

    /** Generates valid SRT & WebVTT (.srt) timed captions file from narration or script text. */
    fun buildSrtFromText(rawText: String, secondsPerCue: Int = 4): String {
        val sentences = rawText
            .replace("\r\n", "\n")
            .split(Regex("(?<=[.!?\\n])\\s+"))
            .map { it.replace(Regex("^\\d+[).]\\s*"), "").trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(rawText.trim().ifEmpty { "Nova Video Caption" }) }

        val sb = StringBuilder()
        var startSec = 0
        sentences.forEachIndexed { idx, line ->
            val dur = (line.split(Regex("\\s+")).size / 3).coerceIn(2, secondsPerCue.coerceIn(2, 8))
            val endSec = startSec + dur
            sb.append(idx + 1).append('\n')
            sb.append(formatSrtTime(startSec)).append(" --> ").append(formatSrtTime(endSec)).append('\n')
            sb.append(line.take(90)).append("\n\n")
            startSec = endSec
        }
        return sb.toString().trim() + "\n"
    }

    fun buildVttFromSrt(srt: String): String =
        "WEBVTT\n\n" + srt.replace(Regex("(\\d{2}:\\d{2}:\\d{2}),(\\d{3})"), "$1.$2")

    private fun formatSrtTime(totalSec: Int): String {
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return String.format(Locale.US, "%02d:%02d:%02d,000", h, m, s)
    }

    fun saveSubtitlesFile(context: Context, title: String, scriptOrText: String, vtt: Boolean = false): File {
        val srt = buildSrtFromText(scriptOrText)
        val outText = if (vtt) buildVttFromSrt(srt) else srt
        val ext = if (vtt) "vtt" else "srt"
        val slug = title.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "captions" }.take(24)
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(videosDir(context), "${slug}_${ts}.$ext")
        file.writeText(outText, Charsets.UTF_8)
        return file
    }

    /**
     * Real on-device Short-Form Video Assembler:
     * Encodes 1 or more images (or storyboard gradient cards) + caption lines into a real H.264 MP4
     * using Android MediaCodec Surface input + MediaMuxer.
     */
    fun createShortReelMp4(
        context: Context,
        title: String,
        imageFiles: List<File>,
        captionLines: List<String>,
        secondsPerSlide: Int = 3
    ): VideoOutcome {
        val width = 720
        val height = 1280
        val fps = 15
        val bitRate = 2_400_000
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(videosDir(context), "nova_reel_${ts}.mp4")

        val bitmaps = imageFiles.filter { it.exists() }.mapNotNull { f ->
            runCatching {
                val raw = BitmapFactory.decodeFile(f.absolutePath) ?: return@runCatching null
                scaleCenterCrop(raw, width, height).also { raw.recycle() }
            }.getOrNull()
        }

        val slidesCount = maxOf(bitmaps.size, captionLines.size.coerceAtLeast(1)).coerceIn(1, 8)
        val totalFramesPerSlide = (secondsPerSlide.coerceIn(2, 6) * fps)

        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var inputSurface: android.view.Surface? = null
        var muxerStarted = false

        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = codec.createInputSurface()
            codec.start()

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            val bufferInfo = MediaCodec.BufferInfo()

            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 42f
                textAlign = Paint.Align.CENTER
            }
            val captionBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(175, 18, 22, 19)
            }
            val captionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 32f
                textAlign = Paint.Align.CENTER
            }
            val bgPaint = Paint()

            fun drainEncoder(endOfStream: Boolean) {
                if (endOfStream) codec.signalEndOfInputStream()
                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (!endOfStream) break
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    } else if (outIdx >= 0) {
                        val encoded = codec.getOutputBuffer(outIdx) ?: continue
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            bufferInfo.size = 0
                        }
                        if (bufferInfo.size > 0 && muxerStarted) {
                            encoded.position(bufferInfo.offset)
                            encoded.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, encoded, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }

            var frameIndex = 0L
            for (s in 0 until slidesCount) {
                if (AiRouter.isCancelled()) break
                val bmp = if (bitmaps.isNotEmpty()) bitmaps[s % bitmaps.size] else null
                val cap = captionLines.getOrElse(s) { title }.trim().take(90)

                for (f in 0 until totalFramesPerSlide) {
                    val canvas: Canvas = if (Build.VERSION.SDK_INT >= 23) {
                        inputSurface.lockHardwareCanvas()
                    } else {
                        inputSurface.lockCanvas(null)
                    }
                    try {
                        if (bmp != null) {
                            canvas.drawBitmap(bmp, 0f, 0f, null)
                        } else {
                            bgPaint.color = Color.rgb(32 + (s * 12) % 40, 48 + (s * 10) % 40, 39)
                            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
                            canvas.drawText(title.take(26), width * 0.5f, height * 0.42f, titlePaint)
                        }
                        if (cap.isNotEmpty()) {
                            val boxTop = height * 0.78f
                            canvas.drawRoundRect(48f, boxTop, width - 48f, boxTop + 130f, 24f, 24f, captionBgPaint)
                            canvas.drawText(cap.take(36), width * 0.5f, boxTop + 58f, captionPaint)
                            if (cap.length > 36) {
                                canvas.drawText(cap.drop(36).take(36), width * 0.5f, boxTop + 102f, captionPaint)
                            }
                        }
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas)
                    }
                    drainEncoder(false)
                    frameIndex++
                }
            }
            drainEncoder(true)
            return VideoOutcome(true, outFile, "Short reel MP4 created (${outFile.name}, ${outFile.length() / 1024} KB).")
        } catch (e: Exception) {
            runCatching { outFile.delete() }
            return VideoOutcome(false, null, "Short reel encoder unavailable on this device: ${e.message?.take(120)}")
        } finally {
            bitmaps.forEach { it.recycle() }
            runCatching { codec?.stop(); codec?.release() }
            runCatching { inputSurface?.release() }
            runCatching { if (muxerStarted) muxer?.stop(); muxer?.release() }
        }
    }

    private fun scaleCenterCrop(src: Bitmap, targetW: Int, targetH: Int): Bitmap {
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = maxOf(targetW.toFloat() / src.width, targetH.toFloat() / src.height)
        val sw = src.width * scale
        val sh = src.height * scale
        val left = (targetW - sw) * 0.5f
        val top = (targetH - sh) * 0.5f
        val dst = Rect(left.toInt(), top.toInt(), (left + sw).toInt(), (top + sh).toInt())
        canvas.drawBitmap(src, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /**
     * Cloud Text-to-Video / Image-to-Video integration:
     * Uses Custom Video API (Runway/Replicate/Fal compatible) if configured, or Gemini Veo endpoint.
     * Honestly reports missing credentials or API permissions rather than faking results.
     */
    fun requestCloudVideoGeneration(context: Context, prompt: String, imageFile: File? = null): VideoOutcome {
        val clean = HinglishConverter.toHinglish(prompt).trim()
        if (clean.isBlank()) return VideoOutcome(false, null, "Video prompt khali hai.")
        if (!PhoneInfoHelper.isOnline(context)) return VideoOutcome(false, null, "Internet band hai.")

        val customUrl = Prefs.videoApiUrl(context)
        val customKey = Prefs.videoApiKey(context)
        if (customUrl.isNotEmpty() && customKey.isNotEmpty()) {
            return callCustomVideoEndpoint(context, customUrl, customKey, clean, imageFile)
        }

        val gemKey = Prefs.geminiKey(context)
        if (gemKey.isNotEmpty()) {
            return callGeminiVeo(context, gemKey, clean, imageFile)
        }

        return VideoOutcome(
            false,
            null,
            "Cloud Text-to-Video / Image-to-Video ke liye Video Studio me Custom Video API (Runway/Replicate/Fal URL + Key) ya Veo-enabled Gemini API key configure karo. Local Script, SRT/VTT Captions aur Short Reel MP4 tools abhi ready hain!"
        )
    }

    private fun callCustomVideoEndpoint(context: Context, urlStr: String, key: String, prompt: String, imageFile: File?): VideoOutcome {
        return try {
            val body = JSONObject().put("prompt", prompt)
            if (imageFile != null && imageFile.exists()) {
                val b64 = Base64.encodeToString(imageFile.readBytes(), Base64.NO_WRAP)
                body.put("image_base64", "data:image/png;base64,$b64")
            }
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 60000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $key")
                setRequestProperty("Content-Type", "application/json")
            }
            AiRouter.registerActiveConnection(conn)
            val code: Int
            val respText: String
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                respText = stream?.bufferedReader()?.use { it.readText() } ?: ""
            } finally {
                AiRouter.clearActiveConnection(conn)
                conn.disconnect()
            }
            if (code !in 200..299) {
                return VideoOutcome(false, null, "Video API error (HTTP $code): ${respText.take(160)}")
            }
            val json = runCatching { JSONObject(respText) }.getOrNull()
            val directUrl = json?.optString("video_url").orEmpty()
                .ifEmpty { json?.optString("url").orEmpty() }
                .ifEmpty { json?.optJSONObject("output")?.optString("url").orEmpty() }
            if (directUrl.startsWith("http")) {
                val dl = downloadVideoFile(context, directUrl)
                return if (dl != null) VideoOutcome(true, dl, "Cloud video downloaded: ${dl.name}")
                else VideoOutcome(false, null, "Cloud video URL mila ($directUrl) par download fail hua.")
            }
            val jobId = json?.optString("id").orEmpty().ifEmpty { json?.optString("status").orEmpty() }
            VideoOutcome(false, null, "Video API job accepted (${jobId.ifEmpty { "async" }}), instant video file nahi mila. Provider dashboard check karo.")
        } catch (e: Exception) {
            VideoOutcome(false, null, "Video endpoint error: ${e.message?.take(140)}")
        }
    }

    private fun callGeminiVeo(context: Context, key: String, prompt: String, imageFile: File?): VideoOutcome {
        return try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/veo-2.0-generate-001:predictLongRunning"
            val instance = JSONObject().put("prompt", prompt)
            if (imageFile != null && imageFile.exists()) {
                val b64 = Base64.encodeToString(imageFile.readBytes(), Base64.NO_WRAP)
                instance.put("image", JSONObject().put("bytesBase64Encoded", b64).put("mimeType", "image/png"))
            }
            val body = JSONObject().put("instances", JSONArray().put(instance))
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 45000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", key)
            }
            AiRouter.registerActiveConnection(conn)
            val code: Int
            val respText: String
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                respText = stream?.bufferedReader()?.use { it.readText() } ?: ""
            } finally {
                AiRouter.clearActiveConnection(conn)
                conn.disconnect()
            }
            if (code !in 200..299) {
                return VideoOutcome(
                    false,
                    null,
                    "Veo cloud video generation is key/billing gated (HTTP $code): ${respText.take(150)}. Script, Captions (.srt/.vtt) & Short Reel MP4 remain available."
                )
            }
            val opName = JSONObject(respText).optString("name", "")
            VideoOutcome(
                false,
                null,
                "Veo operation started ($opName). Long-running Veo polling requires Google Cloud Storage/Vertex access; use Script + Reel MP4 builder for instant local output."
            )
        } catch (e: Exception) {
            VideoOutcome(false, null, "Veo video API unavailable: ${e.message?.take(120)}")
        }
    }

    private fun downloadVideoFile(context: Context, urlStr: String): File? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 60000
            }
            if (conn.responseCode !in 200..299) return null
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val out = File(videosDir(context), "nova_cloud_${ts}.mp4")
            conn.inputStream.use { inp -> FileOutputStream(out).use { fos -> inp.copyTo(fos) } }
            conn.disconnect()
            out
        } catch (_: Exception) {
            null
        }
    }

    fun shareVideoOrSubtitle(context: Context, file: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = when (file.extension.lowercase(Locale.ROOT)) {
            "mp4" -> "video/mp4"
            "vtt" -> "text/vtt"
            else -> "text/plain"
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "Share ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}
