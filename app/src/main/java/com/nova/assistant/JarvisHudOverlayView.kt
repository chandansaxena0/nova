package com.nova.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import androidx.core.content.res.ResourcesCompat
import kotlin.math.min

/**
 * Nova v28.0 "MARK-L" Live Camera Spatial HUD Overlay.
 * Lightweight 60/120fps Canvas overlay layered over CameraX preview with glowing
 * cyan/indigo corner brackets, rotating center reticle, animated scan sweep,
 * and live JetBrains Mono telemetry strip.
 */
class JarvisHudOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources?.displayMetrics?.density?.takeIf { it > 0f } ?: 1f
    private val colorCyan = Color.parseColor("#06B6D4")
    private val colorIndigo = Color.parseColor("#6366F1")

    private var statusText: String = "NOVA MARK-L • VISION ACTIVE"
    private var scanning: Boolean = true

    private val monoTypeface: Typeface = runCatching {
        if (!isInEditMode) ResourcesCompat.getFont(context, R.font.jetbrains_mono) else null
    }.getOrNull() ?: Typeface.MONOSPACE

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeCap = Paint.Cap.ROUND
        color = colorCyan
    }
    private val reticlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = colorIndigo
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xAA070B12.toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorCyan
        typeface = monoTypeface
        textSize = 10.5f * density
        letterSpacing = 0.08f
        textAlign = Paint.Align.CENTER
    }
    private val arcRect = RectF()
    private val badgeRect = RectF()

    fun setHudStatus(label: String, isScanning: Boolean = true) {
        statusText = label.ifBlank { "NOVA MARK-L • VISION ACTIVE" }
        scanning = isScanning
        invalidate()
    }

    private fun isReducedMotion(): Boolean = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = SystemClock.uptimeMillis()
        val reduced = isReducedMotion()
        val pad = 22f * density
        val len = min(w, h) * 0.085f

        // 1. Glowing cyan corner brackets
        bracketPaint.color = colorCyan
        bracketPaint.strokeWidth = 2.6f * density
        // Top-left
        canvas.drawLine(pad, pad, pad + len, pad, bracketPaint)
        canvas.drawLine(pad, pad, pad, pad + len, bracketPaint)
        // Top-right
        canvas.drawLine(w - pad, pad, w - pad - len, pad, bracketPaint)
        canvas.drawLine(w - pad, pad, w - pad, pad + len, bracketPaint)
        // Bottom-left
        canvas.drawLine(pad, h - pad, pad + len, h - pad, bracketPaint)
        canvas.drawLine(pad, h - pad, pad, h - pad - len, bracketPaint)
        // Bottom-right
        canvas.drawLine(w - pad, h - pad, w - pad - len, h - pad, bracketPaint)
        canvas.drawLine(w - pad, h - pad, w - pad, h - pad - len, bracketPaint)

        // 2. Subtle animated horizontal scan sweep
        if (scanning && !reduced) {
            val scanP = (now % 2600L) / 2600f
            val sy = pad + scanP * (h - pad * 2f)
            sweepPaint.color = Color.argb(42, Color.red(colorCyan), Color.green(colorCyan), Color.blue(colorCyan))
            canvas.drawRect(pad, sy - 10f * density, w - pad, sy + 10f * density, sweepPaint)
            bracketPaint.strokeWidth = 1.1f * density
            bracketPaint.alpha = 185
            canvas.drawLine(pad, sy, w - pad, sy, bracketPaint)
            bracketPaint.alpha = 255
        }

        // 3. Rotating center targeting reticle
        val cx = w * 0.5f
        val cy = h * 0.45f
        val r = min(w, h) * 0.14f
        val rot = if (reduced) 0f else ((now % 4000L) / 4000f) * 360f
        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        reticlePaint.color = colorIndigo
        reticlePaint.alpha = 200
        canvas.drawArc(arcRect, rot, 65f, false, reticlePaint)
        canvas.drawArc(arcRect, rot + 120f, 65f, false, reticlePaint)
        canvas.drawArc(arcRect, rot + 240f, 65f, false, reticlePaint)

        // Inner precision crosshair dot
        reticlePaint.color = colorCyan
        reticlePaint.alpha = 230
        canvas.drawCircle(cx, cy, r * 0.58f, reticlePaint)
        val cross = 6f * density
        canvas.drawLine(cx - cross, cy, cx + cross, cy, reticlePaint)
        canvas.drawLine(cx, cy - cross, cx, cy + cross, reticlePaint)

        // 4. Live telemetry strip
        val tw = textPaint.measureText(statusText)
        val bw = tw + 28f * density
        val bh = 26f * density
        val bx = (w - bw) * 0.5f
        val by = pad + 10f * density
        badgeRect.set(bx, by, bx + bw, by + bh)
        canvas.drawRoundRect(badgeRect, bh / 2f, bh / 2f, badgeBgPaint)
        bracketPaint.strokeWidth = 1f * density
        bracketPaint.alpha = 165
        canvas.drawRoundRect(badgeRect, bh / 2f, bh / 2f, bracketPaint)
        bracketPaint.alpha = 255
        canvas.drawText(statusText, cx, by + bh * 0.68f, textPaint)

        if (visibility == VISIBLE && scanning && !reduced) {
            postInvalidateOnAnimation()
        }
    }
}
