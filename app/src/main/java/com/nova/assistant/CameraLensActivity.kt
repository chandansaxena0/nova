package com.nova.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import java.io.File
import kotlin.concurrent.thread

/**
 * Transparent, permission-gated Live Camera Lens Vision Activity (Nova v13.0 Ultimate):
 *   - Uses CameraX live viewfinder (rear + front camera toggle, flash toggle) with FileProvider high-res capture.
 *   - Includes seamless System Camera (ACTION_IMAGE_CAPTURE) and Gallery VQA fallbacks.
 *   - Analyzes handwritten notes, math/science problems, documents, and objects with Multimodal Vision AI.
 */
class CameraLensActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PROMPT = "nova_lens_prompt"
        const val EXTRA_USE_FRONT = "nova_lens_use_front"
        private const val DEFAULT_PROMPT =
            "Explain clearly what is visible in this photo. If there is text or a math/study question, read and solve it step by step."
    }

    private lateinit var previewView: PreviewView
    private lateinit var jarvisHud: JarvisHudOverlayView
    private lateinit var statusText: TextView
    private lateinit var modeChip: TextView
    private lateinit var promptInput: TextInputEditText
    private lateinit var btnCapture: MaterialButton

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var boundCamera: Camera? = null
    private var flashEnabled: Boolean = false
    private var useFrontCamera: Boolean = false
    private var captureUri: Uri? = null
    private var lensPrompt: String = DEFAULT_PROMPT

    private val cameraPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCameraXPreview()
            else {
                Toast.makeText(this, "Camera permission required for Nova Camera Lens.", Toast.LENGTH_LONG).show()
                finish()
            }
        }

    private val takePictureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val uri = captureUri
            if (res.resultCode == RESULT_OK && uri != null) {
                analyzeCapturedPhoto(uri)
            }
        }

    private val galleryPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) analyzeCapturedPhoto(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.applyThemeMode(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera_lens)

        previewView = findViewById(R.id.lensPreviewView)
        jarvisHud = findViewById(R.id.lensJarvisHud)
        jarvisHud.setHudStatus("NOVA MARK-L • VISION ACTIVE", isScanning = true)
        statusText = findViewById(R.id.lensStatusText)
        modeChip = findViewById(R.id.lensModeChip)
        promptInput = findViewById(R.id.lensPromptInput)
        btnCapture = findViewById(R.id.lensBtnCapture)

        intent.getStringExtra(EXTRA_PROMPT)?.takeIf { it.isNotBlank() }?.let {
            lensPrompt = it
            if (it != DEFAULT_PROMPT) promptInput.setText(it)
        }
        useFrontCamera = intent.getBooleanExtra(EXTRA_USE_FRONT, false)
        updateModeLabel()

        findViewById<ImageButton>(R.id.lensBtnClose).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.lensBtnFlip).setOnClickListener {
            useFrontCamera = !useFrontCamera
            flashEnabled = false
            updateModeLabel()
            startCameraXPreview()
        }
        findViewById<ImageButton>(R.id.lensBtnFlash).setOnClickListener {
            val cam = boundCamera
            if (cam?.cameraInfo?.hasFlashUnit() == true) {
                flashEnabled = !flashEnabled
                cam.cameraControl.enableTorch(flashEnabled)
                statusText.text = if (flashEnabled) "Flashlight ON" else "Live CameraX viewfinder"
            } else {
                Toast.makeText(this, "Flash unavailable on active lens.", Toast.LENGTH_SHORT).show()
            }
        }
        btnCapture.setOnClickListener { captureViaCameraX() }
        findViewById<MaterialButton>(R.id.lensBtnSystemCam).setOnClickListener { launchSystemCameraFallback() }
        findViewById<MaterialButton>(R.id.lensBtnGallery).setOnClickListener {
            galleryPickerLauncher.launch(arrayOf("image/*"))
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCameraXPreview()
        } else {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun updateModeLabel() {
        modeChip.text = if (useFrontCamera) "FRONT LENS • OCR / VISION" else "REAR LENS • OCR / MATH / VISION"
    }

    private fun startCameraXPreview() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val cap = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                imageCapture = cap

                val selector = if (useFrontCamera && provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }
                provider.unbindAll()
                boundCamera = provider.bindToLifecycle(this, selector, preview, cap)
                statusText.text = "Ready — tap Capture & Analyze"
            } catch (e: Exception) {
                statusText.text = "CameraX preview unavailable (${e.message?.take(36)}). Use System Cam or Gallery."
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun captureViaCameraX() {
        val cap = imageCapture
        if (cap == null) {
            launchSystemCameraFallback()
            return
        }
        val dir = File(cacheDir, "nova_lens").apply { mkdirs() }
        val photoFile = File(dir, "lens_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", photoFile)
        captureUri = uri
        btnCapture.isEnabled = false
        statusText.text = "Capturing high-res frame..."
        jarvisHud.setHudStatus("MARK-L • CAPTURING FRAME", isScanning = true)

        val outOpts = ImageCapture.OutputFileOptions.Builder(photoFile).build()
        cap.takePicture(
            outOpts,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    btnCapture.isEnabled = true
                    analyzeCapturedPhoto(uri)
                }

                override fun onError(exception: ImageCaptureException) {
                    btnCapture.isEnabled = true
                    statusText.text = "Capture retry via System Camera..."
                    launchSystemCameraFallback()
                }
            }
        )
    }

    private fun launchSystemCameraFallback() {
        try {
            val dir = File(cacheDir, "nova_lens").apply { mkdirs() }
            val photoFile = File(dir, "lens_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", photoFile)
            captureUri = uri
            val camIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (useFrontCamera) {
                    putExtra("android.intent.extras.CAMERA_FACING", 1)
                    putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                    putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
                }
            }
            takePictureLauncher.launch(camIntent)
        } catch (e: Exception) {
            Toast.makeText(this, "Camera Lens launch error: ${e.message?.take(80)}", Toast.LENGTH_LONG).show()
        }
    }

    private fun analyzeCapturedPhoto(uri: Uri) {
        val customPrompt = promptInput.text?.toString()?.trim().orEmpty()
        val effectivePrompt = customPrompt.ifEmpty { lensPrompt }
        statusText.text = "Nova Vision analyzing..."
        jarvisHud.setHudStatus("MARK-L • ANALYZING...", isScanning = true)
        Toast.makeText(this, "Nova Vision analyzing photo...", Toast.LENGTH_SHORT).show()
        NovaState.update(
            mode = ListenMode.PROCESSING,
            status = "Analyzing Camera Lens photo...",
            activeAgent = AgentType.VISION.displayName
        )
        thread {
            val summary = FileAssistant.loadAndSummarize(this, uri)
            val finalReply = if (effectivePrompt != DEFAULT_PROMPT && effectivePrompt.isNotBlank()) {
                FileAssistant.answerQuestion(this, effectivePrompt)
            } else {
                summary
            }
            SmartMemory.recordCommand(this, "Camera Lens: ${effectivePrompt.take(40)}", finalReply)
            NovaState.update(
                heard = "Camera Lens",
                reply = finalReply,
                status = finalReply,
                activeAgent = AgentType.VISION.displayName
            )
            NovaAppWidgetProvider.requestUpdate(this)

            runOnUiThread {
                statusText.text = "Analysis complete."
                jarvisHud.setHudStatus("NOVA MARK-L • VISION ACTIVE", isScanning = true)
                if (ListenService.running) {
                    startService(
                        Intent(this, ListenService::class.java)
                            .setAction(ListenService.ACTION_SPEAK_ALERT)
                            .putExtra("message", finalReply.take(500))
                    )
                }
                AlertDialog.Builder(this)
                    .setTitle("Nova Camera Lens")
                    .setMessage(finalReply)
                    .setPositiveButton("Done") { _, _ -> finish() }
                    .setNeutralButton("Ask Follow-up") { d, _ -> d.dismiss() }
                    .setNegativeButton("Open Nova") { _, _ ->
                        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
                        finish()
                    }
                    .show()
            }
        }
    }
}
