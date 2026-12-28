package com.nova.assistant

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Nova Expressive Cyber-Tactile Companion View:
 * - KIBO: Aero-Visor Mech Pod with recessed obsidian glass visor, glowing LED eyes & live equalizer mouth.
 * - MOCHI: Cyber Kitsune with floating neon-tipped ear fins, sleek visor mask & glowing whiskers.
 * - SORA: Singularity Gyro Core with counter-rotating orbital bezels, energy core & reactive iris.
 *
 * Supports IDLE, LISTENING, ACTING, SPEAKING + tap-spark burst and OS reduced-motion compliance.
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

    private val shellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE }
    private val visorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ledPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
    }
    private val ledStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.FILL
        color = 0x3A000000
    }

    private val rect = RectF()
    private val earPath = Path()
    private val visorPath = Path()
    private val exprPath = Path()

    private var cachedDark: Boolean? = null
    private var cachedUnit: Float = -1f
    private var colorCoral = 0xFFFF4D2E.toInt()
    private var colorCyan = 0xFF38BDF8.toInt()
    private var colorMint = 0xFF00E5A3.toInt()
    private var colorAmber = 0xFFFBBF24.toInt()

    init {
        refreshPalette(1f)
        updateAccessibilityLabel()
    }

    fun setCharacterStyle(name: String) {
        val next = when (name.trim().lowercase()) {
            "mochi" -> CharacterStyle.MOCHI
            "sora" -> CharacterStyle.SORA
            else -> CharacterStyle.KIBO
        }
        if (style != next) {
            style = next
            updateAccessibilityLabel()
            invalidate()
        }
    }

    fun setCompanionMode(next: CompanionMode) {
        if (mode != next) {
            mode = next
            updateAccessibilityLabel()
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

    private fun updateAccessibilityLabel() {
        val styleName = when (style) {
            CharacterStyle.KIBO -> "Kibo Mech"
            CharacterStyle.MOCHI -> "Mochi Kitsune"
            CharacterStyle.SORA -> "Sora Core"
        }
        val stateLabel = when (mode) {
            CompanionMode.IDLE -> "Ready"
            CompanionMode.LISTENING -> "Listening"
            CompanionMode.SPEAKING -> "Speaking"
            CompanionMode.ACTING -> "Executing"
        }
        contentDescription = "Nova companion $styleName, $stateLabel"
    }

    private fun isDarkTheme(): Boolean {
        val uiMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun isReducedMotion(): Boolean = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

    private fun activeLedColor(): Int = when (mode) {
        CompanionMode.LISTENING -> colorCoral
        CompanionMode.ACTING -> colorCyan
        CompanionMode.SPEAKING -> colorMint
        CompanionMode.IDLE -> if (style == CharacterStyle.MOCHI) colorAmber else colorCyan
    }

    private fun refreshPalette(u: Float) {
        val dark = isDarkTheme()
        colorCoral = if (dark) 0xFFFF4D2E.toInt() else 0xFFE5391A.toInt()
        colorCyan = if (dark) 0xFF38BDF8.toInt() else 0xFF0284C7.toInt()
        colorMint = if (dark) 0xFF00E5A3.toInt() else 0xFF059669.toInt()
        colorAmber = if (dark) 0xFFFBBF24.toInt() else 0xFFD97706.toInt()

        if (cachedDark != dark || abs(cachedUnit - u) > 0.05f) {
            cachedDark = dark
            cachedUnit = u
            val topShell = if (dark) 0xFFF5F8FF.toInt() else 0xFF232B3B.toInt()
            val botShell = if (dark) 0xFFD6DFEE.toInt() else 0xFF101520.toInt()
            shellPaint.shader = LinearGradient(0f, 8f * u, 0f, 44f * u, topShell, botShell, Shader.TileMode.CLAMP)
        }
        strokePaint.color = if (dark) 0xFF8C9BB8.toInt() else 0xFF3C4963.toInt()
        visorPaint.color = if (dark) 0xFF090D16.toInt() else 0xFF0B101B.toInt()
        rimPaint.color = if (dark) 0x88FFFFFF.toInt() else 0x44FFFFFF

        val led = activeLedColor()
        ledPaint.color = led
        ledStrokePaint.color = led
        accentPaint.color = led
        ringPaint.color = led
    }

    private fun isScreenInteractive(): Boolean =
        runCatching { (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false }
            .getOrDefault(true)

    override fun onDraw(canvas: Canvas) {
        if (visibility != VISIBLE || !isScreenInteractive()) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val unit = minOf(w, h) / 64f
        refreshPalette(unit)

        val reducedMotion = isReducedMotion()
        val now = SystemClock.uptimeMillis()
        val cx = w * 0.5f
        val cy = h * 0.5f
        val ledColor = activeLedColor()

        // 1. Ambient & state halo rings
        when (mode) {
            CompanionMode.LISTENING -> {
                if (reducedMotion) {
                    ringPaint.strokeWidth = 1.6f * unit
                    ringPaint.alpha = 185
                    canvas.drawCircle(cx, cy, 24.5f * unit, ringPaint)
                } else {
                    for (offset in arrayOf(0f, 0.48f)) {
                        val p = (((now % 1350L) / 1350f) + offset) % 1f
                        ringPaint.strokeWidth = 1.7f * unit
                        ringPaint.alpha = ((1f - p) * 220f).toInt().coerceIn(0, 255)
                        canvas.drawCircle(cx, cy, (20.5f + p * 11f) * unit, ringPaint)
                    }
                }
            }
            CompanionMode.ACTING -> {
                val orbitR = 25f * unit
                ringPaint.strokeWidth = 1.2f * unit
                ringPaint.alpha = 95
                canvas.drawCircle(cx, cy, orbitR, ringPaint)
                val angle = if (reducedMotion) -PI / 4.0 else ((now % 1300L) / 1300.0) * 2.0 * PI
                val dx = cx + (cos(angle) * orbitR).toFloat()
                val dy = cy + (sin(angle) * orbitR).toFloat()
                canvas.drawCircle(dx, dy, 2.7f * unit, accentPaint)
            }
            CompanionMode.SPEAKING -> {
                val pulse = if (reducedMotion) 0.5f else 0.5f + 0.5f * sin((now % 520L) / 520.0 * 2.0 * PI).toFloat()
                ringPaint.strokeWidth = 1.5f * unit
                ringPaint.alpha = (85 + pulse * 125f).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, (22.5f + pulse * 3.5f) * unit, ringPaint)
            }
            CompanionMode.IDLE -> {
                ringPaint.strokeWidth = 0.9f * unit
                ringPaint.alpha = 40
                canvas.drawCircle(cx, cy, 23f * unit, ringPaint)
            }
        }

        // 2. Tap burst micro-sparks (380ms)
        val squashAge = now - tapSquashStartMs
        val isTapHappy = tapSquashStartMs > 0L && squashAge in 0L..420L
        if (!reducedMotion && isTapHappy) {
            val t = squashAge / 420f
            accentPaint.alpha = ((1f - t) * 230f).toInt().coerceIn(0, 255)
            for (k in 0 until 6) {
                val a = (k / 6.0) * 2.0 * PI + t * 0.6
                val r = (19f + t * 11f) * unit
                canvas.drawCircle(cx + (cos(a) * r).toFloat(), cy + (sin(a) * r).toFloat(), (2.0f * (1f - t * 0.5f)) * unit, accentPaint)
            }
            accentPaint.alpha = 255
        }

        // 3. Levitation & squash physics
        val floatDy = if (reducedMotion) 0f else when (mode) {
            CompanionMode.IDLE -> sin((now % 3200L) / 3200.0 * 2.0 * PI).toFloat() * 1.8f * unit
            CompanionMode.LISTENING -> sin((now % 900L) / 900.0 * 2.0 * PI).toFloat() * 1.4f * unit
            CompanionMode.SPEAKING, CompanionMode.ACTING -> sin((now % 460L) / 460.0 * 2.0 * PI).toFloat() * 2.2f * unit
        }
        var sx = 1f
        var sy = 1f
        if (!reducedMotion && isTapHappy) {
            val t = squashAge / 420f
            val wave = sin(t * PI * 2.0).toFloat() * (1f - t)
            sx *= 1f + 0.16f * wave
            sy *= 1f - 0.16f * wave
        }

        // Floating ground shadow
        shadowPaint.alpha = if (reducedMotion) 55 else (58 - (floatDy / unit) * 4f).toInt().coerceIn(30, 80)
        canvas.drawOval(cx - 14f * unit, cy + 19.5f * unit, cx + 14f * unit, cy + 23.5f * unit, shadowPaint)

        canvas.save()
        canvas.translate(cx, cy + floatDy)
        canvas.scale(sx, sy)
        canvas.translate(-24f * unit, -24f * unit)

        strokePaint.strokeWidth = 1.15f * unit
        rimPaint.strokeWidth = 1.0f * unit

        val earBounce = if (!reducedMotion && (mode == CompanionMode.LISTENING || mode == CompanionMode.SPEAKING)) {
            sin((now % 950L) / 950.0 * 2.0 * PI).toFloat() * 6f
        } else 0f

        when (style) {
            CharacterStyle.KIBO -> drawKiboMech(canvas, unit, now, earBounce, ledColor, reducedMotion, isTapHappy)
            CharacterStyle.MOCHI -> drawMochiKitsune(canvas, unit, now, earBounce, ledColor, reducedMotion, isTapHappy)
            CharacterStyle.SORA -> drawSoraGyroCore(canvas, unit, now, ledColor, reducedMotion, isTapHappy)
        }

        canvas.restore()

        if (!reducedMotion || isTapHappy) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawKiboMech(
        canvas: Canvas,
        u: Float,
        now: Long,
        earBounce: Float,
        ledColor: Int,
        reducedMotion: Boolean,
        isTapHappy: Boolean
    ) {
        // Floating side audio pods with glowing LED strips
        for (side in arrayOf(-1f, 1f)) {
            canvas.save()
            val px = if (side < 0) 6.8f * u else 41.2f * u
            canvas.translate(0f, side * earBounce * 0.12f * u)
            rect.set(px - 2.2f * u, 20f * u, px + 2.2f * u, 31f * u)
            canvas.drawRoundRect(rect, 2f * u, 2f * u, shellPaint)
            canvas.drawRoundRect(rect, 2f * u, 2f * u, strokePaint)
            rect.set(px - 0.8f * u, 22.2f * u, px + 0.8f * u, 28.8f * u)
            canvas.drawRoundRect(rect, 0.8f * u, 0.8f * u, ledPaint)
            canvas.restore()
        }

        // Top precision antenna fin with beacon tip
        canvas.save()
        canvas.rotate(earBounce * 0.9f, 24f * u, 11f * u)
        canvas.drawLine(24f * u, 11.5f * u, 24f * u, 5.5f * u, strokePaint.apply { strokeWidth = 1.6f * u })
        strokePaint.strokeWidth = 1.15f * u
        canvas.drawCircle(24f * u, 4.8f * u, 2.1f * u, ledPaint)
        canvas.restore()

        // Main rounded aero-chassis
        rect.set(8.5f * u, 10.5f * u, 39.5f * u, 40.5f * u)
        canvas.drawRoundRect(rect, 14.5f * u, 14.5f * u, shellPaint)
        canvas.drawRoundRect(rect, 14.5f * u, 14.5f * u, strokePaint)

        // Recessed obsidian glass visor
        rect.set(11.2f * u, 16.2f * u, 36.8f * u, 35.2f * u)
        canvas.drawRoundRect(rect, 9.5f * u, 9.5f * u, visorPaint)

        // Top chassis specular rim highlight
        rect.set(11.5f * u, 12f * u, 36.5f * u, 24f * u)
        canvas.drawArc(rect, 200f, 140f, false, rimPaint)

        // Glass visor subtle diagonal gloss
        rimPaint.alpha = 55
        canvas.drawLine(14f * u, 18.2f * u, 20f * u, 18.2f * u, rimPaint)
        rimPaint.alpha = 255

        drawVisorExpressions(canvas, u, now, 25.4f * u, ledColor, reducedMotion, isTapHappy)
    }

    private fun drawMochiKitsune(
        canvas: Canvas,
        u: Float,
        now: Long,
        earBounce: Float,
        ledColor: Int,
        reducedMotion: Boolean,
        isTapHappy: Boolean
    ) {
        // Left & right cyber kitsune ears with floating inner neon fins
        for (side in arrayOf(-1f, 1f)) {
            canvas.save()
            val pivotX = if (side < 0) 15f * u else 33f * u
            canvas.rotate(side * earBounce, pivotX, 15f * u)
            earPath.reset()
            if (side < 0) {
                earPath.moveTo(11f * u, 19f * u)
                earPath.lineTo(7.5f * u, 5f * u)
                earPath.lineTo(20.5f * u, 12f * u)
            } else {
                earPath.moveTo(37f * u, 19f * u)
                earPath.lineTo(40.5f * u, 5f * u)
                earPath.lineTo(27.5f * u, 12f * u)
            }
            earPath.close()
            canvas.drawPath(earPath, shellPaint)
            canvas.drawPath(earPath, strokePaint)

            earPath.reset()
            if (side < 0) {
                earPath.moveTo(11.6f * u, 15.8f * u)
                earPath.lineTo(10.2f * u, 8.8f * u)
                earPath.lineTo(17.2f * u, 12.6f * u)
            } else {
                earPath.moveTo(36.4f * u, 15.8f * u)
                earPath.lineTo(37.8f * u, 8.8f * u)
                earPath.lineTo(30.8f * u, 12.6f * u)
            }
            earPath.close()
            accentPaint.alpha = 215
            canvas.drawPath(earPath, accentPaint)
            accentPaint.alpha = 255
            canvas.restore()
        }

        // Sleek tapered fox head chassis
        rect.set(8.5f * u, 11.5f * u, 39.5f * u, 40.5f * u)
        canvas.drawRoundRect(rect, 13.5f * u, 13.5f * u, shellPaint)
        canvas.drawRoundRect(rect, 13.5f * u, 13.5f * u, strokePaint)

        // Visor mask
        visorPath.reset()
        visorPath.addRoundRect(RectF(11.2f * u, 17f * u, 36.8f * u, 34.8f * u), 8.5f * u, 8.5f * u, Path.Direction.CW)
        canvas.drawPath(visorPath, visorPaint)

        // Glowing cyber cheek whiskers
        ledStrokePaint.strokeWidth = 1.15f * u
        ledStrokePaint.alpha = 180
        canvas.drawLine(7.5f * u, 28f * u, 10.5f * u, 29f * u, ledStrokePaint)
        canvas.drawLine(7.5f * u, 31.2f * u, 10.5f * u, 31.2f * u, ledStrokePaint)
        canvas.drawLine(40.5f * u, 28f * u, 37.5f * u, 29f * u, ledStrokePaint)
        canvas.drawLine(40.5f * u, 31.2f * u, 37.5f * u, 31.2f * u, ledStrokePaint)
        ledStrokePaint.alpha = 255

        drawVisorExpressions(canvas, u, now, 25.4f * u, ledColor, reducedMotion, isTapHappy)
    }

    private fun drawSoraGyroCore(
        canvas: Canvas,
        u: Float,
        now: Long,
        ledColor: Int,
        reducedMotion: Boolean,
        isTapHappy: Boolean
    ) {
        val rot1 = if (reducedMotion) 25f else ((now % 4200L) / 4200f) * 360f
        val rot2 = if (reducedMotion) -35f else -((now % 2800L) / 2800f) * 360f

        // Outer gyroscopic gimbal ring (tilted)
        canvas.save()
        canvas.rotate(rot1, 24f * u, 24f * u)
        ringPaint.strokeWidth = 1.4f * u
        ringPaint.alpha = 175
        rect.set(5.5f * u, 11.5f * u, 42.5f * u, 36.5f * u)
        canvas.drawOval(rect, ringPaint)
        canvas.drawCircle(42.5f * u, 24f * u, 1.9f * u, ledPaint)
        canvas.restore()

        // Counter-rotating inner gimbal ring
        canvas.save()
        canvas.rotate(rot2, 24f * u, 24f * u)
        ringPaint.strokeWidth = 1.1f * u
        ringPaint.alpha = 120
        rect.set(9.5f * u, 6.5f * u, 38.5f * u, 41.5f * u)
        canvas.drawOval(rect, ringPaint)
        canvas.restore()

        // Core obsidian reactor sphere
        canvas.drawCircle(24f * u, 24f * u, 14.5f * u, visorPaint)
        canvas.drawCircle(24f * u, 24f * u, 14.5f * u, strokePaint)

        // Glowing radial energy core
        val coreGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                24f * u, 24f * u, 12f * u,
                intArrayOf(Color.argb(140, Color.red(ledColor), Color.green(ledColor), Color.blue(ledColor)), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(24f * u, 24f * u, 12f * u, coreGlow)

        // Central reactive iris / equalizer
        when {
            isTapHappy -> {
                drawVisorExpressions(canvas, u, now, 24f * u, ledColor, reducedMotion, true)
            }
            mode == CompanionMode.SPEAKING -> {
                for (i in -2..2) {
                    val phase = if (reducedMotion) 0.5 else ((now + i * 110L) % 520L) / 520.0 * 2.0 * PI
                    val bh = (3.5f + 5.5f * (0.5f + 0.5f * sin(phase).toFloat())) * u
                    rect.set((24f + i * 3.4f - 1.0f) * u, 24f * u - bh / 2f, (24f + i * 3.4f + 1.0f) * u, 24f * u + bh / 2f)
                    canvas.drawRoundRect(rect, 1f * u, 1f * u, ledPaint)
                }
            }
            mode == CompanionMode.LISTENING -> {
                val irisR = (4.2f + (if (reducedMotion) 0.5f else 0.5f * sin((now % 700L) / 700.0 * 2.0 * PI).toFloat()) * 2.2f) * u
                ringPaint.strokeWidth = 2.1f * u
                ringPaint.alpha = 255
                canvas.drawCircle(24f * u, 24f * u, irisR + 2.5f * u, ringPaint)
                canvas.drawCircle(24f * u, 24f * u, irisR * 0.72f, ledPaint)
            }
            mode == CompanionMode.ACTING -> {
                ringPaint.strokeWidth = 2.2f * u
                ringPaint.alpha = 240
                rect.set(16f * u, 16f * u, 32f * u, 32f * u)
                val sweepStart = if (reducedMotion) 0f else ((now % 900L) / 900f) * 360f
                canvas.drawArc(rect, sweepStart, 110f, false, ringPaint)
                canvas.drawArc(rect, sweepStart + 180f, 110f, false, ringPaint)
                canvas.drawCircle(24f * u, 24f * u, 3.2f * u, ledPaint)
            }
            else -> {
                ringPaint.strokeWidth = 1.6f * u
                ringPaint.alpha = 200
                canvas.drawCircle(24f * u, 24f * u, 6.2f * u, ringPaint)
                canvas.drawCircle(24f * u, 24f * u, 2.5f * u, ledPaint)
            }
        }
    }

    private fun drawVisorExpressions(
        canvas: Canvas,
        u: Float,
        now: Long,
        eyeCy: Float,
        ledColor: Int,
        reducedMotion: Boolean,
        isTapHappy: Boolean
    ) {
        val glanceX = if (mode == CompanionMode.IDLE) 0f else (if (dockOnRight) -1.3f * u else 1.3f * u)
        val lx = 18.2f * u + glanceX
        val rx = 29.8f * u + glanceX

        // Happy "^ ^" eyes on tap or speaking delight
        if (isTapHappy) {
            ledStrokePaint.strokeWidth = 2.1f * u
            for (ex in arrayOf(lx, rx)) {
                exprPath.reset()
                exprPath.moveTo(ex - 2.6f * u, eyeCy + 0.8f * u)
                exprPath.quadTo(ex, eyeCy - 3.2f * u, ex + 2.6f * u, eyeCy + 0.8f * u)
                canvas.drawPath(exprPath, ledStrokePaint)
            }
            exprPath.reset()
            exprPath.moveTo(21.5f * u, 30.2f * u)
            exprPath.quadTo(24f * u, 33.4f * u, 26.5f * u, 30.2f * u)
            canvas.drawPath(exprPath, ledStrokePaint)
            return
        }

        // Acting scanner sweep beam across visor
        if (mode == CompanionMode.ACTING && !reducedMotion) {
            val scanP = (now % 1100L) / 1100f
            val scanX = (13f + scanP * 22f) * u
            ledStrokePaint.strokeWidth = 1.3f * u
            ledStrokePaint.alpha = 110
            canvas.drawLine(scanX, 17.5f * u, scanX, 33.5f * u, ledStrokePaint)
            ledStrokePaint.alpha = 255
        }

        // Natural blink
        val blinkPhase = if (reducedMotion) 0f else (now % 4200L) / 4200f
        val blinkScale = if (blinkPhase in 0.94f..0.98f) 0.14f else 1f

        val eyeW = 4.4f * u
        val eyeH = when (mode) {
            CompanionMode.LISTENING -> 6.6f
            CompanionMode.ACTING -> 4.0f
            CompanionMode.SPEAKING -> 5.4f
            CompanionMode.IDLE -> 5.6f
        } * blinkScale * u
        val eyeRx = (if (mode == CompanionMode.LISTENING) 2.2f else 1.8f) * u

        // Left & right glowing LED eyes
        rect.set(lx - eyeW / 2f, eyeCy - eyeH / 2f, lx + eyeW / 2f, eyeCy + eyeH / 2f)
        canvas.drawRoundRect(rect, eyeRx, eyeRx, ledPaint)
        rect.set(rx - eyeW / 2f, eyeCy - eyeH / 2f, rx + eyeW / 2f, eyeCy + eyeH / 2f)
        canvas.drawRoundRect(rect, eyeRx, eyeRx, ledPaint)

        // Subtle inner white hot-core sparkle inside each LED eye
        if (eyeH > 2.4f * u) {
            rimPaint.alpha = 185
            canvas.drawCircle(lx - 0.6f * u, eyeCy - eyeH * 0.18f, 0.75f * u, ledPaint.apply { color = Color.WHITE })
            canvas.drawCircle(rx - 0.6f * u, eyeCy - eyeH * 0.18f, 0.75f * u, ledPaint)
            ledPaint.color = ledColor
            rimPaint.alpha = 255
        }

        // Expressive visor mouth / audio visualizer
        when (mode) {
            CompanionMode.SPEAKING -> {
                for (i in -2..2) {
                    val ph = if (reducedMotion) 0.6 else ((now + i * 95L) % 440L) / 440.0 * 2.0 * PI
                    val bh = (1.6f + 2.8f * (0.5f + 0.5f * sin(ph).toFloat())) * u
                    val bx = (24f + i * 2.4f) * u
                    rect.set(bx - 0.7f * u, 31.2f * u - bh / 2f, bx + 0.7f * u, 31.2f * u + bh / 2f)
                    canvas.drawRoundRect(rect, 0.7f * u, 0.7f * u, ledPaint)
                }
            }
            CompanionMode.LISTENING -> {
                for (i in -1..1) {
                    val ph = if (reducedMotion) 0.5 else ((now + i * 130L) % 520L) / 520.0 * 2.0 * PI
                    val bh = (1.6f + 2.4f * (0.5f + 0.5f * sin(ph).toFloat())) * u
                    val bx = (24f + i * 2.6f) * u
                    rect.set(bx - 0.75f * u, 31.2f * u - bh / 2f, bx + 0.75f * u, 31.2f * u + bh / 2f)
                    canvas.drawRoundRect(rect, 0.75f * u, 0.75f * u, ledPaint)
                }
            }
            CompanionMode.ACTING -> {
                ledStrokePaint.strokeWidth = 1.5f * u
                canvas.drawLine(21.5f * u, 31.2f * u, 26.5f * u, 31.2f * u, ledStrokePaint)
            }
            CompanionMode.IDLE -> {
                ledStrokePaint.strokeWidth = 1.5f * u
                exprPath.reset()
                exprPath.moveTo(21.8f * u, 30.8f * u)
                exprPath.quadTo(24f * u, 32.6f * u, 26.2f * u, 30.8f * u)
                canvas.drawPath(exprPath, ledStrokePaint)
            }
        }
    }
}
