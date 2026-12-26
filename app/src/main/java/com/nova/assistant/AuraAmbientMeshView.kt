package com.nova.assistant

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.PowerManager
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * Nova v26.0 Aura OS — Drifting Spatial Aurora Mesh Background.
 * Draws 3 slow, atmospheric radial blooms (Indigo, Cyan, Rose) behind the Obsidian/Frost canvas.
 * Automatically pauses when the window is hidden or screen is off for zero battery waste.
 */
class AuraAmbientMeshView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint1 = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paint2 = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paint3 = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun isNightMode(): Boolean {
        val uiMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun isScreenInteractive(): Boolean =
        runCatching { (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false }
            .getOrDefault(true)

    override fun onDraw(canvas: Canvas) {
        if (visibility != VISIBLE || windowVisibility != VISIBLE || !isScreenInteractive()) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val t = (SystemClock.uptimeMillis() % 18000L) / 18000f * (Math.PI * 2.0)
        val night = isNightMode()
        val alphaIndigo = if (night) 46 else 26
        val alphaCyan = if (night) 36 else 20
        val alphaRose = if (night) 28 else 16

        // 1. Top-left drifting Aura Indigo bloom
        val x1 = w * (0.20f + 0.08f * sin(t).toFloat())
        val y1 = h * (0.16f + 0.06f * cos(t * 0.8).toFloat())
        val r1 = w * 0.72f
        paint1.shader = RadialGradient(
            x1, y1, r1,
            intArrayOf(Color.argb(alphaIndigo, 99, 102, 241), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x1, y1, r1, paint1)

        // 2. Center-right drifting Aura Cyan bloom
        val x2 = w * (0.84f + 0.07f * cos(t * 0.9).toFloat())
        val y2 = h * (0.44f + 0.08f * sin(t * 1.1).toFloat())
        val r2 = w * 0.66f
        paint2.shader = RadialGradient(
            x2, y2, r2,
            intArrayOf(Color.argb(alphaCyan, 6, 182, 212), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x2, y2, r2, paint2)

        // 3. Bottom-left drifting Aura Rose bloom
        val x3 = w * (0.28f + 0.09f * sin(t * 0.7 + 1.4).toFloat())
        val y3 = h * (0.82f + 0.05f * cos(t).toFloat())
        val r3 = w * 0.58f
        paint3.shader = RadialGradient(
            x3, y3, r3,
            intArrayOf(Color.argb(alphaRose, 244, 63, 94), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x3, y3, r3, paint3)

        // Gentle 30fps drift refresh for battery-friendly smoothness
        postInvalidateDelayed(33L)
    }
}
