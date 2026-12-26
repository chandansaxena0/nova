package com.nova.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.PowerManager
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Nova v26.0 Aura OS — Liquid Plasma 3D Morphing Centerpiece Orb (120Hz).
 * Features:
 *  - Breathing Indigo/Cyan ambient halo
 *  - Dual expanding sonar pulse rings
 *  - Rotating conic shimmer ring (Indigo -> Cyan -> Rose -> Indigo)
 *  - Multi-harmonic organic morphing liquid plasma core with specular glass sheen
 *  - Real-time voice RMS reactivity + ListenMode state awareness
 */
class AuraPlasmaOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var activeMode: ListenMode = ListenMode.WAKE_LISTENING
    private var voiceLevel: Float = 0f
    private var smoothLevel: Float = 0f
    private var activeListening: Boolean = false

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sonarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val shimmerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val corePath = Path()
    private val sweepMatrix = Matrix()
    private var sweepShader: SweepGradient? = null

    private val shimmerColors = intArrayOf(
        0xFF6366F1.toInt(),
        0xFF06B6D4.toInt(),
        0xFFF43F5E.toInt(),
        0xFF818CF8.toInt(),
        0xFF22D3EE.toInt(),
        0xFF6366F1.toInt()
    )

    fun setMode(mode: ListenMode) {
        activeMode = mode
        activeListening = (mode == ListenMode.COMMAND_LISTENING || mode == ListenMode.SPEAKING || mode == ListenMode.PROCESSING)
        postInvalidateOnAnimation()
    }

    fun setVoiceLevel(level: Float) {
        voiceLevel = level.coerceIn(0f, 1f)
    }

    fun setListeningActive(active: Boolean) {
        activeListening = active
        postInvalidateOnAnimation()
    }

    private fun isScreenInteractive(): Boolean =
        runCatching { (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false }
            .getOrDefault(true)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            sweepShader = SweepGradient(w / 2f, h / 2f, shimmerColors, null)
            shimmerRingPaint.shader = sweepShader
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (visibility != VISIBLE || windowVisibility != VISIBLE || !isScreenInteractive()) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = SystemClock.uptimeMillis()
        val density = resources.displayMetrics.density
        val cx = w / 2f
        val cy = h / 2f
        val minDim = minOf(w, h)

        // Smooth voice amplitude
        smoothLevel += (voiceLevel - smoothLevel) * 0.18f
        val energy = if (activeListening) (0.35f + smoothLevel * 0.65f) else (0.10f + smoothLevel * 0.35f)
        val tSec = now / 1000f

        val baseRadius = minDim * 0.31f * (1f + 0.045f * sin(tSec * 2.2f) + energy * 0.09f)

        // 1. Ambient breathing halo
        val haloRadius = minDim * (0.48f + 0.02f * sin(tSec * 1.8f))
        val haloAlpha = (72 + (energy * 75).toInt()).coerceIn(50, 160)
        haloPaint.shader = RadialGradient(
            cx, cy, haloRadius,
            intArrayOf(
                Color.argb(haloAlpha, 99, 102, 241),
                Color.argb((haloAlpha * 0.55f).toInt(), 6, 182, 212),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.25f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, haloRadius, haloPaint)

        // 2. Dual expanding sonar pulse rings
        val sonarCycle = if (activeListening) 1600f else 2800f
        for (k in 0..1) {
            val phase = ((now + k * (sonarCycle / 2f)) % sonarCycle) / sonarCycle
            val sonarR = baseRadius + (minDim * 0.17f) * phase
            val sonarAlpha = ((1f - phase) * (if (activeListening) 130f else 75f)).toInt().coerceIn(0, 255)
            sonarPaint.color = if (k == 0) {
                Color.argb(sonarAlpha, 99, 102, 241)
            } else {
                Color.argb(sonarAlpha, 6, 182, 212)
            }
            sonarPaint.strokeWidth = (1.6f * (1f - phase * 0.4f)) * density
            canvas.drawCircle(cx, cy, sonarR, sonarPaint)
        }

        // 3. Rotating conic shimmer ring
        val sweep = sweepShader ?: SweepGradient(cx, cy, shimmerColors, null).also {
            sweepShader = it
            shimmerRingPaint.shader = it
        }
        val rotSpeed = if (activeListening) 140f else 55f
        sweepMatrix.setRotate((tSec * rotSpeed) % 360f, cx, cy)
        sweep.setLocalMatrix(sweepMatrix)
        shimmerRingPaint.strokeWidth = (2.8f + energy * 1.6f) * density
        shimmerRingPaint.alpha = (185 + (energy * 70).toInt()).coerceIn(160, 255)
        canvas.drawCircle(cx, cy, baseRadius + 6f * density, shimmerRingPaint)

        // 4. Organic multi-harmonic liquid plasma core blob
        corePath.reset()
        val points = 48
        val wobble = baseRadius * (0.045f + energy * 0.085f)
        for (i in 0..points) {
            val theta = (i.toFloat() / points) * (2f * PI.toFloat())
            val wave1 = sin(theta * 3f + tSec * 2.4f)
            val wave2 = cos(theta * 5f - tSec * 1.9f) * 0.55f
            val wave3 = sin(theta * 2f + tSec * 3.1f) * 0.45f
            val r = baseRadius + wobble * (wave1 + wave2 + wave3) * 0.45f
            val px = cx + cos(theta) * r
            val py = cy + sin(theta) * r
            if (i == 0) corePath.moveTo(px, py) else corePath.lineTo(px, py)
        }
        corePath.close()

        val coreCenterX = cx - baseRadius * 0.24f + sin(tSec * 1.3f) * baseRadius * 0.12f
        val coreCenterY = cy - baseRadius * 0.24f + cos(tSec * 1.1f) * baseRadius * 0.12f
        val coreColors = when (activeMode) {
            ListenMode.SPEAKING -> intArrayOf(0xFF22D3EE.toInt(), 0xFF6366F1.toInt(), 0xFF312E81.toInt())
            ListenMode.PROCESSING -> intArrayOf(0xFFF43F5E.toInt(), 0xFF6366F1.toInt(), 0xFF1E1B4B.toInt())
            ListenMode.COMMAND_LISTENING -> intArrayOf(0xFF67E8F9.toInt(), 0xFF4F46E5.toInt(), 0xFF1E1B4B.toInt())
            else -> intArrayOf(0xFF818CF8.toInt(), 0xFF4F46E5.toInt(), 0xFF172554.toInt())
        }
        corePaint.shader = RadialGradient(
            coreCenterX, coreCenterY, baseRadius * 1.45f,
            coreColors,
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(corePath, corePaint)

        // 5. Specular liquid glass sheen highlight (top-left)
        val sheenX = cx - baseRadius * 0.30f
        val sheenY = cy - baseRadius * 0.32f
        val sheenR = baseRadius * 0.46f
        sheenPaint.shader = RadialGradient(
            sheenX, sheenY, sheenR,
            intArrayOf(Color.argb(140, 255, 255, 255), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(sheenX, sheenY, sheenR, sheenPaint)

        postInvalidateOnAnimation()
    }
}
