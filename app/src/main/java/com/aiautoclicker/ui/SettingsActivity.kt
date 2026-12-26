package com.aiautoclicker.ui

import android.app.AlertDialog
import android.os.Bundle
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.core.AppSettings
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.ToolbarLayout
import com.aiautoclicker.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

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

        if (s.toolbarLayout == ToolbarLayout.TWO_COLUMN) {
            binding.rbTwoColumn.isChecked = true
        } else {
            binding.rbVertical.isChecked = true
        }

        val tapMs = s.tapDurationMs.coerceIn(20L, 200L)
        binding.sbTapDuration.progress = ((tapMs - 20L) / 10L).toInt()
        binding.tvTapDuration.text = "Tap duration: $tapMs ms"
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
            val layout = if (checkedId == R.id.rbTwoColumn) ToolbarLayout.TWO_COLUMN else ToolbarLayout.VERTICAL
            RuntimeState.setSettings(repo.updateSettings { it.copy(toolbarLayout = layout) })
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
                    bindFromCurrentSettings()
                    Toast.makeText(this, "Settings reset to defaults", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }
}
