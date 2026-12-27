package com.aiautoclicker.ui

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.core.AppSettings
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.ToolbarLayout
import com.aiautoclicker.databinding.ActivitySettingsBinding
import com.aiautoclicker.util.DisplayHelper
import com.aiautoclicker.util.applySystemBarInsets
import kotlin.math.roundToInt

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        bindFromCurrentSettings()
        bindListeners()
    }

    private fun bindFromCurrentSettings() {
        val s = AiAutoClickerApp.instance.repository.loadSettings()

        val fuzzy = s.ocrFuzzyThreshold.coerceIn(60, 100)
        binding.sbFuzzyThreshold.progress = fuzzy - 60
        binding.tvFuzzyThreshold.text = "Fuzzy matching threshold: $fuzzy%"

        val interval = s.ocrScanIntervalMs.coerceIn(300L, 3000L)
        binding.sbScanInterval.progress = ((interval - 300L) / 100L).toInt()
        binding.tvScanInterval.text = "Scan interval: $interval ms"

        binding.swOcrTestMode.isChecked = s.ocrTestMode
        binding.swFloatingHud.isChecked = s.showFloatingDiagnostics

        when (s.toolbarLayout) {
            ToolbarLayout.VERTICAL -> binding.rbVertical.isChecked = true
            ToolbarLayout.TWO_COLUMN -> binding.rbTwoColumn.isChecked = true
            ToolbarLayout.THREE_COLUMN -> binding.rbThreeColumn.isChecked = true
            ToolbarLayout.HORIZONTAL -> binding.rbHorizontal.isChecked = true
        }

        val scalePct = (s.toolbarScale * 100f).roundToInt().coerceIn(60, 145)
        binding.sbToolbarScale.progress = scalePct - 60
        binding.tvToolbarScale.text = "Toolbar size: $scalePct%"

        binding.swShowLabels.isChecked = s.toolbarShowLabels

        val tapMs = s.tapDurationMs.coerceIn(20L, 200L)
        binding.sbTapDuration.progress = ((tapMs - 20L) / 10L).toInt()
        binding.tvTapDuration.text = "Tap duration: $tapMs ms"

        renderToolbarOrder(s.toolbarOrder)
    }

    private fun bindListeners() {
        val repo = AiAutoClickerApp.instance.repository

        binding.sbFuzzyThreshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val threshold = 60 + progress
                binding.tvFuzzyThreshold.text = "Fuzzy matching threshold: $threshold%"
                if (fromUser) {
                    RuntimeState.setSettings(repo.updateSettings { it.copy(ocrFuzzyThreshold = threshold) })
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.sbScanInterval.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val ms = 300L + progress * 100L
                binding.tvScanInterval.text = "Scan interval: $ms ms"
                if (fromUser) {
                    RuntimeState.setSettings(repo.updateSettings { it.copy(ocrScanIntervalMs = ms) })
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.swOcrTestMode.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(ocrTestMode = checked) })
        }

        binding.swFloatingHud.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(showFloatingDiagnostics = checked) })
        }

        binding.rgToolbarLayout.setOnCheckedChangeListener { _, checkedId ->
            val layout = when (checkedId) {
                R.id.rbTwoColumn -> ToolbarLayout.TWO_COLUMN
                R.id.rbThreeColumn -> ToolbarLayout.THREE_COLUMN
                R.id.rbHorizontal -> ToolbarLayout.HORIZONTAL
                else -> ToolbarLayout.VERTICAL
            }
            RuntimeState.setSettings(repo.updateSettings { it.copy(toolbarLayout = layout) })
        }

        binding.sbToolbarScale.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = 60 + progress
                binding.tvToolbarScale.text = "Toolbar size: $pct%"
                if (fromUser) {
                    RuntimeState.setSettings(repo.updateSettings { it.copy(toolbarScale = pct / 100f) })
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.swShowLabels.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(toolbarShowLabels = checked) })
        }

        binding.btnResetToolbarOrder.setOnClickListener {
            val updated = repo.updateSettings {
                it.copy(toolbarOrder = AppSettings.DEFAULT_TOOLBAR_ORDER, toolbarX = -1, toolbarY = -1)
            }
            RuntimeState.setSettings(updated)
            renderToolbarOrder(updated.toolbarOrder)
            Toast.makeText(this, "Toolbar order & position reset", Toast.LENGTH_SHORT).show()
        }

        binding.sbTapDuration.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val ms = 20L + progress * 10L
                binding.tvTapDuration.text = "Tap duration: $ms ms"
                if (fromUser) {
                    RuntimeState.setSettings(repo.updateSettings { it.copy(tapDurationMs = ms) })
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.btnResetSettings.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Reset Settings?")
                .setMessage("Restore default OCR (99% threshold), Auto Skip, and toolbar settings? Saved areas and macros will be kept.")
                .setPositiveButton("Reset") { _, _ ->
                    val defaults = AppSettings()
                    repo.saveSettings(defaults)
                    RuntimeState.setSettings(defaults)
                    com.adskipper.universal.Prefs.testMode = defaults.autoSkipTestMode
                    bindFromCurrentSettings()
                    Toast.makeText(this, "Settings reset to defaults", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun renderToolbarOrder(order: List<String>) {
        binding.containerToolbarOrder.removeAllViews()
        val repo = AiAutoClickerApp.instance.repository
        val labels = mapOf(
            "play" to "Play / Pause",
            "stop" to "Stop",
            "area" to "Select Area",
            "point" to "Add Point",
            "macro" to "Macros",
            "skip" to "Skip (Ad Skipper)",
            "settings" to "Settings",
            "hide" to "Hide",
            "exit" to "Exit"
        )

        order.forEachIndexed { idx, key ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.parseColor("#141418"))
                setPadding(
                    DisplayHelper.dpToPx(context, 10f),
                    DisplayHelper.dpToPx(context, 4f),
                    DisplayHelper.dpToPx(context, 4f),
                    DisplayHelper.dpToPx(context, 4f)
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DisplayHelper.dpToPx(context, 4f) }
            }

            val tv = TextView(this).apply {
                text = "${idx + 1}.  ${labels[key] ?: key}"
                setTextColor(Color.parseColor("#F8F5EC"))
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(tv)

            val btnUp = ImageButton(this).apply {
                setImageResource(R.drawable.ic_arrow_up)
                setColorFilter(if (idx > 0) Color.parseColor("#F3CE6B") else Color.parseColor("#4A463E"))
                background = null
                isEnabled = idx > 0
                val s = DisplayHelper.dpToPx(context, 30f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                contentDescription = "Move up"
                setOnClickListener {
                    val list = order.toMutableList()
                    val tmp = list[idx - 1]
                    list[idx - 1] = list[idx]
                    list[idx] = tmp
                    val updated = repo.updateSettings { it.copy(toolbarOrder = list) }
                    RuntimeState.setSettings(updated)
                    renderToolbarOrder(updated.toolbarOrder)
                }
            }
            row.addView(btnUp)

            val btnDown = ImageButton(this).apply {
                setImageResource(R.drawable.ic_arrow_down)
                setColorFilter(if (idx < order.lastIndex) Color.parseColor("#F3CE6B") else Color.parseColor("#4A463E"))
                background = null
                isEnabled = idx < order.lastIndex
                val s = DisplayHelper.dpToPx(context, 30f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                contentDescription = "Move down"
                setOnClickListener {
                    val list = order.toMutableList()
                    val tmp = list[idx + 1]
                    list[idx + 1] = list[idx]
                    list[idx] = tmp
                    val updated = repo.updateSettings { it.copy(toolbarOrder = list) }
                    RuntimeState.setSettings(updated)
                    renderToolbarOrder(updated.toolbarOrder)
                }
            }
            row.addView(btnDown)

            binding.containerToolbarOrder.addView(row)
        }
    }
}
