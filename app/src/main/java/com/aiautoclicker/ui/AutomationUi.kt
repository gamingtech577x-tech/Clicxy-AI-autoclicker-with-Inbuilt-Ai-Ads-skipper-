package com.aiautoclicker.ui

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.aiautoclicker.R
import com.aiautoclicker.util.DisplayHelper
import com.aiautoclicker.util.applySystemBarInsets
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch

/**
 * Shared Dark Black + Sky Blue shining glass UI builders for Clicxy's dedicated automation screens.
 * Keeps visual styling 100% consistent with the main dashboard while staying lightweight and fast.
 */
object AutomationUi {

    data class ScreenScaffold(
        val root: LinearLayout,
        val scroll: ScrollView,
        val content: LinearLayout,
        val masterSwitch: MaterialSwitch,
        val statusText: TextView
    )

    fun buildScaffold(
        activity: Activity,
        title: String,
        subtitle: String,
        toggleLabel: String,
        initialEnabled: Boolean,
        onToggle: (Boolean) -> Unit
    ): ScreenScaffold {
        val ctx = activity
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_app_gradient)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Frosted header bar
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_card_header)
            val ph = DisplayHelper.dpToPx(ctx, 12f)
            val pv = DisplayHelper.dpToPx(ctx, 10f)
            setPadding(ph, pv, ph, pv)
        }
        val backBtn = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.teal_bright))
            setBackgroundResource(R.drawable.bg_btn_icon_glass)
            val sz = DisplayHelper.dpToPx(ctx, 38f)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                marginEnd = DisplayHelper.dpToPx(ctx, 10f)
            }
            contentDescription = "Back"
            setOnClickListener { activity.finish() }
        }
        header.addView(backBtn)

        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(ctx).apply {
            text = title
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
        })
        titleCol.addView(TextView(ctx).apply {
            text = subtitle
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            textSize = 11.5f
        })
        header.addView(titleCol)
        root.addView(header)

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            isFillViewport = true
        }
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = DisplayHelper.dpToPx(ctx, 14f)
            setPadding(p, p, p, DisplayHelper.dpToPx(ctx, 28f))
        }
        scroll.addView(content)
        root.addView(scroll)

        // Master Feature On/Off Toggle Card
        val toggleCard = card(ctx)
        val toggleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val toggleTextCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        toggleTextCol.addView(TextView(ctx).apply {
            text = toggleLabel
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
        })
        val statusText = TextView(ctx).apply {
            text = if (initialEnabled) "ON • Ready" else "OFF • Disabled"
            setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (initialEnabled) R.color.teal_bright else R.color.text_muted
                )
            )
            textSize = 11.5f
        }
        toggleTextCol.addView(statusText)
        toggleRow.addView(toggleTextCol)

        val masterSwitch = MaterialSwitch(ctx).apply {
            isChecked = initialEnabled
            setOnCheckedChangeListener { _, checked ->
                statusText.text = if (checked) "ON • Ready" else "OFF • Disabled"
                statusText.setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (checked) R.color.teal_bright else R.color.text_muted
                    )
                )
                onToggle(checked)
            }
        }
        toggleRow.addView(masterSwitch)
        toggleCard.addView(toggleRow)
        content.addView(toggleCard)

        activity.setContentView(root)
        activity.applySystemBarInsets(root)
        return ScreenScaffold(root, scroll, content, masterSwitch, statusText)
    }

    fun card(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.bg_card)
        val p = DisplayHelper.dpToPx(ctx, 13f)
        setPadding(p, p, p, p)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = DisplayHelper.dpToPx(ctx, 11f)
        }
    }

    fun sectionTitle(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(ctx, R.color.teal_bright))
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.04f
        setPadding(0, 0, 0, DisplayHelper.dpToPx(ctx, 6f))
    }

    fun bodyText(ctx: Context, text: String, muted: Boolean = false): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(ctx, if (muted) R.color.text_secondary else R.color.text_primary))
        textSize = 12f
        setLineSpacing(DisplayHelper.dpToPx(ctx, 2f).toFloat(), 1f)
    }

    fun inputField(ctx: Context, hint: String, value: String = "", minLines: Int = 1): EditText = EditText(ctx).apply {
        this.hint = hint
        setText(value)
        setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
        setHintTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
        textSize = 13f
        setBackgroundResource(R.drawable.bg_monitor_btn)
        val ph = DisplayHelper.dpToPx(ctx, 10f)
        val pv = DisplayHelper.dpToPx(ctx, 9f)
        setPadding(ph, pv, ph, pv)
        this.minLines = minLines
        gravity = if (minLines > 1) Gravity.TOP or Gravity.START else Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = DisplayHelper.dpToPx(ctx, 4f)
            bottomMargin = DisplayHelper.dpToPx(ctx, 8f)
        }
    }

    fun glassButton(
        ctx: Context,
        label: String,
        primary: Boolean,
        onClick: () -> Unit
    ): MaterialButton = MaterialButton(ctx).apply {
        text = label
        isAllCaps = false
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        insetTop = 0
        insetBottom = 0
        backgroundTintList = null
        setBackgroundResource(if (primary) R.drawable.bg_btn_primary_glass else R.drawable.bg_btn_secondary_glass)
        setTextColor(ContextCompat.getColor(ctx, if (primary) R.color.text_primary else R.color.teal_bright))
        val h = DisplayHelper.dpToPx(ctx, 42f)
        val ph = DisplayHelper.dpToPx(ctx, 12f)
        setPadding(ph, 0, ph, 0)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            h
        ).apply {
            topMargin = DisplayHelper.dpToPx(ctx, 4f)
        }
        setOnClickListener { onClick() }
    }

    fun buttonRow(ctx: Context, vararg buttons: View): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = DisplayHelper.dpToPx(ctx, 4f)
        }
        buttons.forEachIndexed { idx, v ->
            val lp = LinearLayout.LayoutParams(0, DisplayHelper.dpToPx(ctx, 40f), 1f).apply {
                if (idx > 0) marginStart = DisplayHelper.dpToPx(ctx, 6f)
            }
            v.layoutParams = lp
            addView(v)
        }
    }

    fun badge(ctx: Context, label: String): TextView = TextView(ctx).apply {
        text = label
        textSize = 10f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ContextCompat.getColor(ctx, R.color.teal_bright))
        setBackgroundResource(R.drawable.bg_pill_teal)
        val ph = DisplayHelper.dpToPx(ctx, 8f)
        val pv = DisplayHelper.dpToPx(ctx, 2f)
        setPadding(ph, pv, ph, pv)
    }
}
