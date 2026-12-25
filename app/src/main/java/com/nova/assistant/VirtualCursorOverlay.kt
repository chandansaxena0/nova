package com.nova.assistant

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Skydive-style crisp white pointer cursor overlay (Nova v20.0 Ultimate):
 * - Non-touchable transparent full-screen overlay drawing a smooth white pointer arrow
 *   with subtle dark contrast border & drop shadow + white tap ripple.
 * - Glides smoothly (240ms cubic-out) before executing accessibility taps/swipes.
 */
class VirtualCursorOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        const val AUTO_HIDE_AFTER_ACTION_MS = 500L
        private const val HARD_WATCHDOG_MS = 850L
    }

    private var cursorX: Float = -1f
    private var cursorY: Float = -1f
    private var cursorVisible: Boolean = false
    private var rippleRadius: Float = 0f
    private var rippleAlpha: Float = 0f
    private var swipeTailX: Float = -1f
    private var swipeTailY: Float = -1f

    private var moveAnimator: ValueAnimator? = null
    private var rippleAnimator: ValueAnimator? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pointerPath = Path()

    private val hideRunnable = Runnable {
        cursorVisible = false
        rippleAlpha = 0f
        swipeTailX = -1f
        swipeTailY = -1f
        visibility = INVISIBLE
        invalidate()
    }

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55000000
        style = Paint.Style.FILL
    }

    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEE111827.toInt()
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
    }

    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private fun ensureInitialPosition() {
        if (cursorX < 0f || cursorY < 0f) {
            val dm = resources.displayMetrics
            cursorX = dm.widthPixels * 0.5f
            cursorY = dm.heightPixels * 0.55f
        }
    }

    fun glideAndClick(x: Float, y: Float, onArrived: () -> Unit = {}) {
        mainHandler.post {
            mainHandler.removeCallbacks(hideRunnable)
            ensureInitialPosition()
            moveAnimator?.cancel()
            swipeTailX = -1f
            swipeTailY = -1f
            cursorVisible = true
            visibility = VISIBLE
            // Hard watchdog guarantees cursor hides even if system animations are disabled or cancelled
            mainHandler.postDelayed(hideRunnable, HARD_WATCHDOG_MS)

            val startX = cursorX
            val startY = cursorY
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 240L
                interpolator = DecelerateInterpolator(2.2f)
                addUpdateListener { va ->
                    val f = va.animatedFraction
                    cursorX = startX + (x - startX) * f
                    cursorY = startY + (y - startY) * f
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        cursorX = x
                        cursorY = y
                        playTapRipple()
                        onArrived()
                        mainHandler.removeCallbacks(hideRunnable)
                        mainHandler.postDelayed(hideRunnable, AUTO_HIDE_AFTER_ACTION_MS)
                    }
                })
            }
            moveAnimator = anim
            anim.start()
        }
    }

    fun glideAndSwipe(x1: Float, y1: Float, x2: Float, y2: Float, onDone: () -> Unit = {}) {
        mainHandler.post {
            mainHandler.removeCallbacks(hideRunnable)
            moveAnimator?.cancel()
            cursorVisible = true
            visibility = VISIBLE
            cursorX = x1
            cursorY = y1
            swipeTailX = x1
            swipeTailY = y1
            mainHandler.postDelayed(hideRunnable, HARD_WATCHDOG_MS)

            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 240L
                interpolator = DecelerateInterpolator(2.0f)
                addUpdateListener { va ->
                    val f = va.animatedFraction
                    cursorX = x1 + (x2 - x1) * f
                    cursorY = y1 + (y2 - y1) * f
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        swipeTailX = -1f
                        swipeTailY = -1f
                        invalidate()
                        onDone()
                        mainHandler.removeCallbacks(hideRunnable)
                        mainHandler.postDelayed(hideRunnable, AUTO_HIDE_AFTER_ACTION_MS)
                    }
                })
            }
            moveAnimator = anim
            anim.start()
        }
    }

    private fun playTapRipple() {
        rippleAnimator?.cancel()
        val density = resources.displayMetrics.density
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener { va ->
                val f = va.animatedFraction
                rippleRadius = (8f + 26f * f) * density
                rippleAlpha = (1f - f).coerceIn(0f, 1f)
                invalidate()
            }
        }
        rippleAnimator = anim
        anim.start()
    }

    fun hide() {
        mainHandler.post {
            mainHandler.removeCallbacks(hideRunnable)
            moveAnimator?.cancel()
            rippleAnimator?.cancel()
            cursorVisible = false
            rippleAlpha = 0f
            swipeTailX = -1f
            swipeTailY = -1f
            visibility = INVISIBLE
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacksAndMessages(null)
        moveAnimator?.cancel()
        rippleAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (!cursorVisible || cursorX < 0f || cursorY < 0f) return
        val density = resources.displayMetrics.density

        if (swipeTailX >= 0f && swipeTailY >= 0f) {
            trailPaint.strokeWidth = 3f * density
            canvas.drawLine(swipeTailX, swipeTailY, cursorX, cursorY, trailPaint)
        }

        if (rippleAlpha > 0.01f && rippleRadius > 0f) {
            ripplePaint.strokeWidth = 2.4f * density
            ripplePaint.alpha = (230 * rippleAlpha).toInt().coerceIn(0, 255)
            canvas.drawCircle(cursorX, cursorY, rippleRadius, ripplePaint)
        }

        // White mouse-style pointer arrow anchored with tip at (cursorX, cursorY)
        val s = 1.0f * density
        fun buildArrow(ox: Float, oy: Float) {
            pointerPath.reset()
            pointerPath.moveTo(ox, oy)
            pointerPath.lineTo(ox, oy + 24f * s)
            pointerPath.lineTo(ox + 6.5f * s, oy + 18.5f * s)
            pointerPath.lineTo(ox + 11.5f * s, oy + 28f * s)
            pointerPath.lineTo(ox + 15f * s, oy + 26.2f * s)
            pointerPath.lineTo(ox + 10f * s, oy + 16.8f * s)
            pointerPath.lineTo(ox + 18.5f * s, oy + 16.2f * s)
            pointerPath.close()
        }

        buildArrow(cursorX + 1.8f * s, cursorY + 2.4f * s)
        canvas.drawPath(pointerPath, shadowPaint)

        buildArrow(cursorX, cursorY)
        outlinePaint.strokeWidth = 2.2f * s
        canvas.drawPath(pointerPath, fillPaint)
        canvas.drawPath(pointerPath, outlinePaint)
    }
}
