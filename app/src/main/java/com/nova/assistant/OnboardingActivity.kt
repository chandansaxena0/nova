package com.nova.assistant

import android.content.Intent
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * Multi-step Editorial Onboarding matching Stitch `02_onboarding`:
 *   Step 0 -> Meet Nova
 *   Step 1 -> Offline Wake-Word & 12-Agent Privacy
 *   Step 2 -> Optional Profile Name & Permissions Check
 */
class OnboardingActivity : AppCompatActivity() {

    private var step = 0

    private lateinit var stepDot1: View
    private lateinit var stepDot2: View
    private lateinit var stepDot3: View
    private lateinit var contentGroup: LinearLayout
    private lateinit var headline: TextView
    private lateinit var body: TextView
    private lateinit var nameWrap: LinearLayout
    private lateinit var nameInput: EditText
    private lateinit var ctaLabel: TextView
    private lateinit var btnContinue: LinearLayout
    private lateinit var btnSkip: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.applyThemeMode(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)

        stepDot1 = findViewById(R.id.stepDot1)
        stepDot2 = findViewById(R.id.stepDot2)
        stepDot3 = findViewById(R.id.stepDot3)
        contentGroup = findViewById(R.id.onboardingContentGroup)
        headline = findViewById(R.id.onboardingHeadline)
        body = findViewById(R.id.onboardingBody)
        nameWrap = findViewById(R.id.onboardingNameWrap)
        nameInput = findViewById(R.id.onboardingNameInput)
        ctaLabel = findViewById(R.id.onboardingCtaLabel)
        btnContinue = findViewById(R.id.btnOnboardingContinue)
        btnSkip = findViewById(R.id.btnOnboardingSkip)

        val saved = Prefs.userName(this)
        if (saved.isNotEmpty()) nameInput.setText(saved)

        EditorialMotion.attachSpringPress(btnContinue)
        EditorialMotion.attachSpringPress(btnSkip)

        btnSkip.setOnClickListener {
            finishOnboarding(openPermissions = false)
        }

        btnContinue.setOnClickListener {
            if (step < 2) {
                step++
                renderStep(animated = true)
            } else {
                finishOnboarding(openPermissions = true)
            }
        }

        renderStep(animated = false)
    }

    private fun renderStep(animated: Boolean) {
        val density = resources.displayMetrics.density
        val activeW = (20f * density).toInt()
        val idleW = (8f * density).toInt()

        listOf(stepDot1, stepDot2, stepDot3).forEachIndexed { i, v ->
            val lp = v.layoutParams
            lp.width = if (i == step) activeW else idleW
            v.layoutParams = lp
            if (i == step) {
                v.setBackgroundResource(R.drawable.bg_segmented_active)
            } else {
                v.setBackgroundColor(ContextCompat.getColor(this, R.color.nova_surface_container))
            }
        }

        val applyText = {
            when (step) {
                0 -> {
                    headline.text = "Meet Nova"
                    body.text = "An editorial assistant built for clarity. Speak naturally, draft with precision, and keep your thoughts organized in one calm space."
                    nameWrap.visibility = View.GONE
                    ctaLabel.text = "Get Started"
                }
                1 -> {
                    headline.text = "100% private wake"
                    body.text = "Say Hey Nova offline. Audio stays on-device via neural ONNX & Vosk verification, with 12 specialist agents for phone, study, travel, TV & files."
                    nameWrap.visibility = View.GONE
                    ctaLabel.text = "Continue"
                }
                else -> {
                    headline.text = "Make Nova yours"
                    body.text = "Add a display name for calm greetings, then review microphone and system access on the next screen."
                    nameWrap.visibility = View.VISIBLE
                    ctaLabel.text = "Enter Workspace"
                }
            }
        }

        if (animated) {
            contentGroup.animate()
                .alpha(0f)
                .translationX(-18f * density)
                .setDuration(140L)
                .withEndAction {
                    applyText()
                    contentGroup.translationX = 18f * density
                    contentGroup.animate()
                        .alpha(1f)
                        .translationX(0f)
                        .setDuration(220L)
                        .start()
                }
                .start()
        } else {
            applyText()
        }
    }

    private fun finishOnboarding(openPermissions: Boolean) {
        val typed = nameInput.text?.toString()?.trim().orEmpty()
        if (typed.isNotEmpty()) {
            Prefs.setUserName(this, typed)
        }
        Prefs.setOnboardingDone(this, true)
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra("open_permissions", openPermissions)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            AuraTapBurstOverlay.install(this).spawnBurstRaw(ev.rawX, ev.rawY)
        }
        return super.dispatchTouchEvent(ev)
    }
}
