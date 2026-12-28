package com.nova.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.PowerManager
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/**
 * Nova OS v27.0 Swiss Tactile Hardware Acoustic Dial.
 * Draws a precision 60-bar radial acoustic dial with outer/inner 1dp hairline bezel rings,
 * cardinal vermilion markers, center geometric vector mic glyph, and JetBrains Mono status label.
 *
 * Respects OS reduced-motion (ANIMATOR_DURATION_SCALE == 0f) and Prefs.ambientDialMotion.
 */
class AcousticDialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class DialState { IDLE, LISTENING, ACTING, SPEAKING }

    private var dialState: DialState = DialState.IDLE
    private var animPhase: Float = 0f
    private var sweepAngleDeg: Float = -90f
    private var voiceLevel: Float = 0f
    private var currentDb: Int = -42
    private var runningLoop: Boolean = false

    private val density: Float = resources?.displayMetrics?.density?.takeIf { it > 0f } ?: 1f
    private var monoTypeface: Typeface = Typeface.MONOSPACE

    private val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val centerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val micGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val statusLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dbLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val micArcRect = RectF()
    private val micBodyRect = RectF()
    private val sweepPath = Path()

    init {
        monoTypeface = runCatching {
            if (!isInEditMode) ResourcesCompat.getFont(context, R.font.jetbrains_mono) else null
        }.getOrNull() ?: Typeface.MONOSPACE

        bezelPaint.apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        tickPaint.apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        centerFillPaint.apply {
            style = Paint.Style.FILL
        }
        micGlyphPaint.apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 1.9f * density
        }
        statusLabelPaint.apply {
            textAlign = Paint.Align.CENTER
            typeface = monoTypeface
            textSize = 10.5f * density
            letterSpacing = 0.08f
        }
        dbLabelPaint.apply {
            textAlign = Paint.Align.CENTER
            typeface = monoTypeface
            textSize = 9.5f * density
        }
    }

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!shouldAnimate()) {
                runningLoop = false
                return
            }
            val reduced = isReducedMotionEnabled()
            if (!reduced) {
                val speed = when (dialState) {
                    DialState.LISTENING -> 0.24f
                    DialState.ACTING -> 0.22f
                    DialState.SPEAKING -> 0.19f
                    DialState.IDLE -> 0.055f
                }
                animPhase += speed
                if (animPhase > (PI * 200f).toFloat()) animPhase = 0f
                if (dialState == DialState.ACTING) {
                    sweepAngleDeg = (sweepAngleDeg + 7.5f) % 360f
                }
            }
            val rms = NovaState.lastMicRms.coerceAtLeast(1)
            val norm = (rms / 1400f).coerceIn(0f, 1f)
            voiceLevel = voiceLevel * 0.62f + norm * 0.38f
            currentDb = (-54 + (20.0 * log10(rms.toDouble().coerceAtLeast(1.0))).toInt()).coerceIn(-54, -2)
            invalidate()
            postDelayed(this, if (dialState == DialState.IDLE) 48L else 32L)
        }
    }

    fun updateFromNovaState(
        mode: ListenMode = NovaState.mode,
        acting: Boolean = NovaState.taskRunning || NovaState.autopilotActive || NovaAccessibility.agentRunning
    ) {
        val next = when {
            acting || mode == ListenMode.PROCESSING -> DialState.ACTING
            mode == ListenMode.COMMAND_LISTENING -> DialState.LISTENING
            mode == ListenMode.SPEAKING -> DialState.SPEAKING
            else -> DialState.IDLE
        }
        val changed = next != dialState
        dialState = next
        ensureLoop()
        if (changed || isReducedMotionEnabled()) invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateFromNovaState()
        ensureLoop()
    }

    override fun onDetachedFromWindow() {
        runningLoop = false
        removeCallbacks(frameRunnable)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        ensureLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        ensureLoop()
    }

    private fun isReducedMotionEnabled(): Boolean {
        if (!Prefs.ambientDialMotion(context)) return true
        val scale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        return scale == 0f
    }

    private fun isScreenInteractive(): Boolean =
        runCatching { (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false }
            .getOrDefault(true)

    private fun shouldAnimate(): Boolean {
        if (visibility != VISIBLE || windowVisibility != VISIBLE || !isScreenInteractive()) return false
        if (isReducedMotionEnabled()) return dialState == DialState.LISTENING
        return true
    }

    private fun ensureLoop() {
        if (shouldAnimate() && isAttachedToWindow && !runningLoop) {
            runningLoop = true
            removeCallbacks(frameRunnable)
            post(frameRunnable)
        } else if (!shouldAnimate()) {
            runningLoop = false
            removeCallbacks(frameRunnable)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w * 0.5f
        val cy = h * 0.46f
        val maxR = (minOf(w, h) * 0.40f).coerceAtLeast(48f * density)

        val cardBg = ContextCompat.getColor(context, R.color.bg_card)
        val insetBg = ContextCompat.getColor(context, R.color.bg_inset)
        val hairline = ContextCompat.getColor(context, R.color.border_hairline)
        val strongBorder = ContextCompat.getColor(context, R.color.border_strong)
        val textPrimary = ContextCompat.getColor(context, R.color.text_primary)
        val textSecondary = ContextCompat.getColor(context, R.color.text_secondary)
        val textMuted = ContextCompat.getColor(context, R.color.text_muted)
        val vermilion = ContextCompat.getColor(context, R.color.accent_vermilion)
        val cobalt = ContextCompat.getColor(context, R.color.signal_blue)
        val emerald = ContextCompat.getColor(context, R.color.signal_green)

        val activeAccent = when (dialState) {
            DialState.IDLE -> vermilion
            DialState.LISTENING -> vermilion
            DialState.ACTING -> cobalt
            DialState.SPEAKING -> emerald
        }

        // Outer & inner precision hairline bezel rings
        bezelPaint.strokeWidth = 1f * density
        bezelPaint.color = hairline
        canvas.drawCircle(cx, cy, maxR, bezelPaint)
        bezelPaint.color = strongBorder
        canvas.drawCircle(cx, cy, maxR * 0.65f, bezelPaint)

        // Kinetic segmented gyro arc ring
        val reduced = isReducedMotionEnabled()
        if (!reduced || dialState != DialState.IDLE) {
            val gyroR = maxR * 0.59f
            val gyroStart = if (reduced) -45f else (animPhase * 28f) % 360f
            bezelPaint.color = activeAccent
            bezelPaint.alpha = if (dialState == DialState.IDLE) 90 else 210
            bezelPaint.strokeWidth = 1.6f * density
            micArcRect.set(cx - gyroR, cy - gyroR, cx + gyroR, cy + gyroR)
            canvas.drawArc(micArcRect, gyroStart, 68f, false, bezelPaint)
            canvas.drawArc(micArcRect, gyroStart + 180f, 68f, false, bezelPaint)
            bezelPaint.alpha = 255
            bezelPaint.strokeWidth = 1f * density
        }

        // Inner tactile dial hub + subtle radial glow
        val hubR = maxR * 0.51f
        centerFillPaint.shader = android.graphics.RadialGradient(
            cx,
            cy,
            hubR,
            intArrayOf(
                android.graphics.Color.argb(if (dialState == DialState.IDLE) 28 else 64, android.graphics.Color.red(activeAccent), android.graphics.Color.green(activeAccent), android.graphics.Color.blue(activeAccent)),
                insetBg
            ),
            floatArrayOf(0f, 1f),
            android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, hubR, centerFillPaint)
        centerFillPaint.shader = null
        bezelPaint.color = if (dialState == DialState.IDLE) strongBorder else activeAccent
        bezelPaint.strokeWidth = if (dialState == DialState.IDLE) 1.1f * density else 1.5f * density
        canvas.drawCircle(cx, cy, hubR, bezelPaint)
        bezelPaint.strokeWidth = 1f * density

        // 60 radial precision bars
        val barInnerR = maxR * 0.70f
        val maxBarLen = maxR * 0.25f
        val sweepRad = Math.toRadians(sweepAngleDeg.toDouble()).toFloat()

        for (i in 0 until 60) {
            val angleDeg = (i * 6f) - 90f
            val angleRad = Math.toRadians(angleDeg.toDouble()).toFloat()
            val isCardinal = (i % 15 == 0)
            val isMajor = (i % 5 == 0)

            val dynamicRatio = when (dialState) {
                DialState.IDLE -> {
                    val wave = if (reduced) 0f else 0.14f * sin(animPhase + i * 0.21f)
                    if (isCardinal) 0.76f + wave else if (isMajor) 0.44f + wave else 0.24f + wave * 0.6f
                }
                DialState.LISTENING -> {
                    val harmonic = if (reduced) 0.4f else 0.5f + 0.5f * sin(animPhase * 1.4f + i * 0.42f)
                    (0.30f + voiceLevel * 0.62f * harmonic + if (isCardinal) 0.14f else 0f).coerceIn(0.22f, 1.0f)
                }
                DialState.ACTING -> {
                    val diff = abs(sin((angleRad - sweepRad) * 0.5f))
                    val arcBoost = (1f - diff).coerceIn(0f, 1f)
                    (0.22f + arcBoost * arcBoost * 0.78f).coerceIn(0.22f, 1.0f)
                }
                DialState.SPEAKING -> {
                    val sym = abs(sin(animPhase * 1.2f + (i % 30) * 0.35f))
                    (0.25f + sym * 0.72f).coerceIn(0.22f, 0.98f)
                }
            }

            val barLen = maxOf(3f * density, maxBarLen * dynamicRatio)
            val r1 = barInnerR
            val r2 = barInnerR + barLen
            val cosA = cos(angleRad)
            val sinA = sin(angleRad)

            tickPaint.strokeWidth = if (isCardinal) 2.3f * density else 1.5f * density
            tickPaint.color = when {
                dialState == DialState.IDLE && isCardinal -> vermilion
                dialState == DialState.IDLE && isMajor -> textSecondary
                dialState == DialState.IDLE -> hairline
                dialState == DialState.ACTING -> {
                    val diff = abs(sin((angleRad - sweepRad) * 0.5f))
                    if (diff < 0.36f) cobalt else hairline
                }
                else -> activeAccent
            }
            tickPaint.alpha = when {
                dialState == DialState.IDLE && isCardinal -> 245
                dialState == DialState.IDLE -> 195
                dialState == DialState.ACTING -> if (tickPaint.color == cobalt) 250 else 155
                else -> (150 + (dynamicRatio * 105f).toInt()).coerceIn(150, 255)
            }
            canvas.drawLine(cx + r1 * cosA, cy + r1 * sinA, cx + r2 * cosA, cy + r2 * sinA, tickPaint)
        }

        // Center geometric vector mic mark (zero bitmap / zero emoji)
        val iconScale = (hubR * 0.35f).coerceIn(8f * density, 16f * density)
        micGlyphPaint.color = if (dialState == DialState.IDLE) textPrimary else activeAccent
        micBodyRect.set(
            cx - iconScale * 0.42f,
            cy - iconScale * 0.90f,
            cx + iconScale * 0.42f,
            cy + iconScale * 0.15f
        )
        canvas.drawRoundRect(micBodyRect, iconScale * 0.42f, iconScale * 0.42f, micGlyphPaint)
        micArcRect.set(
            cx - iconScale * 0.78f,
            cy - iconScale * 0.35f,
            cx + iconScale * 0.78f,
            cy + iconScale * 0.62f
        )
        canvas.drawArc(micArcRect, 12f, 156f, false, micGlyphPaint)
        canvas.drawLine(cx, cy + iconScale * 0.62f, cx, cy + iconScale * 0.95f, micGlyphPaint)
        canvas.drawLine(cx - iconScale * 0.45f, cy + iconScale * 0.95f, cx + iconScale * 0.45f, cy + iconScale * 0.95f, micGlyphPaint)

        // JetBrains Mono readout strip beneath bezel
        val labelY = cy + maxR + 18f * density
        statusLabelPaint.color = if (dialState == DialState.IDLE) textSecondary else activeAccent
        val label = when (dialState) {
            DialState.IDLE -> "TAP TO SPEAK"
            DialState.LISTENING -> "LISTENING"
            DialState.ACTING -> "AUTOPILOT ACTIVE"
            DialState.SPEAKING -> "SPEAKING"
        }
        canvas.drawText(label, cx, labelY, statusLabelPaint)

        if (dialState == DialState.LISTENING) {
            dbLabelPaint.color = textMuted
            canvas.drawText("$currentDb dB", cx, labelY + 13f * density, dbLabelPaint)
        }
    }
}
