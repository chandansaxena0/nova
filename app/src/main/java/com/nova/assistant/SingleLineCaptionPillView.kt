package com.nova.assistant

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.TouchDelegate
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import kotlin.math.PI
import kotlin.math.sin

/**
 * Nova Tactile Single-Line Kinetic Subtitle Pill.
 * Guarantees strictly 1 line on screen at any instant with state-reactive hairline border,
 * 48dp accessible STOP touch target, dynamic light/dark palette refresh, and OS reduced-motion support.
 */
class SingleLineCaptionPillView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    enum class PillState { IDLE, LISTENING, ACTING, SPEAKING }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val springEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val density = resources.displayMetrics.density

    private val monoFont: Typeface =
        runCatching { ResourcesCompat.getFont(context, R.font.jetbrains_mono) }.getOrNull()
            ?: Typeface.MONOSPACE
    private val bodyFont: Typeface =
        runCatching { ResourcesCompat.getFont(context, R.font.inter) }.getOrNull()
            ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private val stateDotView: View
    private val stateBadgeView: TextView
    private val voiceBarsView: MiniVoiceBarsView
    private val captionTextView: TextView
    private val stopButton: TextView
    private val progressBar: View
    private val contentRow: LinearLayout
    private val pillBgDrawable: GradientDrawable
    private val stateBadgeBg: GradientDrawable
    private val stopBgDrawable: GradientDrawable

    var onStopClick: (() -> Unit)? = null

    private val queue = ArrayDeque<SingleLineSubtitleSplitter.SubtitleChunk>()
    private var lastEnqueuedRaw: String = ""
    private var lastEnqueuedAtMs: Long = 0L
    private var isPlaying: Boolean = false
    private var activeRunnable: Runnable? = null
    private var currentState: PillState = PillState.IDLE

    private var colorVermilion = ContextCompat.getColor(context, R.color.accent_vermilion)
    private var colorBlue = ContextCompat.getColor(context, R.color.signal_blue)
    private var colorGreen = ContextCompat.getColor(context, R.color.signal_green)
    private var colorBgCard = ContextCompat.getColor(context, R.color.bg_card)
    private var colorInk = ContextCompat.getColor(context, R.color.text_primary)
    private var colorHairline = ContextCompat.getColor(context, R.color.border_hairline)
    private var colorInset = ContextCompat.getColor(context, R.color.bg_inset)

    init {
        pillBgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f * density
            setColor(colorBgCard)
            setStroke((1.3f * density).toInt().coerceAtLeast(1), colorHairline)
        }
        background = pillBgDrawable
        elevation = 12f * density
        clipToOutline = true
        visibility = View.GONE
        alpha = 0f

        stateDotView = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(colorVermilion)
            }
            layoutParams = LinearLayout.LayoutParams(
                (6 * density).toInt(),
                (6 * density).toInt()
            ).apply {
                marginEnd = (5 * density).toInt()
            }
        }

        stateBadgeBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f * density
            setColor(Color.argb(34, Color.red(colorVermilion), Color.green(colorVermilion), Color.blue(colorVermilion)))
        }
        stateBadgeView = TextView(context).apply {
            text = "MIC"
            setTextColor(colorVermilion)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            setTypeface(monoFont, Typeface.BOLD)
            letterSpacing = 0.06f
            background = stateBadgeBg
            setPadding((6 * density).toInt(), (2 * density).toInt(), (6 * density).toInt(), (2 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (6 * density).toInt()
            }
        }

        voiceBarsView = MiniVoiceBarsView(context, colorVermilion).apply {
            layoutParams = LinearLayout.LayoutParams(
                (18 * density).toInt(),
                (13 * density).toInt()
            ).apply {
                marginEnd = (7 * density).toInt()
            }
        }

        captionTextView = TextView(context).apply {
            setTextColor(colorInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(bodyFont, Typeface.NORMAL)
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (176 * density).toInt()
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }

        stopBgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f * density
            setColor(colorInset)
            setStroke((1f * density).toInt().coerceAtLeast(1), colorVermilion)
        }

        stopButton = TextView(context).apply {
            text = "STOP"
            contentDescription = "Stop Nova"
            setTextColor(colorVermilion)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTypeface(monoFont, Typeface.BOLD)
            letterSpacing = 0.06f
            gravity = Gravity.CENTER
            minWidth = (48 * density).toInt()
            minHeight = (34 * density).toInt()
            setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
            background = stopBgDrawable
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = (8 * density).toInt()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onStopClick?.invoke() }
        }

        contentRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                (12 * density).toInt(),
                (6 * density).toInt(),
                (8 * density).toInt(),
                (7 * density).toInt()
            )
            addView(stateDotView)
            addView(stateBadgeView)
            addView(voiceBarsView)
            addView(captionTextView)
            addView(stopButton)
        }

        // Expand STOP hit target to at least 48dp height without inflating the compact pill visually
        contentRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val hit = Rect()
            stopButton.getHitRect(hit)
            val minTargetPx = (48 * density).toInt()
            val extraH = ((minTargetPx - hit.height()).coerceAtLeast(0)) / 2 + (4 * density).toInt()
            val extraW = ((minTargetPx - hit.width()).coerceAtLeast(0)) / 2 + (4 * density).toInt()
            hit.top -= extraH
            hit.bottom += extraH
            hit.left -= extraW
            hit.right += extraW
            contentRow.touchDelegate = TouchDelegate(hit, stopButton)
        }

        progressBar = View(context).apply {
            setBackgroundColor(colorVermilion)
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                (2f * density).toInt().coerceAtLeast(2),
                Gravity.BOTTOM
            ).apply {
                marginStart = (16 * density).toInt()
                marginEnd = (16 * density).toInt()
                bottomMargin = (2 * density).toInt()
            }
            pivotX = 0f
            scaleX = 0f
        }

        addView(contentRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(progressBar)
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshThemeColors()
    }

    fun refreshThemeColors() {
        colorVermilion = ContextCompat.getColor(context, R.color.accent_vermilion)
        colorBlue = ContextCompat.getColor(context, R.color.signal_blue)
        colorGreen = ContextCompat.getColor(context, R.color.signal_green)
        colorBgCard = ContextCompat.getColor(context, R.color.bg_card)
        colorInk = ContextCompat.getColor(context, R.color.text_primary)
        colorHairline = ContextCompat.getColor(context, R.color.border_hairline)
        colorInset = ContextCompat.getColor(context, R.color.bg_inset)

        pillBgDrawable.setColor(colorBgCard)
        captionTextView.setTextColor(colorInk)
        stopBgDrawable.setColor(colorInset)
        stopBgDrawable.setStroke((1f * density).toInt().coerceAtLeast(1), colorVermilion)
        stopButton.setTextColor(colorVermilion)
        applyStateVisuals(currentState)
    }

    fun setPillState(state: PillState) {
        currentState = state
        applyStateVisuals(state)
    }

    private fun applyStateVisuals(state: PillState) {
        val c = when (state) {
            PillState.IDLE -> colorVermilion
            PillState.LISTENING -> colorVermilion
            PillState.ACTING -> colorBlue
            PillState.SPEAKING -> colorGreen
        }
        stateBadgeView.text = when (state) {
            PillState.IDLE -> "RDY"
            PillState.LISTENING -> "MIC"
            PillState.ACTING -> "RUN"
            PillState.SPEAKING -> "TTS"
        }
        stateBadgeView.setTextColor(c)
        stateBadgeBg.setColor(Color.argb(34, Color.red(c), Color.green(c), Color.blue(c)))

        val strokeColor = if (state == PillState.IDLE) {
            colorHairline
        } else {
            Color.argb(128, Color.red(c), Color.green(c), Color.blue(c))
        }
        pillBgDrawable.setStroke((1.3f * density).toInt().coerceAtLeast(1), strokeColor)
        (stateDotView.background as? GradientDrawable)?.setColor(c)
        voiceBarsView.setAccentColor(c)
        progressBar.setBackgroundColor(c)
    }

    private fun isReducedMotion(): Boolean = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

    /** Replaces current queue with fresh single-line chunks and plays them 1-by-1. */
    fun showOneLineSequence(rawText: String, forceReplay: Boolean = false) {
        val trimmed = SingleLineSubtitleSplitter.sanitizeSubtitleLine(rawText) ?: return
        val now = SystemClock.uptimeMillis()
        if (!forceReplay && trimmed.equals(lastEnqueuedRaw, ignoreCase = true) && (isPlaying || now - lastEnqueuedAtMs < 2500L)) return
        lastEnqueuedRaw = trimmed
        lastEnqueuedAtMs = now

        val chunks = SingleLineSubtitleSplitter.splitIntoLines(trimmed, maxCharsPerLine = 36)
        if (chunks.isEmpty()) return

        cancelScheduled()
        queue.clear()
        chunks.forEach { queue.addLast(it) }
        playNextChunk()
    }

    /** Shows a single immediate status line (e.g., "Haan bolo, sun raha hoon...") without stacking. */
    fun showImmediateSingleLine(line: String, durationMs: Long = 2200L) {
        val clean = SingleLineSubtitleSplitter.sanitizeSubtitleLine(line) ?: return
        val now = SystemClock.uptimeMillis()
        if (clean.equals(lastEnqueuedRaw, ignoreCase = true) && (isPlaying || now - lastEnqueuedAtMs < 2500L)) return
        lastEnqueuedRaw = clean
        lastEnqueuedAtMs = now
        cancelScheduled()
        queue.clear()
        queue.addLast(SingleLineSubtitleSplitter.SubtitleChunk(clean, durationMs.coerceIn(1100L, 4500L)))
        playNextChunk()
    }

    fun hideImmediately() {
        cancelScheduled()
        queue.clear()
        lastEnqueuedRaw = ""
        lastEnqueuedAtMs = 0L
        isPlaying = false
        voiceBarsView.setAnimating(false)
        animate().cancel()
        progressBar.animate().cancel()
        if (visibility == View.VISIBLE) {
            if (isReducedMotion()) {
                alpha = 0f
                visibility = View.GONE
                translationY = 0f
                progressBar.scaleX = 0f
            } else {
                animate()
                    .alpha(0f)
                    .translationY(-8f * density)
                    .setDuration(180L)
                    .setInterpolator(springEase)
                    .withEndAction {
                        visibility = View.GONE
                        translationY = 0f
                        progressBar.scaleX = 0f
                    }
                    .start()
            }
        }
    }

    private fun cancelScheduled() {
        activeRunnable?.let { mainHandler.removeCallbacks(it) }
        activeRunnable = null
    }

    private fun playNextChunk() {
        val chunk = queue.removeFirstOrNull()
        if (chunk == null) {
            hideImmediately()
            return
        }
        isPlaying = true
        val reducedMotion = isReducedMotion()
        voiceBarsView.setAnimating(!reducedMotion)

        val applyAndRollIn = {
            captionTextView.text = chunk.text
            visibility = View.VISIBLE
            progressBar.animate().cancel()
            progressBar.pivotX = 0f

            animate().cancel()
            if (reducedMotion) {
                alpha = 1f
                translationY = 0f
                progressBar.scaleX = 1f
            } else {
                alpha = 0f
                translationY = 8f * density
                progressBar.scaleX = 0f

                animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(220L)
                    .setInterpolator(springEase)
                    .start()

                progressBar.animate()
                    .scaleX(1f)
                    .setDuration((chunk.durationMs - 220L).coerceAtLeast(600L))
                    .setInterpolator(LinearInterpolator())
                    .start()
            }

            val nextRun = Runnable { playNextChunk() }
            activeRunnable = nextRun
            mainHandler.postDelayed(nextRun, chunk.durationMs)
        }

        if (!reducedMotion && visibility == View.VISIBLE && alpha > 0.2f) {
            animate().cancel()
            animate()
                .alpha(0f)
                .translationY(-8f * density)
                .setDuration(140L)
                .setInterpolator(springEase)
                .withEndAction { applyAndRollIn() }
                .start()
        } else {
            applyAndRollIn()
        }
    }

    private class MiniVoiceBarsView(
        context: Context,
        accentColor: Int
    ) : View(context) {
        private var running = false
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            style = Paint.Style.FILL
        }
        private val barRect = RectF()

        fun setAccentColor(colorInt: Int) {
            paint.color = colorInt
            invalidate()
        }

        fun setAnimating(enable: Boolean) {
            if (running != enable) {
                running = enable
                if (enable) postInvalidateOnAnimation() else invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val now = SystemClock.uptimeMillis()
            val barW = (w / 9.2f).coerceAtLeast(1.8f)
            val gap = barW * 0.85f
            val totalW = barW * 5f + gap * 4f
            val startX = (w - totalW) / 2f

            for (i in 0 until 5) {
                val phase = ((now + i * 115L) % 660L) / 660.0 * 2.0 * PI
                val frac = if (running) {
                    0.28f + 0.72f * (0.5f + 0.5f * sin(phase).toFloat())
                } else {
                    when (i) {
                        2 -> 0.78f
                        1, 3 -> 0.52f
                        else -> 0.34f
                    }
                }
                val bh = (h * frac).coerceAtLeast(barW)
                val x = startX + i * (barW + gap)
                val top = (h - bh) / 2f
                barRect.set(x, top, x + barW, top + bh)
                canvas.drawRoundRect(barRect, barW / 2f, barW / 2f, paint)
            }
            if (running && visibility == VISIBLE) {
                postInvalidateOnAnimation()
            }
        }
    }
}
