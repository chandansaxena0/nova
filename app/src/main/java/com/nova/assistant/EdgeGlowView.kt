package com.nova.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.os.PowerManager
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/**
 * Full-screen non-touchable animated perimeter aura shown when Nova is listening,
 * speaking, or executing an autonomous cross-app task (similar to modern AI overlays).
 * Uses hardware-accelerated multi-pass graduated strokes (no software blur overhead).
 */
class EdgeGlowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var active: Boolean = false
    private var alphaLevel: Float = 0f
    private var lastFrameMs: Long = 0L

    private val rect = RectF()
    private val shaderMatrix = Matrix()
    private var gradient: SweepGradient? = null

    private val colors = intArrayOf(
        0xFF00E5FF.toInt(), // cyan
        0xFF2979FF.toInt(), // electric blue
        0xFF9C27B0.toInt(), // orchid purple
        0xFFFF4081.toInt(), // neon rose
        0xFFFFAB00.toInt(), // warm gold
        0xFF00E676.toInt(), // emerald
        0xFF00E5FF.toInt()  // wrap cleanly to cyan
    )

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Graduated lush neon layers like Siri / Gemini edge aura: (strokeWidthDp, alphaMultiplier)
    private val glowPasses = arrayOf(
        46f to 0.10f,
        30f to 0.18f,
        18f to 0.34f,
        9f to 0.62f,
        3.5f to 1.0f
    )

    fun setGlowActive(enable: Boolean) {
        if (active == enable) {
            if (enable && visibility != VISIBLE) {
                visibility = VISIBLE
                postInvalidateOnAnimation()
            }
            return
        }
        active = enable
        if (enable) {
            if (alphaLevel < 0.14f) alphaLevel = 0.14f
            visibility = VISIBLE
        }
        lastFrameMs = SystemClock.uptimeMillis()
        invalidate()
        postInvalidateOnAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            gradient = SweepGradient(w / 2f, h / 2f, colors, null)
            strokePaint.shader = gradient
        }
    }

    private fun isScreenInteractive(): Boolean =
        runCatching { (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false }
            .getOrDefault(true)

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (active && visibility == VISIBLE && isScreenInteractive()) {
            lastFrameMs = SystemClock.uptimeMillis()
            postInvalidateOnAnimation()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (active && visibility == VISIBLE && isScreenInteractive()) {
            lastFrameMs = SystemClock.uptimeMillis()
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (visibility != VISIBLE || windowVisibility != VISIBLE || !isScreenInteractive()) {
            return
        }
        val now = SystemClock.uptimeMillis()
        val dtSec = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs).coerceIn(8L, 64L)) / 1000f
        lastFrameMs = now

        val target = if (active) 1f else 0f
        if (abs(target - alphaLevel) > 0.01f) {
            val speed = if (active) 5.0f else 3.2f
            alphaLevel = if (active) minOf(1f, alphaLevel + speed * dtSec) else maxOf(0f, alphaLevel - speed * dtSec)
        } else {
            alphaLevel = target
        }

        if (!active && alphaLevel <= 0.01f) {
            alphaLevel = 0f
            visibility = INVISIBLE
            return
        }

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) {
            if (active) postInvalidateOnAnimation()
            return
        }

        val grad = gradient ?: SweepGradient(w / 2f, h / 2f, colors, null).also {
            gradient = it
            strokePaint.shader = it
        }

        val angle = ((now % 3600L) / 3600f) * 360f
        shaderMatrix.setRotate(angle, w / 2f, h / 2f)
        grad.setLocalMatrix(shaderMatrix)

        val pulse = 0.88f + 0.12f * sin((now % 2200L) / 2200.0 * Math.PI * 2.0).toFloat()
        val density = resources.displayMetrics.density
        val cornerRadius = 32f * density

        for ((widthDp, layerAlpha) in glowPasses) {
            val sw = widthDp * density
            val inset = sw * 0.25f
            rect.set(inset, inset, w - inset, h - inset)
            strokePaint.strokeWidth = sw
            strokePaint.alpha = (255f * layerAlpha * alphaLevel * pulse).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokePaint)
        }

        postInvalidateOnAnimation()
    }
}
