package com.nova.assistant

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.MotionEvent
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread

/**
 * AI Image Generation Studio Activity:
 * Supports Text-to-Image, Presets (Realistic, Logo, Thumbnail, Poster, Banner),
 * Variations, AI Image Editing, Local Enhancement, Background Removal, Gallery Save,
 * Share, and Direct Website Upload handoff to WebAgentActivity.
 */
class ImageStudioActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PROMPT = "extra_prompt"
        const val EXTRA_AUTO_GENERATE = "extra_auto_generate"
        const val EXTRA_TARGET_SITE_URL = "extra_target_site_url"
    }

    private lateinit var statusText: TextView
    private lateinit var promptInput: EditText
    private lateinit var presetRow: LinearLayout
    private lateinit var historyStrip: LinearLayout
    private lateinit var previewView: ImageView
    private lateinit var previewPlaceholder: TextView
    private lateinit var btnVariations: TextView
    private lateinit var btnGenerate: TextView
    private lateinit var hfKeyInput: EditText

    private val mainHandler = Handler(Looper.getMainLooper())
    private var selectedPreset = ImageStudioManager.StudioPreset.REALISTIC
    private var variationCount = 1
    private var activeFile: File? = null
    private var editBaseFile: File? = null
    private var targetSiteUrl: String = ""

    private val pickImageLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) loadPickedImage(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.applyThemeMode(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_image_studio)

        statusText = findViewById(R.id.imgStudioStatus)
        promptInput = findViewById(R.id.imgPromptInput)
        presetRow = findViewById(R.id.imgPresetRow)
        historyStrip = findViewById(R.id.imgHistoryStrip)
        previewView = findViewById(R.id.imgPreviewView)
        previewPlaceholder = findViewById(R.id.imgPreviewPlaceholder)
        btnVariations = findViewById(R.id.btnImgVariationsToggle)
        btnGenerate = findViewById(R.id.btnImgGenerate)
        hfKeyInput = findViewById(R.id.imgHfKeyInput)

        hfKeyInput.setText(Prefs.huggingFaceKey(this))
        renderPresetChips()
        refreshHistoryStrip()

        ImageStudioManager.lastGeneratedFile?.takeIf { it.exists() }?.let { showFileInPreview(it) }

        findViewById<View>(R.id.btnImgBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnImgPickLocal).setOnClickListener {
            pickImageLauncher.launch(arrayOf("image/*"))
        }
        btnVariations.setOnClickListener {
            variationCount = (variationCount % 3) + 1
            btnVariations.text = "Variations: $variationCount"
        }
        btnGenerate.setOnClickListener { triggerGeneration() }
        findViewById<View>(R.id.btnImgEnhance).setOnClickListener { runLocalEnhance() }
        findViewById<View>(R.id.btnImgRemoveBg).setOnClickListener { runLocalRemoveBg() }
        findViewById<View>(R.id.btnImgSave).setOnClickListener {
            val f = activeFile ?: return@setOnClickListener toastNeedImage()
            thread {
                val msg = ImageStudioManager.exportToGallery(this, f)
                mainHandler.post { statusText.text = msg; Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
            }
        }
        findViewById<View>(R.id.btnImgShare).setOnClickListener {
            val f = activeFile ?: return@setOnClickListener toastNeedImage()
            ImageStudioManager.shareImage(this, f)
        }
        findViewById<View>(R.id.btnImgUploadToSite).setOnClickListener { launchWebUpload() }
        findViewById<View>(R.id.btnImgSaveHfKey).setOnClickListener {
            Prefs.setHuggingFaceKey(this, hfKeyInput.text?.toString().orEmpty())
            Toast.makeText(this, "HuggingFace key saved securely.", Toast.LENGTH_SHORT).show()
        }

        targetSiteUrl = intent.getStringExtra(EXTRA_TARGET_SITE_URL).orEmpty()
        val extraPrompt = intent.getStringExtra(EXTRA_PROMPT).orEmpty()
        if (extraPrompt.isNotBlank()) {
            promptInput.setText(extraPrompt)
            if (intent.getBooleanExtra(EXTRA_AUTO_GENERATE, false)) {
                triggerGeneration()
            }
        }
    }

    private fun renderPresetChips() {
        presetRow.removeAllViews()
        val d = resources.displayMetrics.density
        ImageStudioManager.StudioPreset.values().forEach { preset ->
            val active = preset == selectedPreset
            val tv = TextView(this).apply {
                text = preset.label
                textSize = 12f
                setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
                setBackgroundResource(if (active) R.drawable.bg_segmented_active else R.drawable.bg_pill_input_composer)
                setTextColor(ContextCompat.getColor(this@ImageStudioActivity, if (active) R.color.nova_on_primary else R.color.nova_on_surface))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = (6 * d).toInt()
                }
                isClickable = true
                setOnClickListener {
                    selectedPreset = preset
                    renderPresetChips()
                }
            }
            presetRow.addView(tv)
        }
    }

    private fun triggerGeneration() {
        val prompt = promptInput.text?.toString()?.trim().orEmpty()
        if (prompt.isBlank()) {
            Toast.makeText(this, "Enter an image description first.", Toast.LENGTH_SHORT).show()
            return
        }
        AiRouter.resetCancellation()
        btnGenerate.isEnabled = false
        btnGenerate.text = "Generating..."
        statusText.text = "Generating ${selectedPreset.label} ($variationCount variation)..."

        thread {
            val outcome = ImageStudioManager.generateImages(
                context = this,
                rawPrompt = prompt,
                preset = selectedPreset,
                variations = variationCount,
                sourceImageForEdit = editBaseFile
            )
            mainHandler.post {
                btnGenerate.isEnabled = true
                btnGenerate.text = "Generate Image"
                statusText.text = outcome.message
                if (outcome.ok && outcome.images.isNotEmpty()) {
                    showFileInPreview(outcome.images.first().file)
                    refreshHistoryStrip()
                    if (targetSiteUrl.isNotBlank()) {
                        AlertDialog.Builder(this)
                            .setTitle("Image Ready")
                            .setMessage("Generated ${outcome.images.first().file.name}. Open website now to upload and preview?")
                            .setPositiveButton("Open Website") { _, _ -> launchWebUpload() }
                            .setNegativeButton("Stay in Studio", null)
                            .show()
                    }
                } else {
                    Toast.makeText(this, outcome.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun runLocalEnhance() {
        val f = activeFile ?: return toastNeedImage()
        statusText.text = "Enhancing image locally..."
        thread {
            val res = ImageStudioManager.enhanceImageFile(this, f)
            mainHandler.post {
                if (res != null) {
                    showFileInPreview(res)
                    refreshHistoryStrip()
                    statusText.text = "Enhanced image saved: ${res.name}"
                } else {
                    statusText.text = "Could not decode image for enhancement."
                }
            }
        }
    }

    private fun runLocalRemoveBg() {
        val f = activeFile ?: return toastNeedImage()
        statusText.text = "Removing uniform border background..."
        thread {
            val res = ImageStudioManager.removeBackgroundFile(this, f)
            mainHandler.post {
                if (res != null) {
                    showFileInPreview(res)
                    refreshHistoryStrip()
                    statusText.text = "Transparent PNG ready: ${res.name}"
                } else {
                    statusText.text = "Background removal failed for this image."
                }
            }
        }
    }

    private fun loadPickedImage(uri: Uri) {
        thread {
            runCatching {
                val out = File(ImageStudioManager.imagesDir(this), "picked_${System.currentTimeMillis()}.png")
                contentResolver.openInputStream(uri)?.use { inp -> FileOutputStream(out).use { fos -> inp.copyTo(fos) } }
                mainHandler.post {
                    editBaseFile = out
                    showFileInPreview(out)
                    refreshHistoryStrip()
                    statusText.text = "Loaded image for editing / BG removal / variations"
                }
            }
        }
    }

    private fun showFileInPreview(file: File) {
        activeFile = file
        val bmp = BitmapFactory.decodeFile(file.absolutePath)
        if (bmp != null) {
            previewView.setImageBitmap(bmp)
            previewPlaceholder.visibility = View.GONE
        }
    }

    private fun refreshHistoryStrip() {
        historyStrip.removeAllViews()
        val d = resources.displayMetrics.density
        val sz = (58 * d).toInt()
        ImageStudioManager.listSavedImages(this).take(12).forEach { f ->
            val thumb = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (8 * d).toInt() }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundResource(R.drawable.bg_bubble_nova)
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                setImageBitmap(BitmapFactory.decodeFile(f.absolutePath, opts))
                setOnClickListener {
                    editBaseFile = f
                    showFileInPreview(f)
                    statusText.text = "Selected ${f.name}"
                }
            }
            historyStrip.addView(thumb)
        }
    }

    private fun launchWebUpload() {
        val f = activeFile ?: return toastNeedImage()
        if (targetSiteUrl.isNotBlank()) {
            openWebAgentWithImage(targetSiteUrl, f)
            return
        }
        val input = EditText(this).apply {
            hint = "https://your-website.com/upload"
        }
        AlertDialog.Builder(this)
            .setTitle("Target Website URL")
            .setMessage("Web Agent will open this website, help attach ${f.name}, and ask confirmation before publishing.")
            .setView(input)
            .setPositiveButton("Open Web Agent") { _, _ ->
                val url = input.text?.toString()?.trim().orEmpty()
                openWebAgentWithImage(url, f)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openWebAgentWithImage(url: String, file: File) {
        val i = Intent(this, WebAgentActivity::class.java).apply {
            putExtra(WebAgentActivity.EXTRA_URL, url)
            putExtra(WebAgentActivity.EXTRA_UPLOAD_FILE, file.absolutePath)
            if (url.isNotBlank()) {
                putExtra(WebAgentActivity.EXTRA_GOAL, "Attach the queued image file and prepare upload preview; ask before publishing.")
            }
        }
        startActivity(i)
    }

    private fun toastNeedImage() {
        Toast.makeText(this, "Generate or load an image first.", Toast.LENGTH_SHORT).show()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            AuraTapBurstOverlay.install(this).spawnBurstRaw(ev.rawX, ev.rawY)
        }
        return super.dispatchTouchEvent(ev)
    }
}
