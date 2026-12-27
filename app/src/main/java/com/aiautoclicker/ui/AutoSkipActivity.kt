package com.aiautoclicker.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.adskipper.universal.DebugLog
import com.adskipper.universal.Engine
import com.adskipper.universal.EngineState
import com.adskipper.universal.Prefs
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.core.AppRunMode
import com.aiautoclicker.core.AutomationState
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.SkipReference
import com.aiautoclicker.databinding.ActivityAutoSkipBinding
import com.aiautoclicker.overlay.SelectionOverlayService
import com.aiautoclicker.service.ScreenCaptureService
import com.aiautoclicker.util.DisplayHelper
import com.aiautoclicker.util.applySystemBarInsets
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

/**
 * Unified Smart Ad Skipper configuration, statistics, reference templates, and debug log screen.
 * Drives [Engine] directly on Clicxy-AI-autoclicker's shared [ScreenCaptureService].
 */
class AutoSkipActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAutoSkipBinding
    private var updatingSwitch = false

    private val engineListener: () -> Unit = { refreshEngineUi() }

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
        applySystemBarInsets(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        bindControls()
        observeState()
        com.aiautoclicker.util.UiEffects.animateEntrance(binding.root, startDelayMs = 10L)
    }

    override fun onStart() {
        super.onStart()
        Engine.addListener(engineListener)
        refreshEngineUi()
    }

    override fun onStop() {
        Engine.removeListener(engineListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        val repo = AiAutoClickerApp.instance.repository
        val s = repo.loadSettings()
        RuntimeState.setSettings(s)
        RuntimeState.setSkipReferences(repo.loadSkipReferences())
        updateRegionLabel(s.autoSkipRegion != null)
        refreshEngineUi()
    }

    private fun bindControls() {
        val repo = AiAutoClickerApp.instance.repository
        val s = repo.loadSettings()

        binding.btnSkipRunClickerOnly.setOnClickListener { setRunMode(AppRunMode.CLICKER_ONLY) }
        binding.btnSkipRunSkipperOnly.setOnClickListener { setRunMode(AppRunMode.SKIPPER_ONLY) }
        binding.btnSkipRunBothAuto.setOnClickListener { setRunMode(AppRunMode.BOTH_AUTO) }

        setMasterSwitch(Engine.state != EngineState.STOPPED || s.autoSkipEnabled)
        binding.swUseA11y.isChecked = s.autoSkipUseAccessibility
        binding.swUseOcr.isChecked = s.autoSkipUseOcr
        binding.swUseTemplate.isChecked = s.autoSkipUseTemplateMatching
        binding.swSkipTestMode.isChecked = Prefs.testMode

        binding.swAutoSkipEnabled.setOnCheckedChangeListener { _, checked ->
            if (updatingSwitch) return@setOnCheckedChangeListener
            setAutoSkipActive(checked)
        }

        binding.btnSkipStart.setOnClickListener { setAutoSkipActive(true) }
        binding.btnSkipPause.setOnClickListener { Engine.pause() }
        binding.btnSkipResume.setOnClickListener {
            if (Engine.state == EngineState.PAUSED) {
                Engine.resume()
            } else {
                setAutoSkipActive(true)
            }
        }
        binding.btnSkipStop.setOnClickListener { setAutoSkipActive(false) }

        binding.btnSkipResetStats.setOnClickListener { Engine.resetStats() }
        binding.btnSkipClearLog.setOnClickListener { DebugLog.clear() }
        binding.btnSkipCopyLog.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Clicxy Ad Skipper log", DebugLog.dump(150)))
            Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show()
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
            Prefs.testMode = checked
            RuntimeState.setSettings(repo.updateSettings { it.copy(autoSkipTestMode = checked) })
            refreshEngineUi()
        }

        binding.swShowAdMonitor.isChecked = s.showAdMonitor
        binding.swShowAdMonitor.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(showAdMonitor = checked) })
        }

        binding.swAutoSwitchOnAd.isChecked = s.autoSwitchOnAd
        binding.swAutoSwitchOnAd.setOnCheckedChangeListener { _, checked ->
            if (updatingSwitch) return@setOnCheckedChangeListener
            val updated = repo.updateSettings {
                it.copy(
                    autoSwitchOnAd = checked,
                    runMode = if (checked) AppRunMode.BOTH_AUTO else if (it.autoSkipEnabled) AppRunMode.SKIPPER_ONLY else AppRunMode.CLICKER_ONLY
                )
            }
            RuntimeState.setSettings(updated)
            if (checked && RuntimeState.automationState.value == AutomationState.RUNNING) {
                Engine.startGuardWatch()
            } else if (!checked && updated.runMode == AppRunMode.CLICKER_ONLY) {
                Engine.stop()
            }
        }

        bindSeek(
            binding.sbSkipThr, binding.tvSkipThrLabel, 40,
            { Prefs.threshold }, { Prefs.threshold = it },
            { "Confidence needed to tap: $it%" }
        )
        bindSeek(
            binding.sbSkipTimeout, binding.tvSkipTimeoutLabel, 20,
            { Prefs.timeoutSec }, { Prefs.timeoutSec = it },
            { "Give up on one ad after: $it s" }
        )
        bindSeek(
            binding.sbSkipMaxTaps, binding.tvSkipMaxTapsLabel, 1,
            { Prefs.maxTaps }, { Prefs.maxTaps = it },
            { "Max taps per ad: $it" }
        )
        bindSeek(
            binding.sbSkipIdle, binding.tvSkipIdleLabel, 1,
            { Prefs.idleSec }, { Prefs.idleSec = it },
            { "Idle screen check every: $it s" }
        )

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

    private fun setRunMode(runMode: AppRunMode) {
        val repo = AiAutoClickerApp.instance.repository
        val engine = AiAutoClickerApp.instance.automationEngine
        val updated = repo.updateSettings { s ->
            when (runMode) {
                AppRunMode.CLICKER_ONLY -> s.copy(
                    runMode = AppRunMode.CLICKER_ONLY,
                    autoSwitchOnAd = false,
                    autoSkipEnabled = false
                )
                AppRunMode.SKIPPER_ONLY -> s.copy(
                    runMode = AppRunMode.SKIPPER_ONLY,
                    autoSwitchOnAd = false,
                    autoSkipEnabled = true
                )
                AppRunMode.BOTH_AUTO -> s.copy(
                    runMode = AppRunMode.BOTH_AUTO,
                    autoSwitchOnAd = true,
                    autoSkipEnabled = false
                )
            }
        }
        RuntimeState.setSettings(updated)
        when (runMode) {
            AppRunMode.CLICKER_ONLY -> {
                Engine.stop()
                Toast.makeText(this, "Mode: Auto Clicker Only (Ad Skipper OFF)", Toast.LENGTH_SHORT).show()
            }
            AppRunMode.SKIPPER_ONLY -> {
                engine.stop(releaseCapture = false)
                Engine.start()
                if ((updated.autoSkipUseOcr || updated.autoSkipUseTemplateMatching) && !RuntimeState.screenCaptureActive.value) {
                    ProjectionPermissionActivity.launch(this, startAutoSkipOnGrant = true)
                }
                Toast.makeText(this, "Mode: Ad Skipper Only", Toast.LENGTH_SHORT).show()
            }
            AppRunMode.BOTH_AUTO -> {
                if (RuntimeState.automationState.value == AutomationState.RUNNING) {
                    Engine.startGuardWatch()
                } else {
                    Engine.stop()
                }
                Toast.makeText(this, "Mode: Both (Ad Skipper waits in standby for ads)", Toast.LENGTH_SHORT).show()
            }
        }
        refreshEngineUi()
    }

    private fun setAutoSkipActive(enabled: Boolean) {
        val repo = AiAutoClickerApp.instance.repository
        val currentMode = RuntimeState.settings.value.runMode
        val updated = repo.updateSettings {
            if (enabled) {
                it.copy(
                    autoSkipEnabled = true,
                    runMode = if (currentMode == AppRunMode.CLICKER_ONLY) AppRunMode.SKIPPER_ONLY else currentMode
                )
            } else {
                it.copy(autoSkipEnabled = false)
            }
        }
        RuntimeState.setSettings(updated)
        if (enabled) {
            Engine.start()
            if ((updated.autoSkipUseOcr || updated.autoSkipUseTemplateMatching) && !RuntimeState.screenCaptureActive.value) {
                ProjectionPermissionActivity.launch(this, startAutoSkipOnGrant = true)
            }
        } else {
            AiAutoClickerApp.instance.automationEngine.stopAutoSkip()
        }
        refreshEngineUi()
    }

    private fun bindSeek(
        seek: SeekBar,
        label: TextView,
        min: Int,
        get: () -> Int,
        set: (Int) -> Unit,
        fmt: (Int) -> String
    ) {
        seek.progress = (get() - min).coerceAtLeast(0)
        label.text = fmt(get())
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                val v = p + min
                label.text = fmt(v)
                if (fromUser) set(v)
            }
            override fun onStartTrackingTouch(s: SeekBar?) = Unit
            override fun onStopTrackingTouch(s: SeekBar?) = Unit
        })
    }

    private fun setMasterSwitch(checked: Boolean) {
        updatingSwitch = true
        binding.swAutoSkipEnabled.isChecked = checked
        updatingSwitch = false
    }

    private fun refreshEngineUi() {
        val st = Engine.state
        setMasterSwitch(st != EngineState.STOPPED || RuntimeState.settings.value.autoSkipEnabled)
        val suffix = if (Prefs.testMode) " (test mode)" else ""
        binding.tvSkipLiveStatus.text = "Status: ${Engine.status}$suffix"
        binding.tvSkipAds.text = Engine.adsDetected.toString()
        binding.tvSkipTaps.text = Engine.taps.toString()
        binding.tvSkipDismissed.text = Engine.dismissed.toString()
        binding.tvSkipScans.text = "Scans: ${Engine.scans}"
        binding.tvSkipLog.text = DebugLog.dump(40)
    }

    private fun observeState() {
        lifecycleScope.launch {
            RuntimeState.settings.collectLatest { settings ->
                val goldBg = ContextCompat.getColor(this@AutoSkipActivity, R.color.teal_primary)
                val darkBg = ContextCompat.getColor(this@AutoSkipActivity, R.color.bg_surface_elevated)
                val goldFg = ContextCompat.getColor(this@AutoSkipActivity, R.color.text_on_teal)
                val mutedFg = ContextCompat.getColor(this@AutoSkipActivity, R.color.text_secondary)

                fun styleBtn(btn: com.google.android.material.button.MaterialButton, active: Boolean) {
                    btn.setBackgroundColor(if (active) goldBg else darkBg)
                    btn.setTextColor(if (active) goldFg else mutedFg)
                }

                styleBtn(binding.btnSkipRunClickerOnly, settings.runMode == AppRunMode.CLICKER_ONLY)
                styleBtn(binding.btnSkipRunSkipperOnly, settings.runMode == AppRunMode.SKIPPER_ONLY)
                styleBtn(binding.btnSkipRunBothAuto, settings.runMode == AppRunMode.BOTH_AUTO)
                binding.tvSkipRunModeHint.text = when (settings.runMode) {
                    AppRunMode.CLICKER_ONLY -> "Run Mode: Auto Clicker Only (Skipper OFF)"
                    AppRunMode.SKIPPER_ONLY -> "Run Mode: Ad Skipper Only (Clicker OFF)"
                    AppRunMode.BOTH_AUTO -> "Run Mode: Both (Standby until ad appears)"
                }
                updatingSwitch = true
                binding.swAutoSwitchOnAd.isChecked = settings.autoSwitchOnAd
                updatingSwitch = false
            }
        }
        lifecycleScope.launch {
            RuntimeState.skipReferences.collectLatest { refs ->
                renderReferences(refs)
            }
        }
        lifecycleScope.launch {
            RuntimeState.aiStatusSummary.collectLatest { summary ->
                val s = RuntimeState.settings.value
                val calls = RuntimeState.aiCallsToday.value
                binding.tvSkipDetail.text = if (s.aiEnabled) {
                    "$summary  •  Calls today: $calls/${s.aiDailyCallLimit}"
                } else {
                    "Shares screen capture with Auto Clicker. Enable free Gemini Vision AI in Settings to stop fake ads using human-like vision."
                }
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
                setBackgroundColor(Color.parseColor("#141418"))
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
                setBackgroundColor(Color.parseColor("#000000"))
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
                setTextColor(Color.parseColor("#F8F5EC"))
                textSize = 12.5f
            }
            val sub = TextView(this).apply {
                text = "${ref.width}×${ref.height}px • min ${(ref.confidenceThreshold * 100).toInt()}%"
                setTextColor(Color.parseColor("#B0A899"))
                textSize = 10.5f
            }
            col.addView(title)
            col.addView(sub)
            row.addView(col)

            val sw = MaterialSwitch(this).apply {
                isChecked = ref.enabled
                setOnCheckedChangeListener { _, checked ->
                    RuntimeState.setSkipReferences(repo.toggleSkipReference(ref.id, checked))
                    Engine.invalidateTemplateCache()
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
