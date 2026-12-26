package com.nova.assistant

import android.os.Bundle
import android.view.MotionEvent
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import kotlin.concurrent.thread

/**
 * AI Video Studio Activity:
 * - AI Video Script Writer
 * - SRT & WebVTT Subtitle / Caption Export
 * - Short-Form Reel MP4 Builder (using Image Studio assets + captions via MediaCodec/MediaMuxer)
 * - Cloud Text-to-Video / Image-to-Video trigger (Gemini Veo / Custom Video API)
 */
class VideoStudioActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TOPIC = "extra_topic"
    }

    private lateinit var statusText: TextView
    private lateinit var topicInput: EditText
    private lateinit var scriptOutput: EditText
    private lateinit var apiUrlInput: EditText
    private lateinit var apiKeyInput: EditText
    private lateinit var savedFilesText: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastOutputFile: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.applyThemeMode(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_video_studio)

        statusText = findViewById(R.id.vidStudioStatus)
        topicInput = findViewById(R.id.vidTopicInput)
        scriptOutput = findViewById(R.id.vidScriptOutput)
        apiUrlInput = findViewById(R.id.vidApiUrlInput)
        apiKeyInput = findViewById(R.id.vidApiKeyInput)
        savedFilesText = findViewById(R.id.vidSavedFilesText)

        apiUrlInput.setText(Prefs.videoApiUrl(this))
        apiKeyInput.setText(Prefs.videoApiKey(this))
        refreshSavedFilesList()

        findViewById<View>(R.id.btnVidBack).setOnClickListener { finish() }

        findViewById<View>(R.id.btnVidScript).setOnClickListener {
            val topic = topicInput.text?.toString()?.trim().orEmpty()
            if (topic.isBlank()) {
                Toast.makeText(this, "Enter a video topic first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            statusText.text = "Writing video script..."
            thread {
                val script = VideoStudioManager.generateVideoScript(this, topic, 30)
                mainHandler.post {
                    scriptOutput.setText(script)
                    statusText.text = "Script ready — export SRT/VTT or Build Reel MP4"
                }
            }
        }

        findViewById<View>(R.id.btnVidBuildReel).setOnClickListener {
            val title = topicInput.text?.toString()?.trim().orEmpty().ifEmpty { "Nova Short Reel" }
            val lines = scriptOutput.text?.toString()?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
                .ifEmpty { listOf(title) }
            val images = ImageStudioManager.listSavedImages(this).take(4)
            statusText.text = "Encoding short-form MP4 reel..."
            thread {
                val res = VideoStudioManager.createShortReelMp4(this, title, images, lines, secondsPerSlide = 3)
                mainHandler.post {
                    statusText.text = res.message
                    if (res.file != null) lastOutputFile = res.file
                    refreshSavedFilesList()
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                }
            }
        }

        findViewById<View>(R.id.btnVidCloudGen).setOnClickListener {
            val prompt = topicInput.text?.toString()?.trim().orEmpty()
            statusText.text = "Submitting cloud video generation request..."
            thread {
                val res = VideoStudioManager.requestCloudVideoGeneration(this, prompt, ImageStudioManager.lastGeneratedFile)
                mainHandler.post {
                    statusText.text = res.message
                    if (res.file != null) lastOutputFile = res.file
                    refreshSavedFilesList()
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                }
            }
        }

        findViewById<View>(R.id.btnVidExportSrt).setOnClickListener { exportCaptions(vtt = false) }
        findViewById<View>(R.id.btnVidExportVtt).setOnClickListener { exportCaptions(vtt = true) }

        findViewById<View>(R.id.btnVidShareLast).setOnClickListener {
            val f = lastOutputFile ?: VideoStudioManager.listSavedVideos(this).firstOrNull()
            if (f == null) {
                Toast.makeText(this, "Create a reel MP4 or export SRT/VTT subtitles first.", Toast.LENGTH_SHORT).show()
            } else {
                VideoStudioManager.shareVideoOrSubtitle(this, f)
            }
        }

        findViewById<View>(R.id.btnVidSaveConfig).setOnClickListener {
            Prefs.setVideoApi(
                this,
                apiUrlInput.text?.toString().orEmpty(),
                apiKeyInput.text?.toString().orEmpty()
            )
            Toast.makeText(this, "Video API settings encrypted & saved.", Toast.LENGTH_SHORT).show()
        }

        intent.getStringExtra(EXTRA_TOPIC)?.takeIf { it.isNotBlank() }?.let { t ->
            topicInput.setText(t)
        }
    }

    private fun exportCaptions(vtt: Boolean) {
        val text = scriptOutput.text?.toString()?.trim().orEmpty()
            .ifEmpty { topicInput.text?.toString()?.trim().orEmpty() }
        if (text.isBlank()) {
            Toast.makeText(this, "Write or generate script text first.", Toast.LENGTH_SHORT).show()
            return
        }
        val title = topicInput.text?.toString()?.trim().orEmpty().ifEmpty { "nova_captions" }
        val file = VideoStudioManager.saveSubtitlesFile(this, title, text, vtt = vtt)
        lastOutputFile = file
        statusText.text = "Saved ${file.name}"
        refreshSavedFilesList()
        Toast.makeText(this, "Exported ${file.name}", Toast.LENGTH_SHORT).show()
    }

    private fun refreshSavedFilesList() {
        val files = VideoStudioManager.listSavedVideos(this)
        savedFilesText.text = if (files.isEmpty()) {
            "No exported reels or subtitle files yet."
        } else {
            "Saved Video Studio Outputs (${files.size}):\n" +
                files.take(6).joinToString("\n") { "- ${it.name} (${(it.length() / 1024).coerceAtLeast(1)} KB)" }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            AuraTapBurstOverlay.install(this).spawnBurstRaw(ev.rawX, ev.rawY)
        }
        return super.dispatchTouchEvent(ev)
    }
}
