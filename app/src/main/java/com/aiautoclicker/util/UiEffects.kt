package com.aiautoclicker.util

import android.animation.AnimatorSet
import android.animation.LayoutTransition
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.TextView

/**
 * Lightweight native animation & gold-glow helpers for a clean, fluid Cliski UI.
 */
object UiEffects {

    fun applyGoldGlow(
        tv: TextView,
        radius: Float = 14f,
        color: Int = androidx.core.content.ContextCompat.getColor(tv.context, com.aiautoclicker.R.color.accent_glow_pill)
    ) {
        tv.setShadowLayer(radius, 0f, 0f, color)
    }

    fun animateEntrance(vararg views: View, startDelayMs: Long = 30L) {
        val density = views.firstOrNull()?.resources?.displayMetrics?.density ?: 2f
        val offset = 16f * density
        views.forEachIndexed { idx, v ->
            v.alpha = 0f
            v.translationY = offset
            v.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(startDelayMs + idx * 45L)
                .setDuration(320L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }
    }

    fun startPulseGlow(view: View): AnimatorSet {
        val a = ObjectAnimator.ofFloat(view, View.ALPHA, 1f, 0.62f, 1f).apply {
            duration = 1600L
            repeatCount = ObjectAnimator.INFINITE
        }
        return AnimatorSet().apply {
            play(a)
            start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attachPressScale(vararg views: View) {
        for (v in views) {
            v.setOnTouchListener { target, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        target.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90L).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        target.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                    }
                }
                false
            }
        }
    }

    fun enableSmoothLayout(group: ViewGroup) {
        val lt = LayoutTransition().apply {
            enableTransitionType(LayoutTransition.CHANGING)
            setDuration(220L)
        }
        group.layoutTransition = lt
    }
}
