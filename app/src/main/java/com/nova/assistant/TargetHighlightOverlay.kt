package com.nova.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

/**
 * Full-screen non-touchable Target Highlight Overlay (Nova v18.0 Ultra Autopilot).
 * Briefly renders a glowing amber/orange rounded rectangle (#F59E0B) with a subtle pulse ripple
 * around the exact target Rect (~280-340ms) right before executing tap_node, tap_xy, or type_text.
 */
class TargetHighlightOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var targetRect: RectF? = null
    private var startedAtMs: Long = 0L
    private var durationMs: Long = 340L
    private var badgeText: String = ""

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF06B6D4.toInt()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF06B6D4.toInt()
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF06B6D4.toInt()
    }

    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF6366F1.toInt()
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xEE6366F1.toInt()
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF8FAFC.toInt()
        isFakeBoldText = true
    }

    private val rippleRect = RectF()
    private val badgeRect = RectF()

    fun flashRect(rect: Rect, badge: String = "", showMs: Long = 340L) {
        val density = resources.displayMetrics.density
        val pad = 4f * density
        targetRect = RectF(
            (rect.left - pad).coerceAtLeast(2f),
            (rect.top - pad).coerceAtLeast(2f),
            rect.right + pad,
            rect.bottom + pad
        )
        badgeText = badge.trim().take(24)
        durationMs = showMs.coerceIn(220L, 1200L)
        startedAtMs = SystemClock.uptimeMillis()
        visibility = VISIBLE
        invalidate()
        postInvalidateOnAnimation()
    }

    fun clear() {
        targetRect = null
        badgeText = ""
        visibility = INVISIBLE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val rect = targetRect ?: run {
            visibility = INVISIBLE
            return
        }
        val elapsed = SystemClock.uptimeMillis() - startedAtMs
        if (elapsed >= durationMs) {
            clear()
            return
        }

        val t = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        val alphaFactor = if (t < 0.2f) (t / 0.2f) else (1f - ((t - 0.2f) / 0.8f)).coerceIn(0f, 1f)
        val density = resources.displayMetrics.density
        val radius = 12f * density

        // Soft translucent amber fill
        fillPaint.alpha = (44f * alphaFactor).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(rect, radius, radius, fillPaint)

        // Outer soft halo
        glowPaint.strokeWidth = 9f * density
        glowPaint.alpha = (75f * alphaFactor).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(rect, radius, radius, glowPaint)

        // Crisp #F59E0B amber/orange border
        borderPaint.strokeWidth = 3f * density
        borderPaint.alpha = (255f * alphaFactor).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        // Expanding pulse ripple
        val expand = t * 14f * density
        rippleRect.set(rect.left - expand, rect.top - expand, rect.right + expand, rect.bottom + expand)
        ripplePaint.strokeWidth = 2f * density
        ripplePaint.alpha = (180f * (1f - t)).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(rippleRect, radius + expand * 0.3f, radius + expand * 0.3f, ripplePaint)

        // Optional small amber badge above/below target
        if (badgeText.isNotBlank()) {
            badgeTextPaint.textSize = 11f * density
            badgeTextPaint.alpha = (255f * alphaFactor).toInt().coerceIn(0, 255)
            badgeBgPaint.alpha = (238f * alphaFactor).toInt().coerceIn(0, 255)
            val tw = badgeTextPaint.measureText(badgeText)
            val th = 20f * density
            val bx = rect.left.coerceIn(8f * density, (width - tw - 20f * density).coerceAtLeast(8f * density))
            val by = if (rect.top > th + 10f * density) rect.top - th - 4f * density else rect.bottom + 4f * density
            badgeRect.set(bx, by, bx + tw + 14f * density, by + th)
            canvas.drawRoundRect(badgeRect, 8f * density, 8f * density, badgeBgPaint)
            canvas.drawText(badgeText, bx + 7f * density, by + th - 6f * density, badgeTextPaint)
        }

        postInvalidateOnAnimation()
    }
}
