package com.nova.assistant

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.sin

/**
 * Nova v23.0 Single-Line Kinetic Subtitle Pill.
 * Guarantees strictly 1 line on screen at any instant: old line rolls out cleanly
 * before the next single line enters, accompanied by 3 tiny voice bars and a
 * bottom hairline timer bar. Auto-fades to GONE when finished.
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
        runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, R.font.jetbrains_mono) }.getOrNull()
            ?: Typeface.MONOSPACE

    private val stateDotView: View
    private val voiceBarsView: MiniVoiceBarsView
    private val captionTextView: TextView
    private val stopButton: TextView
    private val progressBar: View
    private val contentRow: LinearLayout

    var onStopClick: (() -> Unit)? = null

    private val queue = ArrayDeque<SingleLineSubtitleSplitter.SubtitleChunk>()
    private var lastEnqueuedRaw: String = ""
    private var lastEnqueuedAtMs: Long = 0L
    private var isPlaying: Boolean = false
    private var activeRunnable: Runnable? = null

    private val colorVermilion = androidx.core.content.ContextCompat.getColor(context, R.color.accent_vermilion)
    private val colorBlue = androidx.core.content.ContextCompat.getColor(context, R.color.signal_blue)
    private val colorGreen = androidx.core.content.ContextCompat.getColor(context, R.color.signal_green)

    init {
        val bgColor = androidx.core.content.ContextCompat.getColor(context, R.color.bg_card)
        val inkColor = androidx.core.content.ContextCompat.getColor(context, R.color.text_primary)
        val strokeColor = androidx.core.content.ContextCompat.getColor(context, R.color.border_hairline)
        val insetBg = androidx.core.content.ContextCompat.getColor(context, R.color.bg_inset)

        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f * density
            setColor(bgColor)
            setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
        }
        elevation = 8f * density
        clipToOutline = true
        visibility = View.GONE
        alpha = 0f

        stateDotView = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(colorVermilion)
            }
            layoutParams = LinearLayout.LayoutParams(
                (7 * density).toInt(),
                (7 * density).toInt()
            ).apply {
                marginEnd = (7 * density).toInt()
            }
        }

        voiceBarsView = MiniVoiceBarsView(context, colorVermilion).apply {
            layoutParams = LinearLayout.LayoutParams(
                (14 * density).toInt(),
                (12 * density).toInt()
            ).apply {
                marginEnd = (7 * density).toInt()
            }
        }

        captionTextView = TextView(context).apply {
            setTextColor(inkColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (188 * density).toInt()
        }

        stopButton = TextView(context).apply {
            text = "STOP"
            setTextColor(colorVermilion)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTypeface(monoFont, Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = (44 * density).toInt()
            minHeight = (26 * density).toInt()
            setPadding((9 * density).toInt(), (4 * density).toInt(), (9 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f * density
                setColor(insetBg)
                setStroke((1f * density).toInt().coerceAtLeast(1), colorVermilion)
            }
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
                (7 * density).toInt(),
                (8 * density).toInt(),
                (8 * density).toInt()
            )
            addView(stateDotView)
            addView(voiceBarsView)
            addView(captionTextView)
            addView(stopButton)
        }

        progressBar = View(context).apply {
            setBackgroundColor(colorVermilion)
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                (1.8f * density).toInt().coerceAtLeast(2),
                Gravity.BOTTOM
            ).apply {
                marginStart = (14 * density).toInt()
                marginEnd = (14 * density).toInt()
                bottomMargin = (2 * density).toInt()
            }
            pivotX = 0f
            scaleX = 0f
        }

        addView(contentRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(progressBar)
    }

    fun setPillState(state: PillState) {
        val c = when (state) {
            PillState.IDLE -> colorVermilion
            PillState.LISTENING -> colorVermilion
            PillState.ACTING -> colorBlue
            PillState.SPEAKING -> colorGreen
        }
        (stateDotView.background as? GradientDrawable)?.setColor(c)
        voiceBarsView.setAccentColor(c)
        progressBar.setBackgroundColor(c)
    }

    private fun isDarkTheme(): Boolean {
        val uiMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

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
        voiceBarsView.setAnimating(true)

        val applyAndRollIn = {
            captionTextView.text = chunk.text
            visibility = View.VISIBLE
            alpha = 0f
            translationY = 8f * density
            progressBar.animate().cancel()
            progressBar.pivotX = 0f
            progressBar.scaleX = 0f

            animate().cancel()
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(240L)
                .setInterpolator(springEase)
                .start()

            progressBar.animate()
                .scaleX(1f)
                .setDuration((chunk.durationMs - 220L).coerceAtLeast(600L))
                .setInterpolator(LinearInterpolator())
                .start()

            val nextRun = Runnable { playNextChunk() }
            activeRunnable = nextRun
            mainHandler.postDelayed(nextRun, chunk.durationMs)
        }

        if (visibility == View.VISIBLE && alpha > 0.2f) {
            animate().cancel()
            animate()
                .alpha(0f)
                .translationY(-8f * density)
                .setDuration(150L)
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
            val barW = (w / 5.5f).coerceAtLeast(2f)
            val gap = barW * 0.9f
            val totalW = barW * 3f + gap * 2f
            val startX = (w - totalW) / 2f

            for (i in 0 until 3) {
                val phase = ((now + i * 160L) % 720L) / 720.0 * 2.0 * PI
                val frac = if (running) 0.32f + 0.68f * (0.5f + 0.5f * sin(phase).toFloat()) else 0.35f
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
