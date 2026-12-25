package com.nova.assistant

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.PowerManager
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/**
 * Nova v23.0 Tactile Companion Character Sprite (Zero AI Slop).
 * Renders Kibo (Pebble Spirit), Mochi (Pocket Fox), or Sora (Dieter Rams Minimal Disc)
 * natively at 60/120fps with breathing idle float, natural eye blinks, dual concentric
 * listening soundwave rings, ear wiggle, eye glance, and squash-and-stretch tap feedback.
 */
class NovaCompanionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class CharacterStyle { KIBO, MOCHI, SORA }
    enum class CompanionMode { IDLE, LISTENING, SPEAKING, ACTING }

    private var style: CharacterStyle = CharacterStyle.KIBO
    private var mode: CompanionMode = CompanionMode.IDLE
    private var dockOnRight: Boolean = true
    private var tapSquashStartMs: Long = 0L

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val mouthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.FILL
        color = 0x30000000
    }

    private val rect = RectF()
    private val earPath = Path()
    private val mouthPath = Path()

    init {
        refreshPalette()
    }

    fun setCharacterStyle(name: String) {
        val next = when (name.trim().lowercase()) {
            "mochi" -> CharacterStyle.MOCHI
            "sora" -> CharacterStyle.SORA
            else -> CharacterStyle.KIBO
        }
        if (style != next) {
            style = next
            invalidate()
        }
    }

    fun setCompanionMode(next: CompanionMode) {
        if (mode != next) {
            mode = next
            postInvalidateOnAnimation()
        }
    }

    fun setDockOnRight(onRight: Boolean) {
        if (dockOnRight != onRight) {
            dockOnRight = onRight
            invalidate()
        }
    }

    fun triggerTapSquash() {
        tapSquashStartMs = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    private fun isDarkTheme(): Boolean {
        val uiMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun refreshPalette() {
        val dark = isDarkTheme()
        bodyPaint.color = if (dark) 0xFFF2EFE9.toInt() else 0xFF1C1B19.toInt()
        strokePaint.color = if (dark) 0xFFD6D1C7.toInt() else 0xFF34322E.toInt()
        eyePaint.color = if (dark) 0xFF111110.toInt() else 0xFFF5F2EB.toInt()
        mouthPaint.color = eyePaint.color
        accentPaint.color = if (dark) 0xFFE85D35.toInt() else 0xFFD94E28.toInt()
        ringPaint.color = accentPaint.color
    }

    private fun isScreenInteractive(): Boolean =
        runCatching { (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false }
            .getOrDefault(true)

    override fun onDraw(canvas: Canvas) {
        if (visibility != VISIBLE || !isScreenInteractive()) return
        refreshPalette()

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = SystemClock.uptimeMillis()
        val cx = w * 0.5f
        val cy = h * 0.5f
        val unit = minOf(w, h) / 64f // 64-unit coordinate space with generous room for listening rings

        // 1. Dual concentric listening soundwave rings
        if (mode == CompanionMode.LISTENING) {
            for (phaseOffset in arrayOf(0f, 0.45f)) {
                val p = (((now % 1450L) / 1450f) + phaseOffset) % 1f
                val radius = (21f + p * 10f) * unit
                ringPaint.strokeWidth = 1.6f * unit
                ringPaint.alpha = ((1f - p) * 210f).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, radius, ringPaint)
            }
        }

        // 2. Motion physics: idle float / listen pulse / speak bob + tap squash
        val floatDy = when (mode) {
            CompanionMode.IDLE -> sin((now % 3400L) / 3400.0 * 2.0 * PI).toFloat() * 1.6f * unit
            CompanionMode.LISTENING -> sin((now % 1050L) / 1050.0 * 2.0 * PI).toFloat() * 1.2f * unit
            CompanionMode.SPEAKING, CompanionMode.ACTING -> sin((now % 480L) / 480.0 * 2.0 * PI).toFloat() * 2.2f * unit
        }
        var scaleX = 1f
        var scaleY = 1f
        if (mode == CompanionMode.LISTENING) {
            val pulse = 0.5f + 0.5f * sin((now % 1050L) / 1050.0 * 2.0 * PI).toFloat()
            scaleX = 1f + 0.05f * pulse
            scaleY = 1f - 0.02f * pulse
        }
        val squashAge = now - tapSquashStartMs
        if (tapSquashStartMs > 0L && squashAge in 0L..380L) {
            val t = squashAge / 380f
            val wave = sin(t * PI * 2.0).toFloat() * (1f - t)
            scaleX *= 1f + 0.14f * wave
            scaleY *= 1f - 0.14f * wave
        }

        // Soft ground shadow
        canvas.drawOval(
            cx - 14f * unit,
            cy + 18.5f * unit,
            cx + 14f * unit,
            cy + 23f * unit,
            shadowPaint
        )

        canvas.save()
        canvas.translate(cx, cy + floatDy)
        canvas.scale(scaleX, scaleY)
        // Map 48x48 prototype SVG space centered at (0, 0)
        canvas.translate(-24f * unit, -24f * unit)

        strokePaint.strokeWidth = 1.4f * unit
        mouthPaint.strokeWidth = 1.7f * unit

        val earWiggle = if (mode == CompanionMode.LISTENING || mode == CompanionMode.SPEAKING) {
            sin((now % 1100L) / 1100.0 * 2.0 * PI).toFloat() * 8f
        } else {
            0f
        }

        when (style) {
            CharacterStyle.MOCHI -> drawMochi(canvas, unit, earWiggle)
            CharacterStyle.SORA -> drawSora(canvas, unit)
            CharacterStyle.KIBO -> drawKibo(canvas, unit, earWiggle)
        }

        drawFace(canvas, unit, now)
        canvas.restore()

        postInvalidateOnAnimation()
    }

    private fun drawKibo(canvas: Canvas, u: Float, earWiggle: Float) {
        // Left ear
        canvas.save()
        canvas.rotate(-earWiggle, 16f * u, 16f * u)
        rect.set(13f * u, 6f * u, 19.5f * u, 17f * u)
        canvas.drawRoundRect(rect, 3.2f * u, 3.2f * u, bodyPaint)
        canvas.drawRoundRect(rect, 3.2f * u, 3.2f * u, strokePaint)
        canvas.restore()

        // Right ear
        canvas.save()
        canvas.rotate(earWiggle, 32f * u, 16f * u)
        rect.set(28.5f * u, 6f * u, 35f * u, 17f * u)
        canvas.drawRoundRect(rect, 3.2f * u, 3.2f * u, bodyPaint)
        canvas.drawRoundRect(rect, 3.2f * u, 3.2f * u, strokePaint)
        canvas.restore()

        // Pebble body
        rect.set(8f * u, 12f * u, 40f * u, 42f * u)
        canvas.drawRoundRect(rect, 15f * u, 15f * u, bodyPaint)
        canvas.drawRoundRect(rect, 15f * u, 15f * u, strokePaint)

        // Warm vermilion cheeks
        accentPaint.alpha = if (mode == CompanionMode.SPEAKING) 225 else 145
        canvas.drawCircle(14.5f * u, 29.5f * u, 2.2f * u, accentPaint)
        canvas.drawCircle(33.5f * u, 29.5f * u, 2.2f * u, accentPaint)
        accentPaint.alpha = 255
    }

    private fun drawMochi(canvas: Canvas, u: Float, earWiggle: Float) {
        // Left fox ear
        canvas.save()
        canvas.rotate(-earWiggle, 15f * u, 15f * u)
        earPath.reset()
        earPath.moveTo(12f * u, 18f * u)
        earPath.lineTo(9f * u, 6f * u)
        earPath.lineTo(20f * u, 12f * u)
        earPath.close()
        canvas.drawPath(earPath, bodyPaint)
        canvas.drawPath(earPath, strokePaint)
        earPath.reset()
        earPath.moveTo(12f * u, 15f * u)
        earPath.lineTo(11.5f * u, 9.5f * u)
        earPath.lineTo(16.5f * u, 12.5f * u)
        earPath.close()
        accentPaint.alpha = 220
        canvas.drawPath(earPath, accentPaint)
        canvas.restore()

        // Right fox ear
        canvas.save()
        canvas.rotate(earWiggle, 33f * u, 15f * u)
        earPath.reset()
        earPath.moveTo(36f * u, 18f * u)
        earPath.lineTo(39f * u, 6f * u)
        earPath.lineTo(28f * u, 12f * u)
        earPath.close()
        canvas.drawPath(earPath, bodyPaint)
        canvas.drawPath(earPath, strokePaint)
        earPath.reset()
        earPath.moveTo(36f * u, 15f * u)
        earPath.lineTo(36.5f * u, 9.5f * u)
        earPath.lineTo(31.5f * u, 12.5f * u)
        earPath.close()
        canvas.drawPath(earPath, accentPaint)
        canvas.restore()
        accentPaint.alpha = 255

        // Body
        rect.set(8f * u, 12f * u, 40f * u, 41f * u)
        canvas.drawRoundRect(rect, 14f * u, 14f * u, bodyPaint)
        canvas.drawRoundRect(rect, 14f * u, 14f * u, strokePaint)
    }

    private fun drawSora(canvas: Canvas, u: Float) {
        canvas.drawCircle(24f * u, 24f * u, 19f * u, bodyPaint)
        canvas.drawCircle(24f * u, 24f * u, 19f * u, strokePaint)
        val dotR = if (mode == CompanionMode.LISTENING) 2.9f * u else 2.2f * u
        canvas.drawCircle(24f * u, 9.5f * u, dotR, accentPaint)
    }

    private fun drawFace(canvas: Canvas, u: Float, now: Long) {
        // Natural blink every 4.4s
        val blinkPhase = (now % 4400L) / 4400f
        val blinkScale = if (blinkPhase in 0.93f..0.97f) 0.12f else 1f

        val baseEyeH = when (mode) {
            CompanionMode.LISTENING -> 7.4f
            CompanionMode.ACTING -> 4.4f
            else -> 6.0f
        }
        val eyeH = (baseEyeH * blinkScale) * u
        val eyeW = 4.4f * u
        val eyeRx = (if (mode == CompanionMode.LISTENING) 2.5f else 2.1f) * u
        val eyeCy = (if (style == CharacterStyle.SORA) 23.5f else 24.8f) * u
        val glanceX = if (mode == CompanionMode.IDLE) 0f else (if (dockOnRight) -1.8f * u else 1.8f * u)

        // Left & Right Eyes
        rect.set(16.4f * u + glanceX, eyeCy - eyeH / 2f, 16.4f * u + glanceX + eyeW, eyeCy + eyeH / 2f)
        canvas.drawRoundRect(rect, eyeRx, eyeRx, eyePaint)
        rect.set(27.2f * u + glanceX, eyeCy - eyeH / 2f, 27.2f * u + glanceX + eyeW, eyeCy + eyeH / 2f)
        canvas.drawRoundRect(rect, eyeRx, eyeRx, eyePaint)

        // Expressive Mouth
        when (mode) {
            CompanionMode.SPEAKING -> {
                val talkAmp = 2.6f + 1.4f * sin((now % 340L) / 340.0 * 2.0 * PI).toFloat()
                mouthPath.reset()
                mouthPath.moveTo(20.6f * u, 31f * u)
                mouthPath.quadTo(24f * u, (31f + talkAmp) * u, 27.4f * u, 31f * u)
                canvas.drawPath(mouthPath, mouthPaint)
            }
            CompanionMode.LISTENING -> {
                canvas.drawCircle(24f * u, 31.6f * u, 2.0f * u, accentPaint)
            }
            else -> {
                mouthPath.reset()
                mouthPath.moveTo(22.2f * u, 31.2f * u)
                mouthPath.quadTo(24f * u, 32.7f * u, 25.8f * u, 31.2f * u)
                mouthPaint.alpha = 195
                canvas.drawPath(mouthPath, mouthPaint)
                mouthPaint.alpha = 255
            }
        }
    }
}
