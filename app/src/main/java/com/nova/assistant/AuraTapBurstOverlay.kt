package com.nova.assistant

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Nova v26.0 Aura OS — Global Insane Tap Animation Engine (120Hz Choreographer-paced).
 * Spawns dual-wave neon shockwaves (Indigo + Cyan) + 8 radial luminous particle sparks +
 * subtle origin bloom at the exact (x, y) touch point without intercepting any touch events.
 */
class AuraTapBurstOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class Burst(
        val x: Float,
        val y: Float,
        val startMs: Long,
        val angleOffset: Float
    )

    private val bursts = ArrayList<Burst>(8)
    private val density = resources.displayMetrics.density

    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val sparkHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val originBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val sparkColors = intArrayOf(
        0xFF6366F1.toInt(), // Aura Indigo
        0xFF06B6D4.toInt(), // Aura Cyan
        0xFFF43F5E.toInt(), // Aura Rose
        0xFF818CF8.toInt(), // Soft Indigo
        0xFF22D3EE.toInt(), // Bright Cyan
        0xFFFB7185.toInt(), // Soft Rose
        0xFFA5B4FC.toInt(), // Periwinkle
        0xFF67E8F9.toInt()  // Ice Cyan
    )

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Spawns a dual-wave shockwave + 8-spark burst at view-local coordinates (x, y). */
    fun spawnBurst(x: Float, y: Float) {
        if (!Prefs.auraTapBurstsEnabled(context)) return
        val now = SystemClock.uptimeMillis()
        if (bursts.size >= 8) bursts.removeAt(0)
        val angleOffset = ((now % 360L) / 360f) * (PI.toFloat() / 4f)
        bursts.add(Burst(x, y, now, angleOffset))
        postInvalidateOnAnimation()
    }

    /** Convenience helper for raw screen coordinates (from dispatchTouchEvent). */
    fun spawnBurstRaw(rawX: Float, rawY: Float) {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        spawnBurst(rawX - loc[0], rawY - loc[1])
    }

    override fun onDraw(canvas: Canvas) {
        if (bursts.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        val durationMs = 560f
        var anyAlive = false

        val it = bursts.iterator()
        while (it.hasNext()) {
            val b = it.next()
            val t = ((now - b.startMs) / durationMs).coerceIn(0f, 1f)
            if (t >= 1f) {
                it.remove()
                continue
            }
            anyAlive = true

            // Smooth cubic-out ease
            val ease = 1f - (1f - t).pow(3)
            val fade = (1f - t).pow(1.4f)

            // 1. Subtle luminous origin bloom (quick flash)
            if (t < 0.45f) {
                val bloomT = t / 0.45f
                val bloomR = (10f + 26f * bloomT) * density
                val bloomAlpha = ((1f - bloomT) * 95f).toInt().coerceIn(0, 255)
                originBloomPaint.shader = RadialGradient(
                    b.x, b.y, bloomR.coerceAtLeast(1f),
                    intArrayOf(Color.argb(bloomAlpha, 99, 102, 241), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP
                )
                canvas.drawCircle(b.x, b.y, bloomR, originBloomPaint)
            }

            // 2. Outer primary Indigo shockwave ring
            val outerR = (8f + 56f * ease) * density
            outerRingPaint.color = Color.argb((fade * 215f).toInt().coerceIn(0, 255), 99, 102, 241)
            outerRingPaint.strokeWidth = (2.6f * (1f - t * 0.65f)) * density
            canvas.drawCircle(b.x, b.y, outerR, outerRingPaint)

            // 3. Inner delayed Cyan counter-wave ring
            if (t > 0.08f) {
                val t2 = ((t - 0.08f) / 0.92f).coerceIn(0f, 1f)
                val ease2 = 1f - (1f - t2).pow(3)
                val fade2 = (1f - t2).pow(1.5f)
                val innerR = (4f + 38f * ease2) * density
                innerRingPaint.color = Color.argb((fade2 * 195f).toInt().coerceIn(0, 255), 6, 182, 212)
                innerRingPaint.strokeWidth = (2.0f * (1f - t2 * 0.6f)) * density
                canvas.drawCircle(b.x, b.y, innerR, innerRingPaint)
            }

            // 4. Eight radial luminous particle sparks bursting outward
            val sparkDist = (6f + 44f * ease) * density
            val sparkR = (2.8f * (1f - t * 0.72f)).coerceAtLeast(0.8f) * density
            val haloR = sparkR * 2.4f
            for (i in 0 until 8) {
                val angle = b.angleOffset + i * (PI.toFloat() / 4f)
                val sx = b.x + cos(angle) * sparkDist
                val sy = b.y + sin(angle) * sparkDist
                val baseColor = sparkColors[i % sparkColors.size]
                val r = Color.red(baseColor)
                val g = Color.green(baseColor)
                val bl = Color.blue(baseColor)

                sparkHaloPaint.color = Color.argb((fade * 80f).toInt().coerceIn(0, 255), r, g, bl)
                canvas.drawCircle(sx, sy, haloR, sparkHaloPaint)

                sparkPaint.color = Color.argb((fade * 240f).toInt().coerceIn(0, 255), r, g, bl)
                canvas.drawCircle(sx, sy, sparkR, sparkPaint)
            }
        }

        if (anyAlive) {
            postInvalidateOnAnimation()
        }
    }

    companion object {
        private const val OVERLAY_TAG = "nova_aura_tap_burst_overlay"

        /** Installs (or retrieves) a full-window AuraTapBurstOverlay on any Activity's decor content view. */
        fun install(activity: Activity): AuraTapBurstOverlay {
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            val existing = content.findViewWithTag<AuraTapBurstOverlay>(OVERLAY_TAG)
            if (existing != null) return existing
            val overlay = AuraTapBurstOverlay(activity).apply {
                tag = OVERLAY_TAG
                elevation = 999f
            }
            content.addView(
                overlay,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            return overlay
        }
    }
}
