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
 * Beginner-friendly Interactive User Manual for Clicxy-AI-autoclicker.
 * Written in plain, everyday words so even a first-time user can master every feature.
 * Always keeps a Skip button visible and can be reopened anytime from '?' in the header.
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
            title = "Welcome to Clicxy!",
            summary = "Clicxy taps buttons for you, plays repeatable routines, and skips ads automatically. This short guide explains every button in simple words — or tap Skip anytime.",
            bullets = listOf(
                "What it can do" to "Auto-click words, saved spots, or icons — and skip annoying video or overlay ads.",
                "Pick Your Language" to "Tap the '🌐 EN' button in the top-right corner of the home screen to switch between 10 languages.",
                "Quiet Alerts (In-App Only)" to "Clicxy does not fill your phone's notification bar with popups. All alerts appear in the bell icon (🔔) inside the app.",
                "Every Tool Has ON/OFF" to "Turn on only the tools you actually want — keep everything else switched off."
            )
        ),
        TutorialStep(
            badge = "STEP 1 • STARTUP",
            iconRes = R.drawable.ic_accessibility,
            title = "Turn On 3 Simple Permissions",
            summary = "Before Clicxy can tap or read the screen, look at the 4 small boxes at the top of the home screen and turn them green:",
            bullets = listOf(
                "1. Access (Accessibility)" to "Tap 'Access' → open Installed Apps → turn ON 'Clicxy-AI-autoclicker'. This lets Clicxy tap buttons for you.",
                "2. Overlay" to "Tap 'Overlay' → allow 'Display over other apps'. This shows the tiny floating control bar on top of games or apps.",
                "3. Capture" to "Tap 'Capture' → press 'Start Now' when asked. Clicxy reads your screen on your phone only — nothing is uploaded.",
                "Battery Keep-Alive" to "Tap this once so your phone does not put Clicxy to sleep while you are using another app."
            )
        ),
        TutorialStep(
            badge = "STEP 2 • SAFETY",
            iconRes = R.drawable.ic_accessibility,
            title = "Accessibility Protection & Full Close",
            summary = "Clicxy is built to stop immediately when you close it or when something changes unexpectedly.",
            bullets = listOf(
                "Close From Recent Apps = Full Stop" to "When you swipe Clicxy away from your phone's Recent Apps list, every clicker, overlay, screen capture, AND Accessibility automatically turns OFF.",
                "Next Time You Open Clicxy" to "Just turn Accessibility back ON before starting a new session. Pressing the Home button keeps Clicxy running normally while you play.",
                "If Accessibility Turns Off" to "All taps stop right away and Clicxy shows a warning inside the app (🔔). You can turn this protection ON/OFF inside Recovery.",
                "Privacy Block" to "Clicxy refuses to tap passwords, UPI, banking, or payment screens automatically."
            )
        ),
        TutorialStep(
            badge = "STEP 3 • AD SKIPPER",
            iconRes = R.drawable.ic_skip,
            title = "Choose Your Run Mode",
            summary = "In the middle card, pick one of the 3 buttons so the Clicker and Ad Skipper never fight each other:",
            bullets = listOf(
                "Clicker Only" to "Only taps buttons or runs your macro. The Ad Skipper stays completely off.",
                "Skipper Only" to "Only watches for ads and closes them (even multi-step and Play Store overlay ads).",
                "Both (Auto-Switch)" to "Best for most apps! Your clicker runs normally — the moment an ad shows up, clicking pauses, the Ad Skipper closes the ad, and clicking resumes.",
                "Play Store Return" to "If an ad accidentally opens the Play Store, Clicxy automatically goes back to your app."
            )
        ),
        TutorialStep(
            badge = "STEP 4 • CLICKING",
            iconRes = R.drawable.ic_area,
            title = "3 Easy Clicking Styles",
            summary = "Pick how Clicxy should decide what to tap:",
            bullets = listOf(
                "OCR (Find Words)" to "Tap 'Select Area', drag the 4 corners around a button, type the word (like 'Next'), and Clicxy taps whenever that word appears.",
                "Macro (Saved Steps)" to "Tap fixed spots, long-press, swipe, or wait in exact order. Every spot on screen has a red × button if you want to remove it.",
                "AI Smart (Understand Screen)" to "Tell Clicxy what you want in plain words — for example, 'Tap Add Bonus' or 'Tap the Gift Box'.",
                "Fast-Tap Speed" to "Once Clicxy finds a repeating button, it remembers its spot locally so future taps happen fast without waiting for AI!"
            )
        ),
        TutorialStep(
            badge = "STEP 5 • AI GOALS",
            iconRes = R.drawable.ic_macro,
            title = "Save Multiple AI Smart Goals",
            summary = "You no longer need to erase one AI command just to write another! Save as many presets as you like.",
            bullets = listOf(
                "How to Save a Goal" to "Select 'AI Smart', type your command in the box, then tap '+ Save Goal' and give it a short name like 'Gift Box' or 'Add Bonus'.",
                "Switch in 1 Tap" to "Your saved list appears right below the box. Tap any saved goal to activate it right away (the active one lights up blue).",
                "Edit or Delete" to "Tap the pencil icon to rename or change a goal, or the trash icon to delete just that one goal.",
                "Free AI Key (Optional)" to "Get a free Gemini key at aistudio.google.com, paste it in Settings → Free AI Vision, and tap Test. Normal ads still skip offline with 0 AI calls!"
            )
        ),
        TutorialStep(
            badge = "STEP 6 • SMART AUTO",
            iconRes = R.drawable.ic_play,
            title = "Smart Automation (Plain English)",
            summary = "Open 'Smart Auto' in the Smart Automation Hub to build a multi-step job just by typing a sentence.",
            bullets = listOf(
                "Example Sentence" to "\"When the Next button appears, click it and wait until Done appears. Repeat 3 times.\"",
                "Preview First" to "Clicxy turns your sentence into clear steps (Monitor → Detect → Verify → Click → Wait). It never runs blindly!",
                "Edit Any Step" to "Change text, timing, or remove a step before running — or tap 'Save as Macro' to reuse it anytime.",
                "No Paid API Needed" to "A built-in offline parser handles common sentences right on your phone without internet."
            )
        ),
        TutorialStep(
            badge = "STEP 7 • TRACKING",
            iconRes = R.drawable.ic_area,
            title = "Dynamic Tracking (Moving Buttons)",
            summary = "Open 'Tracking' when a button moves around the screen or changes place after scrolling.",
            bullets = listOf(
                "Tracks by Look or Text" to "Save a button using OCR text, AI Vision, a cropped image, or a manual box — Clicxy follows it if it moves.",
                "Shows Live Boxes & Score" to "While active, Clicxy draws a boundary box around what it found and shows how sure it is.",
                "Safe When Two Look Alike" to "If two identical buttons appear on screen, Clicxy pauses and asks you which one to tap instead of guessing.",
                "Turn ON/OFF Anytime" to "Use the switch at the top of Tracking (or the ON/OFF button inside the Hub)."
            )
        ),
        TutorialStep(
            badge = "STEP 8 • MACROS",
            iconRes = R.drawable.ic_macro,
            title = "Macro Studio (Step Builder)",
            summary = "Open 'Macro Studio' to create, reorder, copy, or share complete step-by-step routines.",
            bullets = listOf(
                "Step Types" to "Supports Tap, Long Press, Swipe, Wait/Delay, Wait for Text, and Wait for Image.",
                "Easy Editing" to "Edit, duplicate, delete, or move steps up/down anytime. Choose Run Once, Repeat N Times, or Loop Forever.",
                "Pause, Resume & Progress" to "See which step is running live. If a required target cannot be found, the macro stops safely instead of tapping randomly.",
                "Import & Export" to "Save your macros as JSON files to back them up or share them with another phone."
            )
        ),
        TutorialStep(
            badge = "STEP 9 • OCR & REFS",
            iconRes = R.drawable.ic_skip,
            title = "OCR & Rules + Add Image Ref",
            summary = "Open 'OCR & Rules' to make smart 'IF this happens → THEN do that' rules using words OR pictures.",
            bullets = listOf(
                "Add Image Ref Button" to "Tap '+ Add Image Ref' right inside OCR & Rules to crop any button, icon, or symbol — great for games or non-English apps!",
                "Manage Saved Pictures" to "Every saved image appears with a small preview, an ON/OFF switch, and a Delete button.",
                "Create IF / THEN Rules" to "IF text appears, disappears, changes, an image is spotted, or the screen stays still → THEN tap, run a macro, pause, stop, or alert you.",
                "Offline Text Note" to "Built-in text reading works offline for English & Latin letters. For symbols or other scripts, use '+ Add Image Ref'."
            )
        ),
        TutorialStep(
            badge = "STEP 10 • RECOVERY",
            iconRes = R.drawable.ic_settings,
            title = "Error Recovery, History & Floating Bar",
            summary = "Everything stays under your control with clear logs and a tiny resizable floating bar.",
            bullets = listOf(
                "Error Recovery" to "Set how many times Clicxy may retry if a button disappears or an app loads slowly. Turn on Auto-Pause so it never clicks wildly.",
                "History Log" to "Open 'History' to see every tap, match score, recovery try, and final result with timestamps. Clear logs anytime.",
                "Floating Bar Controls" to "Tap 'Enable Menu' → tap Hide to shrink it into a floating bubble, drag ◢ to resize (60%–145%), tap 1C/2C/3C/RW to change shape, or drag buttons to reorder.",
                "Reopen This Manual" to "Tap the '?' button in the top-right corner anytime you need a refresher. You're all set!"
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
        val dotSize = DisplayHelper.dpToPx(ctx, 6f)
        val activeW = DisplayHelper.dpToPx(ctx, 18f)
        val margin = DisplayHelper.dpToPx(ctx, 3f)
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
