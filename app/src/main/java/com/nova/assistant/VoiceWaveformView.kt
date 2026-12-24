package com.nova.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.PowerManager
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Editorial organic waveform view (60fps Choreographer-paced, zero bitmap overhead) supporting:
 * 1) HOME_BAR: 20 slim vertical bars matching Stitch `03_assistant_home` (constantly gliding calmly & reacting to voice)
 * 2) RADIAL_LISTENING: concentric 1px pulse rings + dual-side bars behind center mic matching Stitch `04_voice_listening`
 * 3) MINI_ORB: compact 7-bar wave for floating mini-orb overlay
 */
class VoiceWaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class DisplayMode { HOME_BAR, RADIAL_LISTENING, MINI_ORB }

    var displayMode: DisplayMode = DisplayMode.HOME_BAR
        set(value) {
            field = value
            invalidate()
        }

    var continuousIdleWave: Boolean = true

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    // Proportions calibrated directly to Stitch 03_assistant_home 20-bar wave
    private val homeBars = floatArrayOf(
        0.18f, 0.28f, 0.48f, 0.28f, 0.72f, 0.38f, 0.90f, 0.62f, 1.00f, 0.50f,
        0.82f, 0.42f, 0.62f, 0.30f, 0.50f, 0.22f, 0.40f, 0.20f, 0.30f, 0.18f
    )

    // Symmetric radial flank proportions matching Stitch 04_voice_listening
    private val flankBars = floatArrayOf(0.22f, 0.44f, 0.76f, 0.56f, 0.96f)

    private var activeMode = ListenMode.WAKE_LISTENING
    private var animPhase = 0f
    private var voiceLevel = 0f
    private var runningLoop = false

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!shouldAnimate()) {
                runningLoop = false
                return
            }
            val speed = when (activeMode) {
                ListenMode.COMMAND_LISTENING -> 0.26f
                ListenMode.SPEAKING, ListenMode.PROCESSING -> 0.21f
                else -> 0.08f
            }
            animPhase += speed
            if (animPhase > (PI * 200f).toFloat()) animPhase = 0f
            val targetRms = (NovaState.lastMicRms / 1450f).coerceIn(0f, 1f)
            voiceLevel = voiceLevel * 0.68f + targetRms * 0.32f
            invalidate()
            postDelayed(this, 32L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureLoop()
    }

    fun updateFromState(mode: ListenMode) {
        activeMode = mode
        ensureLoop()
        invalidate()
    }

    private fun ensureLoop() {
        if (shouldAnimate() && isAttachedToWindow && !runningLoop) {
            runningLoop = true
            removeCallbacks(frameRunnable)
            post(frameRunnable)
        } else if (!shouldAnimate()) {
            runningLoop = false
            removeCallbacks(frameRunnable)
            voiceLevel = 0f
        }
    }

    private fun isScreenInteractive(): Boolean =
        runCatching { (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false }
            .getOrDefault(true)

    private fun shouldAnimate(): Boolean {
        if (visibility != VISIBLE || windowVisibility != VISIBLE || !isScreenInteractive()) return false
        return continuousIdleWave ||
            displayMode == DisplayMode.RADIAL_LISTENING ||
            activeMode == ListenMode.COMMAND_LISTENING ||
            activeMode == ListenMode.SPEAKING ||
            activeMode == ListenMode.PROCESSING
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        ensureLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        ensureLoop()
    }

    override fun onDetachedFromWindow() {
        runningLoop = false
        removeCallbacks(frameRunnable)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        when (displayMode) {
            DisplayMode.HOME_BAR -> drawHomeBars(canvas, w, h)
            DisplayMode.RADIAL_LISTENING -> drawRadialListening(canvas, w, h)
            DisplayMode.MINI_ORB -> drawMiniOrb(canvas, w, h)
        }
    }

    private fun drawHomeBars(canvas: Canvas, w: Float, h: Float) {
        val density = resources.displayMetrics.density
        val midY = h * 0.5f
        val maxHalfH = (h * 0.45f).coerceAtLeast(8f * density)

        val primaryColor = ContextCompat.getColor(context, R.color.nova_primary)
        val outlineColor = ContextCompat.getColor(context, R.color.nova_outline_variant)
        val listening = activeMode == ListenMode.COMMAND_LISTENING || activeMode == ListenMode.SPEAKING
        barPaint.strokeWidth = 2.0f * density

        val count = homeBars.size
        val step = w / (count - 1).coerceAtLeast(1)
        for (i in 0 until count) {
            val x = (i * step).coerceIn(2f * density, w - 2f * density)
            val isEdge = i < 2 || i >= count - 6
            val centerDist = abs(i - 8.5f) / 8.5f
            val organic = 0.78f + 0.24f * sin(animPhase + i * 0.52f)
            val rmsBoost = if (listening) (1f + voiceLevel * 0.55f) else 1f
            val env = (homeBars[i] * organic * rmsBoost).coerceIn(0.14f, 1.05f)

            barPaint.color = if (isEdge && !listening) outlineColor else primaryColor
            barPaint.alpha = when {
                isEdge && !listening -> 235
                listening -> (255 - (centerDist * 75f)).toInt().coerceIn(130, 255)
                else -> (240 - (centerDist * 130f)).toInt().coerceIn(95, 240)
            }
            val halfH = maxOf(2f * density, env * maxHalfH)
            canvas.drawLine(x, midY - halfH, x, midY + halfH, barPaint)
        }
    }

    private fun drawRadialListening(canvas: Canvas, w: Float, h: Float) {
        val density = resources.displayMetrics.density
        val cx = w * 0.5f
        val cy = h * 0.5f
        val maxR = (minOf(w, h) * 0.48f).coerceAtLeast(60f * density)

        val primaryColor = ContextCompat.getColor(context, R.color.nova_primary)
        val outlineColor = ContextCompat.getColor(context, R.color.nova_outline_variant)

        val breathe = 0.03f * sin(animPhase * 0.65f) + voiceLevel * 0.05f

        ringPaint.strokeWidth = 1.0f * density
        // Outer concentric editorial ring
        ringPaint.color = outlineColor
        ringPaint.alpha = 180
        canvas.drawCircle(cx, cy, maxR * (0.98f + breathe * 0.5f), ringPaint)

        // Middle ring
        ringPaint.color = primaryColor
        ringPaint.alpha = 52
        canvas.drawCircle(cx, cy, maxR * (0.78f + breathe * 0.8f), ringPaint)

        // Inner ring
        ringPaint.alpha = 96
        canvas.drawCircle(cx, cy, maxR * (0.58f + breathe), ringPaint)

        // Dual flank organic bar waveforms left and right of center mic circle
        barPaint.color = primaryColor
        barPaint.strokeWidth = 3.2f * density
        val maxBarHalf = 36f * density
        val centerGap = 48f * density
        val flankSpan = (maxR * 0.84f - centerGap).coerceAtLeast(36f * density)
        val step = flankSpan / flankBars.size

        for (i in flankBars.indices) {
            val offset = (i + 0.5f) * step + centerGap
            val wave = 0.65f + 0.40f * abs(sin(animPhase + i * 0.7f))
            val env = (flankBars[flankBars.size - 1 - i] * wave * (1f + voiceLevel * 0.55f)).coerceIn(0.16f, 1.15f)
            val barHalf = maxOf(5f * density, env * maxBarHalf)
            barPaint.alpha = (90 + (140 * (1f - i / flankBars.size.toFloat()))).toInt().coerceIn(65, 230)

            // Left bar & mirrored right bar
            canvas.drawLine(cx - offset, cy - barHalf, cx - offset, cy + barHalf, barPaint)
            canvas.drawLine(cx + offset, cy - barHalf, cx + offset, cy + barHalf, barPaint)
        }
    }

    private fun drawMiniOrb(canvas: Canvas, w: Float, h: Float) {
        val density = resources.displayMetrics.density
        val midY = h * 0.5f
        val maxHalfH = h * 0.36f
        val primaryColor = ContextCompat.getColor(context, R.color.nova_primary)
        barPaint.color = primaryColor
        barPaint.alpha = 235
        barPaint.strokeWidth = 2.0f * density
        val count = 7
        val span = w * 0.58f
        val startX = (w - span) * 0.5f
        val step = span / (count - 1)
        for (i in 0 until count) {
            val bell = 1f - abs(i - 3f) / 3.8f
            val wave = 0.65f + 0.35f * abs(sin(animPhase + i * 0.8f))
            val halfH = maxOf(2f * density, bell * wave * maxHalfH)
            val x = startX + i * step
            canvas.drawLine(x, midY - halfH, x, midY + halfH, barPaint)
        }
    }
}
