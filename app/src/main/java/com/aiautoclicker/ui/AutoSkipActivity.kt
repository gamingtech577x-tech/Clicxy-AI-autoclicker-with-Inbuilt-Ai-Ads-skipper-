package com.aiautoclicker.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.SkipReference
import com.aiautoclicker.databinding.ActivityAutoSkipBinding
import com.aiautoclicker.overlay.SelectionOverlayService
import com.aiautoclicker.service.ScreenCaptureService
import com.aiautoclicker.util.DisplayHelper
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

class AutoSkipActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAutoSkipBinding

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val intent = Intent(this, ReferenceCropActivity::class.java).apply {
                putExtra(ReferenceCropActivity.EXTRA_IMAGE_URI, uri.toString())
            }
            startActivity(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAutoSkipBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        bindControls()
        observeState()
    }

    override fun onResume() {
        super.onResume()
        val repo = AiAutoClickerApp.instance.repository
        val s = repo.loadSettings()
        RuntimeState.setSettings(s)
        RuntimeState.setSkipReferences(repo.loadSkipReferences())
        updateRegionLabel(s.autoSkipRegion != null)
    }

    private fun bindControls() {
        val repo = AiAutoClickerApp.instance.repository
        val s = repo.loadSettings()

        binding.swAutoSkipEnabled.isChecked = s.autoSkipEnabled
        binding.swUseA11y.isChecked = s.autoSkipUseAccessibility
        binding.swUseOcr.isChecked = s.autoSkipUseOcr
        binding.swUseTemplate.isChecked = s.autoSkipUseTemplateMatching
        binding.swSkipTestMode.isChecked = s.autoSkipTestMode

        val confPct = (s.autoSkipTemplateThreshold * 100).toInt().coerceIn(60, 100)
        binding.sbTemplateConf.progress = confPct - 60
        binding.tvTemplateConfLabel.text = "Visual match confidence: $confPct%"

        val stab = s.autoSkipStabilityFrames.coerceIn(1, 5)
        binding.sbStability.progress = stab - 1
        binding.tvStabilityLabel.text = "Stability frames required: $stab"

        val cdMs = s.autoSkipCooldownMs.coerceIn(500L, 9500L)
        binding.sbCooldown.progress = ((cdMs - 500L) / 100L).toInt()
        binding.tvCooldownLabel.text = "Cooldown after tap: $cdMs ms"

        binding.swAutoSkipEnabled.setOnCheckedChangeListener { _, checked ->
            val updated = repo.updateSettings { it.copy(autoSkipEnabled = checked) }
            RuntimeState.setSettings(updated)
            if (checked) {
                AiAutoClickerApp.instance.automationEngine.startAutoSkipIfEnabled()
                if ((updated.autoSkipUseOcr || updated.autoSkipUseTemplateMatching) && !RuntimeState.screenCaptureActive.value) {
                    ProjectionPermissionActivity.launch(this, startAutoSkipOnGrant = true)
                }
            } else {
                AiAutoClickerApp.instance.automationEngine.stopAutoSkip()
            }
        }

        binding.swUseA11y.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(autoSkipUseAccessibility = checked) })
        }
        binding.swUseOcr.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(autoSkipUseOcr = checked) })
        }
        binding.swUseTemplate.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(autoSkipUseTemplateMatching = checked) })
        }
        binding.swSkipTestMode.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(autoSkipTestMode = checked) })
        }

        binding.sbTemplateConf.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = 60 + progress
                binding.tvTemplateConfLabel.text = "Visual match confidence: $pct%"
                if (fromUser) {
                    RuntimeState.setSettings(repo.updateSettings { it.copy(autoSkipTemplateThreshold = pct / 100f) })
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.sbStability.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val frames = progress + 1
                binding.tvStabilityLabel.text = "Stability frames required: $frames"
                if (fromUser) {
                    RuntimeState.setSettings(repo.updateSettings { it.copy(autoSkipStabilityFrames = frames) })
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.sbCooldown.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val ms = 500L + progress * 100L
                binding.tvCooldownLabel.text = "Cooldown after tap: $ms ms"
                if (fromUser) {
                    RuntimeState.setSettings(repo.updateSettings { it.copy(autoSkipCooldownMs = ms) })
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.btnSelectSkipRegion.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Grant overlay permission first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            SelectionOverlayService.startAutoSkipRegion(this)
        }

        binding.btnClearSkipRegion.setOnClickListener {
            val updated = repo.updateSettings { it.copy(autoSkipRegion = null) }
            RuntimeState.setSettings(updated)
            updateRegionLabel(false)
            Toast.makeText(this, "Auto Skip set to full visible screen", Toast.LENGTH_SHORT).show()
        }

        binding.btnImportReference.setOnClickListener {
            pickImageLauncher.launch(arrayOf("image/*"))
        }

        binding.btnCaptureReference.setOnClickListener {
            val captureSvc = ScreenCaptureService.instance
            if (captureSvc == null || !RuntimeState.screenCaptureActive.value) {
                ProjectionPermissionActivity.launch(this, notifyReady = true)
                return@setOnClickListener
            }
            lifecycleScope.launch {
                val cap = captureSvc.captureFrameInfo(hideOverlaysTemporarily = true)
                if (cap == null) {
                    Toast.makeText(this@AutoSkipActivity, "Could not capture screen frame", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val tempFile = File(cacheDir, "temp_ref_capture.png")
                val ok = runCatching {
                    FileOutputStream(tempFile).use { fos ->
                        cap.bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    }
                }.isSuccess
                cap.bitmap.recycle()
                if (ok) {
                    val intent = Intent(this@AutoSkipActivity, ReferenceCropActivity::class.java).apply {
                        putExtra(ReferenceCropActivity.EXTRA_TEMP_PATH, tempFile.absolutePath)
                    }
                    startActivity(intent)
                }
            }
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            RuntimeState.diagnostics.collectLatest { d ->
                binding.tvSkipLiveStatus.text = "Status: ${d.autoSkipStatus.displayLabel}" +
                    if (d.autoSkipConfidence > 0f) " (${(d.autoSkipConfidence * 100).toInt()}%)" else ""
                binding.tvSkipDetail.text = d.autoSkipDetail
            }
        }

        lifecycleScope.launch {
            RuntimeState.skipReferences.collectLatest { refs ->
                renderReferences(refs)
            }
        }
    }

    private fun updateRegionLabel(hasCustom: Boolean) {
        binding.tvSkipRegionInfo.text = if (hasCustom) {
            "Scan region: Custom selected rectangle"
        } else {
            "Scan region: Full visible screen"
        }
    }

    private fun renderReferences(refs: List<SkipReference>) {
        binding.containerReferences.removeAllViews()
        binding.tvNoRefs.visibility = if (refs.isEmpty()) View.VISIBLE else View.GONE
        val repo = AiAutoClickerApp.instance.repository

        for (ref in refs) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.parseColor("#22272F"))
                setPadding(
                    DisplayHelper.dpToPx(context, 8f),
                    DisplayHelper.dpToPx(context, 6f),
                    DisplayHelper.dpToPx(context, 6f),
                    DisplayHelper.dpToPx(context, 6f)
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DisplayHelper.dpToPx(context, 6f) }
            }

            val thumb = ImageView(this).apply {
                val s = DisplayHelper.dpToPx(context, 38f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.parseColor("#121417"))
                val bmp = runCatching { BitmapFactory.decodeFile(ref.imagePath) }.getOrNull()
                if (bmp != null) setImageBitmap(bmp) else setImageResource(R.drawable.ic_skip)
            }
            row.addView(thumb)

            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = DisplayHelper.dpToPx(context, 10f)
                }
            }
            val title = TextView(this).apply {
                text = ref.name
                setTextColor(Color.parseColor("#F1F5F9"))
                textSize = 12.5f
            }
            val sub = TextView(this).apply {
                text = "${ref.width}×${ref.height}px • min ${(ref.confidenceThreshold * 100).toInt()}%"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 10.5f
            }
            col.addView(title)
            col.addView(sub)
            row.addView(col)

            val sw = MaterialSwitch(this).apply {
                isChecked = ref.enabled
                setOnCheckedChangeListener { _, checked ->
                    RuntimeState.setSkipReferences(repo.toggleSkipReference(ref.id, checked))
                }
            }
            row.addView(sw)

            val del = ImageButton(this).apply {
                setImageResource(R.drawable.ic_delete)
                setColorFilter(Color.parseColor("#EF4444"))
                background = null
                val s = DisplayHelper.dpToPx(context, 34f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                setOnClickListener {
                    RuntimeState.setSkipReferences(repo.deleteSkipReference(ref.id))
                    AiAutoClickerApp.instance.automationEngine.invalidateTemplateCache()
                    Toast.makeText(this@AutoSkipActivity, "Deleted '${ref.name}'", Toast.LENGTH_SHORT).show()
                }
            }
            row.addView(del)
            binding.containerReferences.addView(row)
        }
    }
}
