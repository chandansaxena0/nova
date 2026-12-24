package com.nova.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

/**
 * Tactile 60/120fps motion system matching Nova Editorial System specifications:
 * 1) Spring Scale Button Press (0.95x down, smooth spring bounce back to 1.0x)
 * 2) Smooth Slide + Fade Screen Transitions (260ms cubic-bezier(0.2, 0, 0, 1))
 * 3) Gliding 150ms pill switches & staggered list entrance animations
 */
object EditorialMotion {

    private val editorialInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    private const val TAG_SPRING_ATTACHED = 0x4E4F5641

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
                    animX.animateToFinalPosition(0.96f)
                    animY.animateToFinalPosition(0.96f)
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

    /** Recursively equips clickable buttons/rows inside a container with 0.95x spring feedback. */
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

    /** Smooth horizontal slide + opacity fade between two full-screen editorial views (260ms). */
    fun transitionScreens(fromView: View?, toView: View, forward: Boolean = true) {
        if (fromView === toView) {
            toView.visibility = View.VISIBLE
            toView.alpha = 1f
            toView.translationX = 0f
            return
        }
        val parentW = ((toView.parent as? View)?.width ?: toView.resources.displayMetrics.widthPixels).toFloat().coerceAtLeast(300f)
        val travel = parentW * 0.14f

        fromView?.let { out ->
            out.animate().cancel()
            out.animate()
                .translationX(if (forward) -travel else travel)
                .alpha(0f)
                .setDuration(180L)
                .setInterpolator(editorialInterpolator)
                .withEndAction {
                    out.visibility = View.GONE
                    out.translationX = 0f
                    out.alpha = 1f
                }
                .start()
        }

        toView.animate().cancel()
        toView.visibility = View.VISIBLE
        toView.alpha = 0f
        toView.translationX = if (forward) travel else -travel
        toView.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(260L)
            .setInterpolator(editorialInterpolator)
            .start()
    }

    /** Subtle staggered entrance for chat messages, prompt rows, and history items. */
    fun animateRowEntrance(view: View, index: Int) {
        view.alpha = 0f
        view.translationY = 14f * view.resources.displayMetrics.density
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay((index.coerceAtMost(8) * 28L))
            .setDuration(220L)
            .setInterpolator(editorialInterpolator)
            .start()
    }

    /** Updates an editorial flat pill switch (48dp x 28dp track + 20dp gliding thumb) with 150ms smoothness. */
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
                .setDuration(150L)
                .setInterpolator(editorialInterpolator)
                .start()
        } else {
            thumb.translationX = targetTx
        }
    }

    /** Smoothly animates composer Send button presence/scale as user types. */
    fun attachComposerMorph(input: android.widget.EditText, sendBtn: View) {
        fun updateVisual(hasText: Boolean) {
            val targetAlpha = if (hasText) 1.0f else 0.72f
            val targetScale = if (hasText) 1.0f else 0.92f
            sendBtn.animate()
                .alpha(targetAlpha)
                .scaleX(targetScale)
                .scaleY(targetScale)
                .setDuration(140L)
                .setInterpolator(editorialInterpolator)
                .start()
        }
        updateVisual(!input.text.isNullOrBlank())
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateVisual(!s.isNullOrBlank())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
    }
}
