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
 * Ultra-subtle 2.5dp Warm Craft Perimeter Contour shown only when Nova is actively
 * listening, speaking, or running a task. Zero rainbow neon bloat.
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

    // Nova v30.0 Momo-Class Luminous Aurora Perimeter Palette (Cyan -> Indigo -> Magenta -> Coral -> Gold)
    private val colors = intArrayOf(
        0xFF00E5FF.toInt(),
        0xFF6366F1.toInt(),
        0xFFEC4899.toInt(),
        0xFFFF6B4A.toInt(),
        0xFFF59E0B.toInt(),
        0xFF00E5FF.toInt()
    )

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // 3-pass luminous Aurora edge aura (soft diffused outer halo + vibrant mid glow + crisp inner rim)
    private val glowPasses = arrayOf(
        13.0f to 0.16f,
        6.5f to 0.42f,
        3.0f to 0.94f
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

        val angle = ((now % 4200L) / 4200f) * 360f
        shaderMatrix.setRotate(angle, w / 2f, h / 2f)
        grad.setLocalMatrix(shaderMatrix)

        val pulse = 0.72f + 0.28f * sin((now % 2100L) / 2100.0 * Math.PI * 2.0).toFloat()
        val density = resources.displayMetrics.density
        val cornerRadius = 32f * density

        for ((widthDp, layerAlpha) in glowPasses) {
            val sw = widthDp * density
            val inset = sw * 0.35f
            rect.set(inset, inset, w - inset, h - inset)
            strokePaint.strokeWidth = sw
            strokePaint.alpha = (255f * layerAlpha * alphaLevel * pulse).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokePaint)
        }

        postInvalidateOnAnimation()
    }
}
