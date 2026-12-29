package com.nova.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

/**
 * Nova v28.0 — "Mark-L" Live Camera Spatial HUD Overlay (60/120fps).
 * Draws glowing cyan/indigo targeting corner brackets, rotating HUD reticle,
 * subtle scan line sweep, and live telemetry header over CameraLensActivity.
 */
class JarvisHudOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF06B6D4.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val reticlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA6366F1.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
    }
    private val scanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x5506B6D4
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * density
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEE67E8F9.toInt()
        textSize = 11f * density
        letterSpacing = 0.14f
        isFakeBoldText = true
    }
    private val arcRect = RectF()

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onDraw(canvas: Canvas) {
        if (visibility != VISIBLE || windowVisibility != VISIBLE) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = SystemClock.uptimeMillis()
        val pad = 26f * density
        val topPad = 72f * density
        val botPad = 140f * density
        val cornerLen = 28f * density

        // 1. Four cyan HUD corner brackets
        // Top-left
        canvas.drawLine(pad, topPad, pad + cornerLen, topPad, bracketPaint)
        canvas.drawLine(pad, topPad, pad, topPad + cornerLen, bracketPaint)
        // Top-right
        canvas.drawLine(w - pad, topPad, w - pad - cornerLen, topPad, bracketPaint)
        canvas.drawLine(w - pad, topPad, w - pad, topPad + cornerLen, bracketPaint)
        // Bottom-left
        canvas.drawLine(pad, h - botPad, pad + cornerLen, h - botPad, bracketPaint)
        canvas.drawLine(pad, h - botPad, pad, h - botPad - cornerLen, bracketPaint)
        // Bottom-right
        canvas.drawLine(w - pad, h - botPad, w - pad - cornerLen, h - botPad, bracketPaint)
        canvas.drawLine(w - pad, h - botPad, w - pad, h - botPad - cornerLen, bracketPaint)

        // 2. Rotating center spatial targeting reticle
        val cx = w / 2f
        val cy = (topPad + (h - botPad)) / 2f
        val r = 46f * density
        val angle = ((now % 6000L) / 6000f) * 360f
        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(arcRect, angle, 70f, false, reticlePaint)
        canvas.drawArc(arcRect, angle + 180f, 70f, false, reticlePaint)
        canvas.drawCircle(cx, cy, 4f * density, bracketPaint)

        // 3. Smooth vertical scan sweep
        val sweepFrac = ((now % 3400L) / 3400f)
        val scanY = topPad + (h - botPad - topPad) * sweepFrac
        canvas.drawLine(pad + 8f * density, scanY, w - pad - 8f * density, scanY, scanPaint)

        // 4. Top HUD Telemetry Strip
        canvas.drawText("NOVA MARK-L  •  SPATIAL VISION ACTIVE", pad + 6f * density, topPad - 14f * density, labelPaint)

        postInvalidateOnAnimation()
    }
}
