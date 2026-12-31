package com.aiautoclicker.ui

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.aiautoclicker.R
import com.aiautoclicker.util.DisplayHelper
import com.aiautoclicker.util.UiEffects

/**
 * Interactive Welcome & Full Feature Tutorial for Clicxy.
 * Covers every feature and practical workflow with an always-visible Skip button.
 */
class OnboardingHelper(
    private val overlay: View,
    private val backdropToBlur: View?,
    private val onFinished: () -> Unit
) {

    data class TutorialStep(
        val badge: String,
        val iconRes: Int,
        val title: String,
        val summary: String,
        val bullets: List<Pair<String, String>>
    )

    private val steps = listOf(
        TutorialStep(
            badge = "WELCOME",
            iconRes = R.drawable.ic_launcher_fg,
            title = "Welcome to Clicxy",
            summary = "Your all-in-one automation & ad-guard studio in Dark Black & Sky Blue glass — built to be fast, smart, and effortless.",
            bullets = listOf(
                "Auto Clicker" to "OCR text matching, fixed tap points, and multi-step macros.",
                "Smart Ad Skipper" to "Closes video, multi-step, and Play Store overlay ads automatically.",
                "Free Gemini AI" to "Optional AI vision & plain-English macro creator (₹0 free tier).",
                "One Unified App" to "Everything shares one screen capture and one Accessibility service."
            )
        ),
        TutorialStep(
            badge = "STEP 1 • SETUP",
            iconRes = R.drawable.ic_accessibility,
            title = "Quick Permission Setup",
            summary = "Use the 4-chip status strip at the top of the home screen to get blue lights in under a minute.",
            bullets = listOf(
                "Access" to "Tap to open Accessibility Settings and enable 'Clicxy' under Installed apps.",
                "Overlay" to "Allows the floating menu, tap markers, and Ad Monitor over other apps.",
                "Capture" to "Shares one local screen stream for OCR, Ad Skip, and optional AI.",
                "Battery Keep-Alive" to "Disables battery throttling so Clicxy doesn't stop in the background."
            )
        ),
        TutorialStep(
            badge = "STEP 2 • AD-GUARD",
            iconRes = R.drawable.ic_skip,
            title = "3-Way Run Mode & Auto-Return",
            summary = "Pick how Clicxy behaves under the Modes card — zero conflicts between clicking and ad skipping.",
            bullets = listOf(
                "Clicker Only" to "Runs auto-clicking/macros only; Ad Skipper stays completely off.",
                "Skipper Only" to "Watches quietly and skips ads automatically without auto-clicking.",
                "Both (Auto-Switch)" to "Clicker runs normally. When an ad appears, clicking pauses, Ad Skipper closes it, and clicking resumes!",
                "Play Store Guard" to "If an ad sends you to the Play Store, Clicxy automatically presses Back or returns to your app."
            )
        ),
        TutorialStep(
            badge = "STEP 3 • ENGINES",
            iconRes = R.drawable.ic_area,
            title = "Smart Clicking Engines",
            summary = "Switch between 3 precision engines depending on the app or game you are automating.",
            bullets = listOf(
                "OCR Match" to "Draw a Target Area with 'Select Area' and set text to tap whenever it appears.",
                "Macro Mode" to "Record or build ordered tap/swipe/wait loops. Every fixed tap point has a red × button to remove anytime.",
                "AI Smart Click" to "Give a goal (e.g. 'Tap Claim') — Clicxy finds it fast using Gemini Vision.",
                "Fast-Tap Cache" to "Static repeating buttons ('Next', 'OK', 'Claim') are cached locally so repeat taps happen in ~150ms with zero API delay!"
            )
        ),
        TutorialStep(
            badge = "STEP 4 • FREE AI",
            iconRes = R.drawable.ic_macro,
            title = "Free AI Vision & Macro Creator",
            summary = "Clicxy uses Google AI Studio's free tier (no card required). AI is only called when offline detection is unsure.",
            bullets = listOf(
                "Setup Key" to "Get a free key at aistudio.google.com, paste it in Settings → Free AI Vision, and tap Test.",
                "Offline-First Ads" to "Normal ads skip instantly offline with 0 AI calls. Gemini only verifies tricky or Play Store overlay ads.",
                "AI Macro Creator" to "Open Macro Settings → AI Create, type what you want in plain English, and Clicxy generates the macro.",
                "Speed Control" to "Adjust AI cooldown down to 1s (fastest) and set a daily free-tier safety limit in Settings."
            )
        ),
        TutorialStep(
            badge = "STEP 5 • OVERLAY",
            iconRes = R.drawable.ic_settings,
            title = "Floating Menu & Ad Monitor",
            summary = "Tap 'Enable Menu' to bring up the sleek frosted sky-blue toolbar — compact, resizable, and animated.",
            bullets = listOf(
                "Hide & Unhide" to "Tap Hide to smoothly collapse into a glowing sky-blue bubble; tap the bubble to spring-expand back.",
                "Resize & Layouts" to "Tap 1C / 2C / 3C / RW to switch layouts, or drag the ◢ corner to resize (60%–145%).",
                "Reorder Buttons" to "Long-press any toolbar button and drag it to swap slots however you like.",
                "AD MONITOR" to "Drag/collapse the live status card anytime. Quick buttons: SKIP, TEST, PAUSE, and LOG."
            )
        ),
        TutorialStep(
            badge = "ALL SET",
            iconRes = R.drawable.ic_check,
            title = "You're Ready to Start!",
            summary = "Follow this quick 3-step loop whenever you launch an app or game:",
            bullets = listOf(
                "1. Choose Mode" to "Select Clicker Only, Skipper Only, or Both (Auto-Switch).",
                "2. Tap Enable Menu" to "The floating menu stays tucked neatly out of your way until you tap Play.",
                "3. Need Help Later?" to "Tap the '?' button in the top-right header (or inside Settings) anytime to replay this guide.",
                "Privacy First" to "Banking, UPI, OTP, password, and Settings screens are blocked from AI & taps."
            )
        )
    )

    private var index = 0

    private val card: View = overlay.findViewById(R.id.onboardingCard)
    private val pageContainer: View = overlay.findViewById(R.id.tutorialPageContainer)
    private val tvBadge: TextView = overlay.findViewById(R.id.tvTutorialBadge)
    private val ivIcon: ImageView = overlay.findViewById(R.id.ivTutorialIcon)
    private val tvTitle: TextView = overlay.findViewById(R.id.tvTutorialTitle)
    private val tvSummary: TextView = overlay.findViewById(R.id.tvTutorialSummary)
    private val bulletsBox: LinearLayout = overlay.findViewById(R.id.tutorialBullets)
    private val dotsBox: LinearLayout = overlay.findViewById(R.id.tutorialDots)
    private val btnSkip: TextView = overlay.findViewById(R.id.btnTutorialSkip)
    private val btnBack: TextView = overlay.findViewById(R.id.btnTutorialBack)
    private val btnNext: TextView = overlay.findViewById(R.id.btnTutorialNext)

    init {
        UiEffects.attachPressScale(btnSkip, btnBack, btnNext)

        btnSkip.setOnClickListener { dismiss() }
        btnBack.setOnClickListener {
            if (index > 0) {
                index--
                UiEffects.animateCardSwap(pageContainer, fromRight = false) { render() }
            }
        }
        btnNext.setOnClickListener {
            if (index < steps.lastIndex) {
                index++
                UiEffects.animateCardSwap(pageContainer, fromRight = true) { render() }
            } else {
                dismiss()
            }
        }
    }

    fun show(startIndex: Int = 0) {
        index = startIndex.coerceIn(0, steps.lastIndex)
        render()
        backdropToBlur?.let { UiEffects.applyFrostBlur(it, 18f) }
        overlay.visibility = View.VISIBLE
        overlay.alpha = 0f
        card.scaleX = 0.88f
        card.scaleY = 0.88f
        card.translationY = DisplayHelper.dpToPx(overlay.context, 24f).toFloat()

        overlay.animate().alpha(1f).setDuration(240L).start()
        card.animate()
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(360L)
            .setInterpolator(OvershootInterpolator(1.25f))
            .start()
    }

    fun dismiss() {
        backdropToBlur?.let { UiEffects.clearFrostBlur(it) }
        card.animate()
            .scaleX(0.92f)
            .scaleY(0.92f)
            .alpha(0f)
            .setDuration(190L)
            .start()
        overlay.animate()
            .alpha(0f)
            .setDuration(210L)
            .withEndAction {
                overlay.visibility = View.GONE
                card.alpha = 1f
                card.scaleX = 1f
                card.scaleY = 1f
                onFinished()
            }
            .start()
    }

    private fun render() {
        val ctx = overlay.context
        val step = steps[index]
        tvBadge.text = "${step.badge} • ${index + 1} / ${steps.size}"
        ivIcon.setImageResource(step.iconRes)
        tvTitle.text = step.title
        tvSummary.text = step.summary

        bulletsBox.removeAllViews()
        step.bullets.forEachIndexed { bIdx, (label, desc) ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                setPadding(
                    0,
                    if (bIdx == 0) 0 else DisplayHelper.dpToPx(ctx, 8f),
                    0,
                    0
                )
            }
            val dot = TextView(ctx).apply {
                text = "◆"
                textSize = 10f
                setTextColor(ContextCompat.getColor(ctx, R.color.gold_bright))
                setPadding(0, DisplayHelper.dpToPx(ctx, 2f), DisplayHelper.dpToPx(ctx, 8f), 0)
            }
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvHead = TextView(ctx).apply {
                text = label
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ContextCompat.getColor(ctx, R.color.gold_bright))
            }
            val tvBody = TextView(ctx).apply {
                text = desc
                textSize = 11.5f
                setLineSpacing(2f, 1.0f)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }
            col.addView(tvHead)
            col.addView(tvBody)
            row.addView(dot)
            row.addView(col)
            bulletsBox.addView(row)
        }

        dotsBox.removeAllViews()
        val dotSize = DisplayHelper.dpToPx(ctx, 7f)
        val activeW = DisplayHelper.dpToPx(ctx, 22f)
        val margin = DisplayHelper.dpToPx(ctx, 4f)
        val bright = ContextCompat.getColor(ctx, R.color.gold_bright)
        val dim = ContextCompat.getColor(ctx, R.color.border_subtle)
        for (i in steps.indices) {
            val dot = View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dotSize.toFloat()
                    setColor(if (i == index) bright else dim)
                }
                layoutParams = LinearLayout.LayoutParams(
                    if (i == index) activeW else dotSize,
                    dotSize
                ).apply {
                    leftMargin = margin
                    rightMargin = margin
                }
            }
            dotsBox.addView(dot)
        }

        btnBack.visibility = if (index == 0) View.INVISIBLE else View.VISIBLE
        btnBack.isEnabled = index > 0
        btnNext.text = if (index == steps.lastIndex) "Start Clicxy ✓" else "Next →"
    }
}
