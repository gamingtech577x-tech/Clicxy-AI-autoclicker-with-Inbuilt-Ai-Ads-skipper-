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
import androidx.lifecycle.lifecycleScope
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.ai.AiCallResult
import com.aiautoclicker.ai.GeminiVisionClient
import com.aiautoclicker.core.AppSettings
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.ToolbarLayout
import com.aiautoclicker.databinding.ActivitySettingsBinding
import com.aiautoclicker.util.DisplayHelper
import com.aiautoclicker.util.applySystemBarInsets
import kotlinx.coroutines.launch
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
        com.aiautoclicker.util.UiEffects.animateEntrance(binding.root, startDelayMs = 10L)
    }

    private fun bindFromCurrentSettings() {
        val app = AiAutoClickerApp.instance
        val s = app.repository.loadSettings()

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

        binding.swAiEnabled.isChecked = s.aiEnabled
        binding.swAiVerifyAds.isChecked = s.aiVerifyAds
        binding.swAiLiveWatchAds.isChecked = s.aiLiveWatchAds
        binding.etAiApiKey.setText(if (app.aiKeyStore.hasApiKey()) app.aiKeyStore.getApiKey() else "")
        binding.etAiModelId.setText(s.aiModelId.ifBlank { AppSettings.DEFAULT_AI_MODEL })
        val cd = s.aiMinCooldownSec.coerceIn(1, 30)
        binding.sbAiCooldown.progress = cd - 1
        binding.tvAiCooldown.text = "Min cooldown between AI calls: $cd s${when (cd) { 1 -> " (risk 429)"; 4 -> " (free-tier best)"; else -> "" }}"
        val lim = s.aiDailyCallLimit.coerceIn(20, 1000)
        binding.sbAiDailyLimit.progress = ((lim - 20) / 10).coerceIn(0, 98)
        binding.tvAiDailyLimit.text = "Daily free-tier safety limit: $lim calls"
        refreshAiStatusLabel()

        renderToolbarOrder(s.toolbarOrder)
    }

    private fun refreshAiStatusLabel(customNote: String? = null) {
        val app = AiAutoClickerApp.instance
        val s = RuntimeState.settings.value
        val calls = app.aiKeyStore.getCallsToday()
        val hasKey = app.aiKeyStore.hasApiKey()
        val note = customNote ?: when {
            !hasKey -> "Key not set"
            !s.aiEnabled -> "AI Off (key saved)"
            else -> "Ready (${s.aiModelId})"
        }
        binding.tvAiStatusSettings.text = "Today: $calls / ${s.aiDailyCallLimit} • $note"
        RuntimeState.setAiStatusSummary(if (hasKey && s.aiEnabled) note else if (!hasKey) "AI Key missing (local mode)" else "AI Off (local mode)")
    }

    private fun bindListeners() {
        val app = AiAutoClickerApp.instance
        val repo = app.repository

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

        binding.swAiEnabled.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(aiEnabled = checked) })
            refreshAiStatusLabel()
        }

        binding.swAiVerifyAds.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(aiVerifyAds = checked) })
            refreshAiStatusLabel()
        }

        binding.swAiLiveWatchAds.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(aiLiveWatchAds = checked) })
            refreshAiStatusLabel()
        }

        binding.btnSaveAiKey.setOnClickListener {
            val key = binding.etAiApiKey.text.toString().trim()
            if (key.isEmpty()) {
                Toast.makeText(this, "Paste a Google AI Studio API key first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            app.aiKeyStore.saveApiKey(key)
            app.aiRateLimiter.reset()
            refreshAiStatusLabel("Key saved (encrypted)")
            Toast.makeText(this, "API key encrypted & saved", Toast.LENGTH_SHORT).show()
        }

        binding.btnClearAiKey.setOnClickListener {
            app.aiKeyStore.clearApiKey()
            binding.etAiApiKey.setText("")
            app.aiRateLimiter.reset()
            RuntimeState.setSettings(repo.updateSettings { it.copy(aiEnabled = false) })
            binding.swAiEnabled.isChecked = false
            refreshAiStatusLabel("Key cleared")
            Toast.makeText(this, "API key removed", Toast.LENGTH_SHORT).show()
        }

        binding.btnSaveAiModel.setOnClickListener {
            val model = binding.etAiModelId.text.toString().trim().ifBlank { AppSettings.DEFAULT_AI_MODEL }
            binding.etAiModelId.setText(model)
            RuntimeState.setSettings(repo.updateSettings { it.copy(aiModelId = model) })
            refreshAiStatusLabel("Model set to $model")
            Toast.makeText(this, "AI model set to $model", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestAiKey.setOnClickListener {
            val typedKey = binding.etAiApiKey.text.toString().trim().ifBlank { app.aiKeyStore.getApiKey() }
            val model = binding.etAiModelId.text.toString().trim().ifBlank { AppSettings.DEFAULT_AI_MODEL }
            if (typedKey.isEmpty()) {
                Toast.makeText(this, "Enter an API key first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.btnTestAiKey.isEnabled = false
            binding.tvAiStatusSettings.text = "Testing connection to $model..."
            lifecycleScope.launch {
                val res = GeminiVisionClient.testConnection(typedKey, model)
                binding.btnTestAiKey.isEnabled = true
                when (res) {
                    is AiCallResult.Success -> {
                        app.aiKeyStore.saveApiKey(typedKey)
                        app.aiKeyStore.recordCall()
                        app.aiRateLimiter.reset()
                        RuntimeState.setSettings(repo.updateSettings { it.copy(aiModelId = model) })
                        refreshAiStatusLabel("✓ ${res.value}")
                        Toast.makeText(this@SettingsActivity, "Gemini connected!", Toast.LENGTH_SHORT).show()
                    }
                    is AiCallResult.RateLimited -> {
                        refreshAiStatusLabel("429 Rate limited (try in 60s)")
                        Toast.makeText(this@SettingsActivity, res.message, Toast.LENGTH_LONG).show()
                    }
                    is AiCallResult.Error -> {
                        refreshAiStatusLabel("Error: ${res.message.take(40)}")
                        Toast.makeText(this@SettingsActivity, res.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        binding.sbAiCooldown.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val sec = 1 + progress
                binding.tvAiCooldown.text = "Min cooldown between AI calls: $sec s${when (sec) { 1 -> " (risk 429)"; 4 -> " (free-tier best)"; else -> "" }}"
                if (fromUser) {
                    RuntimeState.setSettings(repo.updateSettings { it.copy(aiMinCooldownSec = sec) })
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.sbAiDailyLimit.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val lim = 20 + progress * 10
                binding.tvAiDailyLimit.text = "Daily free-tier safety limit: $lim calls"
                if (fromUser) {
                    RuntimeState.setSettings(repo.updateSettings { it.copy(aiDailyCallLimit = lim) })
                    refreshAiStatusLabel()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.btnResetAiCount.setOnClickListener {
            app.aiKeyStore.resetDailyCount()
            app.aiRateLimiter.reset()
            refreshAiStatusLabel("Counter reset")
            Toast.makeText(this, "Daily AI counter reset", Toast.LENGTH_SHORT).show()
        }

        binding.btnReplayTutorial.setOnClickListener {
            val intent = android.content.Intent(this, MainActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_SHOW_TUTORIAL, true)
            }
            startActivity(intent)
            finish()
        }

        binding.btnResetSettings.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Reset Settings?")
                .setMessage("Restore default OCR (99% threshold), Auto Skip, AI, and toolbar settings? Saved areas, macros, and your encrypted API key will be kept.")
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
                setTextColor(androidx.core.content.ContextCompat.getColor(this@SettingsActivity, R.color.text_primary))
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(tv)

            val btnUp = ImageButton(this).apply {
                setImageResource(R.drawable.ic_arrow_up)
                setColorFilter(
                    androidx.core.content.ContextCompat.getColor(
                        this@SettingsActivity,
                        if (idx > 0) R.color.gold_bright else R.color.text_muted
                    )
                )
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
                setColorFilter(
                    androidx.core.content.ContextCompat.getColor(
                        this@SettingsActivity,
                        if (idx < order.lastIndex) R.color.gold_bright else R.color.text_muted
                    )
                )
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
