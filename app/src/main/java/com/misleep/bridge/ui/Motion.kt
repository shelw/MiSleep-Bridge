package com.misleep.bridge.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import java.util.WeakHashMap
import java.util.Locale

/**
 * Small, dependency-free motion helpers. Every helper checks the system
 * animator scale so Android's "remove animations" setting is respected.
 */
object Motion {
    private val numberAnimators = WeakHashMap<TextView, ValueAnimator>()
    private val expandAnimators = WeakHashMap<View, ValueAnimator>()
    private val expandTargets = WeakHashMap<View, Boolean>()

    fun reducedMotion(context: Context): Boolean {
        return try {
            val animatorScale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
            val transitionScale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.TRANSITION_ANIMATION_SCALE,
                1f
            )
            if (Build.VERSION.SDK_INT >= 26) {
                !ValueAnimator.areAnimatorsEnabled() || animatorScale == 0f || transitionScale == 0f
            } else {
                animatorScale == 0f || transitionScale == 0f
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun fadeIn(view: View, context: Context, durationMs: Long = 220L, offsetY: Float = 0f) {
        if (reducedMotion(context)) {
            view.alpha = 1f
            view.translationY = 0f
            return
        }
        view.alpha = 0f
        view.translationY = offsetY
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(durationMs)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun pressFeedback(view: View, context: Context) {
        if (reducedMotion(context)) return
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            }
            false
        }
    }

    fun animateNumber(
        textView: TextView,
        from: Int,
        to: Int,
        context: Context,
        suffix: String = ""
    ) {
        numberAnimators.remove(textView)?.cancel()
        if (reducedMotion(context) || from == to) {
            textView.text = "$to$suffix"
            return
        }
        val animator = ValueAnimator.ofInt(from, to)
        animator.duration = 360L
        animator.interpolator = DecelerateInterpolator()
        animator.addUpdateListener {
            val value = it.animatedValue as Int
            textView.text = String.format(Locale.US, "%d%s", value, suffix)
        }
        animator.start()
        numberAnimators[textView] = animator
    }

    /**
     * Expands or collapses a view with a height animation. Used for
     * card-style detail sections; no-op instant toggle when reduced motion
     * is enabled.
     */
    fun toggleExpand(view: View, expanded: Boolean, context: Context) {
        expandAnimators.remove(view)?.cancel()
        if (reducedMotion(context)) {
            expandTargets[view] = expanded
            view.visibility = if (expanded) View.VISIBLE else View.GONE
            view.layoutParams = view.layoutParams.apply {
                height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            view.requestLayout()
            return
        }
        val previousTarget = expandTargets[view]
        expandTargets[view] = expanded
        if (expanded) {
            if (previousTarget == true && view.visibility == View.VISIBLE) return
            val width = view.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
            view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val targetHeight = view.measuredHeight.coerceAtLeast(0)
            val startHeight = view.height.coerceAtLeast(0)
            view.visibility = View.VISIBLE
            val animator = ValueAnimator.ofInt(startHeight, targetHeight).apply { duration = 260L }
            animator.addUpdateListener {
                view.layoutParams = view.layoutParams.apply { height = it.animatedValue as Int }
                view.requestLayout()
            }
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (expandTargets[view] != true) return
                    view.layoutParams = view.layoutParams.apply {
                        height = ViewGroup.LayoutParams.WRAP_CONTENT
                    }
                    view.requestLayout()
                }
            })
            animator.start()
            expandAnimators[view] = animator
        } else {
            if (view.visibility != View.VISIBLE) return
            val startHeight = view.height
            val animator = ValueAnimator.ofInt(startHeight, 0).apply { duration = 220L }
            animator.addUpdateListener {
                view.layoutParams = view.layoutParams.apply { height = it.animatedValue as Int }
                view.requestLayout()
            }
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (expandTargets[view] != false) return
                    view.visibility = View.GONE
                    view.layoutParams = view.layoutParams.apply {
                        height = ViewGroup.LayoutParams.WRAP_CONTENT
                    }
                    view.requestLayout()
                }
            })
            animator.start()
            expandAnimators[view] = animator
        }
    }
}
