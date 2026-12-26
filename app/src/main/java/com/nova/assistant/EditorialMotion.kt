package com.nova.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

/**
 * Nova v23.0 Tactile Motion Edition (60/120fps):
 * 1) Spring Scale Button Press (0.94x down, crisp spring bounce back to 1.0x)
 * 2) Directional Slide + Subtle Scale + Fade Screen Transitions (Snappy or Silky feel)
 * 3) Squash-and-Stretch feedback for Companion Character & interactive tiles
 * 4) Staggered entrance animations & gliding tactile pill switches
 */
object EditorialMotion {

    private val springEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val bounceEase = OvershootInterpolator(1.25f)
    private const val TAG_SPRING_ATTACHED = 0x4E4F5641

    private fun motionScale(context: Context?): Float {
        if (context == null) return 1f
        return if (Prefs.motionFeel(context) == "silky") 1.35f else 1.0f
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attachSpringPress(view: View?, hapticsEnabled: (() -> Boolean)? = null) {
        if (view == null) return
        if (view.getTag(TAG_SPRING_ATTACHED) == true) return
        view.setTag(TAG_SPRING_ATTACHED, true)

        val animX = SpringAnimation(view, DynamicAnimation.SCALE_X, 1.0f).apply {
            spring = SpringForce(1.0f).apply {
                stiffness = SpringForce.STIFFNESS_MEDIUM
                dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
            }
        }
        val animY = SpringAnimation(view, DynamicAnimation.SCALE_Y, 1.0f).apply {
            spring = SpringForce(1.0f).apply {
                stiffness = SpringForce.STIFFNESS_MEDIUM
                dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
            }
        }

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    animX.spring.stiffness = SpringForce.STIFFNESS_HIGH
                    animX.spring.dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
                    animY.spring.stiffness = SpringForce.STIFFNESS_HIGH
                    animY.spring.dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
                    animX.animateToFinalPosition(0.935f)
                    animY.animateToFinalPosition(0.935f)
                    val doHaptic = hapticsEnabled?.invoke() ?: Prefs.tactileHaptics(v.context)
                    if (doHaptic) {
                        val flag = if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
                        v.performHapticFeedback(flag)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    animX.spring.stiffness = SpringForce.STIFFNESS_MEDIUM
                    animX.spring.dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
                    animY.spring.stiffness = SpringForce.STIFFNESS_MEDIUM
                    animY.spring.dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
                    animX.animateToFinalPosition(1.0f)
                    animY.animateToFinalPosition(1.0f)
                }
            }
            false
        }
    }

    /** Squash-and-stretch spring pop for character triggers and tactile tiles. */
    fun animateSquashBounce(view: View?) {
        if (view == null) return
        view.animate().cancel()
        view.animate()
            .scaleX(1.12f)
            .scaleY(0.88f)
            .setDuration(110L)
            .setInterpolator(springEase)
            .withEndAction {
                view.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .setDuration(260L)
                    .setInterpolator(bounceEase)
                    .start()
            }
            .start()
    }

    /** Recursively equips clickable buttons/rows inside a container with spring feedback. */
    fun applySpringPressToTree(root: View?, hapticsEnabled: (() -> Boolean)? = null) {
        if (root == null) return
        if (root.isClickable && root !is android.widget.EditText && root !is android.widget.AbsSeekBar) {
            attachSpringPress(root, hapticsEnabled)
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                applySpringPressToTree(root.getChildAt(i), hapticsEnabled)
            }
        }
    }

    /** Fluid directional slide + subtle depth scale (0.985 -> 1.0) + fade screen transition. */
    fun transitionScreens(fromView: View?, toView: View, forward: Boolean = true) {
        if (fromView === toView) {
            toView.visibility = View.VISIBLE
            toView.alpha = 1f
            toView.translationX = 0f
            toView.scaleX = 1f
            toView.scaleY = 1f
            return
        }
        val scale = motionScale(toView.context)
        val parentW = ((toView.parent as? View)?.width ?: toView.resources.displayMetrics.widthPixels).toFloat().coerceAtLeast(300f)
        val travel = parentW * 0.12f

        fromView?.let { out ->
            out.animate().cancel()
            out.animate()
                .translationX(if (forward) -travel else travel)
                .scaleX(0.985f)
                .scaleY(0.985f)
                .alpha(0f)
                .setDuration((200L * scale).toLong())
                .setInterpolator(springEase)
                .withEndAction {
                    out.visibility = View.GONE
                    out.translationX = 0f
                    out.scaleX = 1f
                    out.scaleY = 1f
                    out.alpha = 1f
                }
                .start()
        }

        toView.animate().cancel()
        toView.visibility = View.VISIBLE
        toView.alpha = 0f
        toView.scaleX = 0.985f
        toView.scaleY = 0.985f
        toView.translationX = if (forward) travel else -travel
        toView.animate()
            .translationX(0f)
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration((300L * scale).toLong())
            .setInterpolator(springEase)
            .start()
    }

    /** Subtle staggered entrance for chat messages, prompt rows, and settings cards. */
    fun animateRowEntrance(view: View, index: Int) {
        val scale = motionScale(view.context)
        view.alpha = 0f
        view.translationY = 14f * view.resources.displayMetrics.density
        view.scaleX = 0.985f
        view.scaleY = 0.985f
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay((index.coerceAtMost(8) * 34L))
            .setDuration((260L * scale).toLong())
            .setInterpolator(springEase)
            .start()
    }

    /** Updates an editorial flat pill switch (48dp x 28dp track + 20dp gliding thumb) with spring feel. */
    fun renderToggleVisual(
        context: Context,
        track: View,
        thumb: View,
        checked: Boolean,
        animate: Boolean = true
    ) {
        val density = context.resources.displayMetrics.density
        val targetTx = if (checked) 20f * density else 0f
        track.setBackgroundResource(if (checked) R.drawable.bg_segmented_active else R.drawable.bg_segmented_track)
        if (checked) {
            track.background.setTint(ContextCompat.getColor(context, R.color.nova_primary))
        } else {
            track.background.setTintList(null)
        }
        if (animate) {
            thumb.animate()
                .translationX(targetTx)
                .setDuration((190L * motionScale(context)).toLong())
                .setInterpolator(bounceEase)
                .start()
        } else {
            thumb.translationX = targetTx
        }
    }

    /** Smooth spring accordion expand/collapse + chevron rotation for Control drawers. */
    fun animateAccordion(body: View?, chevron: View?, expand: Boolean) {
        if (body == null) return
        body.animate().cancel()
        if (expand) {
            body.visibility = View.VISIBLE
            body.alpha = 0f
            body.translationY = -10f
            body.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(240L)
                .setInterpolator(springEase)
                .start()
        } else {
            body.animate()
                .alpha(0f)
                .translationY(-8f)
                .setDuration(170L)
                .setInterpolator(springEase)
                .withEndAction {
                    body.visibility = View.GONE
                    body.translationY = 0f
                }
                .start()
        }
        chevron?.animate()
            ?.rotation(if (expand) 90f else 0f)
            ?.setDuration(220L)
            ?.setInterpolator(springEase)
            ?.start()
    }
}
