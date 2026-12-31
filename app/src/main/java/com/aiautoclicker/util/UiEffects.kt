package com.aiautoclicker.util

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.LayoutTransition
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.aiautoclicker.R

/**
 * Lightweight native animation, frosted-glass blur (API 31+), and sky-blue glow helpers for Clicxy.
 */
object UiEffects {

    fun applyGoldGlow(
        tv: TextView,
        radius: Float = 16f,
        color: Int = ContextCompat.getColor(tv.context, R.color.accent_glow_pill)
    ) {
        tv.setShadowLayer(radius, 0f, 0f, color)
    }

    /**
     * Applies true frosted glass backdrop blur on Android 12+ (API 31+).
     * Older devices gracefully keep the layered translucent specular glass drawables.
     */
    fun applyFrostBlur(target: View, radiusPx: Float = 22f) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            target.setRenderEffect(
                if (radiusPx > 0f) {
                    RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                } else {
                    null
                }
            )
        }
    }

    fun clearFrostBlur(target: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            target.setRenderEffect(null)
        }
    }

    /**
     * Smooth staggered card entrance: upward glide + subtle scale-in + fade.
     */
    fun animateEntrance(vararg views: View, startDelayMs: Long = 20L) {
        val density = views.firstOrNull()?.resources?.displayMetrics?.density ?: 2f
        val offset = 18f * density
        views.forEachIndexed { idx, v ->
            v.animate().cancel()
            v.alpha = 0f
            v.translationY = offset
            v.scaleX = 0.97f
            v.scaleY = 0.97f
            v.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(startDelayMs + idx * 50L)
                .setDuration(380L)
                .setInterpolator(DecelerateInterpolator(2.0f))
                .start()
        }
    }

    fun startPulseGlow(view: View): AnimatorSet {
        val alpha = ObjectAnimator.ofFloat(view, View.ALPHA, 1f, 0.68f, 1f).apply {
            duration = 1900L
            repeatCount = ObjectAnimator.INFINITE
        }
        val sx = ObjectAnimator.ofFloat(view, View.SCALE_X, 1f, 1.035f, 1f).apply {
            duration = 1900L
            repeatCount = ObjectAnimator.INFINITE
        }
        val sy = ObjectAnimator.ofFloat(view, View.SCALE_Y, 1f, 1.035f, 1f).apply {
            duration = 1900L
            repeatCount = ObjectAnimator.INFINITE
        }
        return AnimatorSet().apply {
            playTogether(alpha, sx, sy)
            start()
        }
    }

    /**
     * Tactile spring press scale & subtle highlight on buttons/cards.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attachPressScale(vararg views: View) {
        for (v in views) {
            v.setOnTouchListener { target, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        target.animate()
                            .scaleX(0.95f)
                            .scaleY(0.95f)
                            .alpha(0.9f)
                            .setDuration(85L)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        target.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setDuration(190L)
                            .setInterpolator(OvershootInterpolator(1.8f))
                            .start()
                    }
                }
                false
            }
        }
    }

    fun enableSmoothLayout(group: ViewGroup) {
        val lt = LayoutTransition().apply {
            enableTransitionType(LayoutTransition.CHANGING)
            enableTransitionType(LayoutTransition.APPEARING)
            enableTransitionType(LayoutTransition.DISAPPEARING)
            setDuration(240L)
        }
        group.layoutTransition = lt
    }

    /**
     * Branded Dark Black & Sky Blue frosted glass opening animation (~1.15s total).
     * Expands concentric sky-blue rings, spring-pops the Clicxy reticle, fades in
     * wordmark/tagline, then smoothly unveils the dashboard underneath.
     */
    fun playOpeningAnimation(
        overlay: View,
        backdropToBlur: View?,
        logo: View,
        wordmark: View,
        tagline: View,
        ringOuter: View,
        ringInner: View,
        onRevealed: () -> Unit
    ) {
        overlay.visibility = View.VISIBLE
        overlay.alpha = 1f
        backdropToBlur?.let { applyFrostBlur(it, 26f) }

        logo.scaleX = 0.45f
        logo.scaleY = 0.45f
        logo.rotation = -24f
        logo.alpha = 0f

        wordmark.alpha = 0f
        wordmark.translationY = 26f

        tagline.alpha = 0f
        tagline.translationY = 18f

        ringInner.scaleX = 0.4f
        ringInner.scaleY = 0.4f
        ringInner.alpha = 0f

        ringOuter.scaleX = 0.35f
        ringOuter.scaleY = 0.35f
        ringOuter.alpha = 0f

        // 1. Reticle spring-pop with slight settle rotation
        logo.animate()
            .scaleX(1f)
            .scaleY(1f)
            .rotation(0f)
            .alpha(1f)
            .setStartDelay(40L)
            .setDuration(460L)
            .setInterpolator(OvershootInterpolator(1.7f))
            .start()

        // 2. Concentric sky-blue ripple rings
        ringInner.animate()
            .scaleX(1.35f)
            .scaleY(1.35f)
            .alpha(0.75f)
            .setStartDelay(90L)
            .setDuration(500L)
            .setInterpolator(DecelerateInterpolator(1.8f))
            .withEndAction {
                ringInner.animate().scaleX(1.75f).scaleY(1.75f).alpha(0f).setDuration(380L).start()
            }
            .start()

        ringOuter.animate()
            .scaleX(1.65f)
            .scaleY(1.65f)
            .alpha(0.55f)
            .setStartDelay(180L)
            .setDuration(560L)
            .setInterpolator(DecelerateInterpolator(1.8f))
            .withEndAction {
                ringOuter.animate().scaleX(2.15f).scaleY(2.15f).alpha(0f).setDuration(360L).start()
            }
            .start()

        // 3. Glowing Clicxy title & tagline glide in
        wordmark.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(220L)
            .setDuration(380L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()

        tagline.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(320L)
            .setDuration(360L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()

        // 4. Crisp zoom-fade out revealing the dashboard
        overlay.postDelayed({
            if (!overlay.isAttachedToWindow) return@postDelayed
            backdropToBlur?.let { clearFrostBlur(it) }
            overlay.animate()
                .alpha(0f)
                .scaleX(1.06f)
                .scaleY(1.06f)
                .setDuration(340L)
                .setInterpolator(AccelerateInterpolator(1.4f))
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        overlay.visibility = View.GONE
                        overlay.scaleX = 1f
                        overlay.scaleY = 1f
                        onRevealed()
                    }
                })
                .start()
        }, 1050L)
    }

    /**
     * Quick cross-fade + vertical slide when switching tutorial pages or cards.
     */
    fun animateCardSwap(view: View, fromRight: Boolean = true, applyContent: () -> Unit) {
        val dir = if (fromRight) 1f else -1f
        val d = view.resources.displayMetrics.density * 24f
        view.animate().cancel()
        view.animate()
            .alpha(0f)
            .translationX(-dir * d)
            .setDuration(140L)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                applyContent()
                view.translationX = dir * d
                view.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(220L)
                    .setInterpolator(DecelerateInterpolator(2f))
                    .start()
            }
            .start()
    }
}
