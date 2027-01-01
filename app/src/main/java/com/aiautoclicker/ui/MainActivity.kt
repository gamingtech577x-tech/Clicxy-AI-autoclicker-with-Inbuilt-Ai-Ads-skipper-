package com.aiautoclicker.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.automation.AiSmartGoal
import com.aiautoclicker.automation.InAppAlert
import com.aiautoclicker.core.AppRunMode
import com.aiautoclicker.core.AutomationMode
import com.aiautoclicker.core.AutomationState
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.TargetArea
import com.aiautoclicker.databinding.ActivityMainBinding
import com.aiautoclicker.overlay.FloatingToolbarService
import com.aiautoclicker.overlay.SelectionOverlayService
import com.aiautoclicker.service.AutoClickerAccessibilityService
import com.aiautoclicker.service.ScreenCaptureService
import com.aiautoclicker.service.TaskCleanupService
import com.aiautoclicker.util.DisplayHelper
import com.aiautoclicker.util.LanguageManager
import com.aiautoclicker.util.UiEffects
import com.aiautoclicker.util.applySystemBarInsets
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var onboardingHelper: OnboardingHelper
    private var pillPulse: android.animation.AnimatorSet? = null

    companion object {
        const val EXTRA_SHOW_TUTORIAL = "extra_show_tutorial"
        private var splashPlayedThisSession = false
    }

    private val exitReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == FloatingToolbarService.BROADCAST_EXIT_APP) {
                finishAffinity()
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(binding.mainScroll)

        // Start lightweight task-removal watcher (zero notifications) so swiping Clicxy
        // from Recent Apps shuts down all engines, overlays, capture, and Accessibility.
        TaskCleanupService.ensureStarted(this)

        val filter = IntentFilter(FloatingToolbarService.BROADCAST_EXIT_APP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(exitReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(exitReceiver, filter)
        }

        val repo = AiAutoClickerApp.instance.repository
        onboardingHelper = OnboardingHelper(
            overlay = binding.onboardingInclude.onboardingOverlay,
            backdropToBlur = binding.mainScroll,
            onFinished = {
                val updated = repo.updateSettings { it.copy(onboardingCompleted = true) }
                RuntimeState.setSettings(updated)
            }
        )

        bindClicks()
        observeState()

        binding.btnOpenTutorial.setOnClickListener {
            onboardingHelper.show(startIndex = 0)
        }

        // Smooth staggered entrance, glowing status pulse, and tactile spring press feedback
        UiEffects.enableSmoothLayout(binding.mainContent)
        pillPulse = UiEffects.startPulseGlow(binding.tvStatePill)
        UiEffects.attachPressScale(
            binding.btnLanguage,
            binding.btnAlerts,
            binding.btnOpenTutorial,
            binding.cardAccessibility,
            binding.cardOverlay,
            binding.cardCapture,
            binding.cardAutomation,
            binding.btnEnableMenu,
            binding.btnDisableMenu,
            binding.btnSelectArea,
            binding.btnMacroSettings,
            binding.btnAutoSkip,
            binding.btnSettings,
            binding.btnSaveAiGoalPreset
        )

        val forceTutorial = intent?.getBooleanExtra(EXTRA_SHOW_TUTORIAL, false) == true
        val needsOnboarding = forceTutorial || !repo.loadSettings().onboardingCompleted

        val triggerDashboardEntrance = {
            UiEffects.animateEntrance(
                binding.cardHeader,
                binding.cardPermissions,
                binding.cardControls,
                binding.cardModes,
                binding.cardUtilities,
                binding.cardSmartHub,
                binding.cardAreas,
                binding.cardDiagnostics
            )
            if (needsOnboarding) {
                binding.mainScroll.postDelayed({
                    if (!isFinishing && !isDestroyed) onboardingHelper.show(0)
                }, 260L)
            }
        }

        if (!splashPlayedThisSession && !forceTutorial) {
            splashPlayedThisSession = true
            UiEffects.playOpeningAnimation(
                overlay = binding.splashInclude.splashOverlay,
                backdropToBlur = binding.mainScroll,
                logo = binding.splashInclude.splashLogoWrap,
                wordmark = binding.splashInclude.splashWordmark,
                tagline = binding.splashInclude.splashTagline,
                ringOuter = binding.splashInclude.splashRingOuter,
                ringInner = binding.splashInclude.splashRingInner,
                onRevealed = { triggerDashboardEntrance() }
            )
        } else {
            triggerDashboardEntrance()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SHOW_TUTORIAL, false)) {
            onboardingHelper.show(startIndex = 0)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionCards()
        // Sync persisted areas/settings/goals in case updated from overlays or sub-activities
        val repo = AiAutoClickerApp.instance.repository
        RuntimeState.setTargetAreas(repo.loadTargetAreas())
        RuntimeState.setSettings(repo.loadSettings())
        RuntimeState.setMacros(repo.loadMacros())
        RuntimeState.setAiSmartGoals(repo.loadAiSmartGoals())
    }

    override fun onDestroy() {
        pillPulse?.cancel()
        pillPulse = null
        runCatching { unregisterReceiver(exitReceiver) }
        super.onDestroy()
    }

    private fun bindClicks() {
        binding.btnLanguage.setOnClickListener { showLanguagePickerDialog() }
        binding.btnAlerts.setOnClickListener { showInAppAlertsDialog() }
        binding.cardInAppAlert.setOnClickListener { showInAppAlertsDialog() }
        binding.btnDismissInAppAlert.setOnClickListener {
            RuntimeState.markAllAlertsRead()
        }

        binding.cardAccessibility.setOnClickListener { openAccessibilitySettingsWithHint() }
        binding.btnAccessibilityShortcut.setOnClickListener { openAccessibilitySettingsWithHint() }
        binding.cardOverlay.setOnClickListener { requestOverlayPermission() }
        binding.cardCapture.setOnClickListener {
            if (RuntimeState.screenCaptureActive.value) {
                ScreenCaptureService.stop(this)
            } else {
                ProjectionPermissionActivity.launch(this)
            }
        }

        binding.btnRunClickerOnly.setOnClickListener { setRunMode(AppRunMode.CLICKER_ONLY) }
        binding.btnRunSkipperOnly.setOnClickListener { setRunMode(AppRunMode.SKIPPER_ONLY) }
        binding.btnRunBothAuto.setOnClickListener { setRunMode(AppRunMode.BOTH_AUTO) }

        binding.btnModeOcr.setOnClickListener { setMode(AutomationMode.OCR_MATCH) }
        binding.btnModeMacro.setOnClickListener { setMode(AutomationMode.MACRO) }
        binding.btnModeAi.setOnClickListener { setMode(AutomationMode.AI_SMART_CLICK) }
        binding.btnSaveAiGoal.setOnClickListener {
            val goalPrompt = binding.etAiClickGoal.text.toString().trim()
            val repo = AiAutoClickerApp.instance.repository
            val currentActiveId = RuntimeState.settings.value.activeAiGoalId
            if (currentActiveId != null && goalPrompt.isNotBlank()) {
                val existing = RuntimeState.aiSmartGoals.value.firstOrNull { it.id == currentActiveId }
                if (existing != null) {
                    val updatedList = repo.upsertAiSmartGoal(existing.copy(prompt = goalPrompt))
                    RuntimeState.setAiSmartGoals(updatedList)
                }
            }
            val updated = repo.updateSettings { it.copy(aiSmartClickPrompt = goalPrompt) }
            RuntimeState.setSettings(updated)
            Toast.makeText(this, "AI goal saved", Toast.LENGTH_SHORT).show()
        }
        binding.btnSaveAiGoalPreset.setOnClickListener {
            showSaveAiGoalDialog(existing = null)
        }

        // Enable Menu MUST show the floating toolbar ONLY — never open area selection or start clicking!
        binding.btnEnableMenu.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                AlertDialog.Builder(this)
                    .setTitle("Overlay Permission Needed")
                    .setMessage("Allow 'Display over other apps' so the compact floating toolbar can appear on screen.")
                    .setPositiveButton("Open Settings") { _, _ -> requestOverlayPermission() }
                    .setNegativeButton("Cancel", null)
                    .show()
                return@setOnClickListener
            }
            FloatingToolbarService.show(this)
            Toast.makeText(this, "Floating toolbar enabled", Toast.LENGTH_SHORT).show()
        }

        binding.btnDisableMenu.setOnClickListener {
            AiAutoClickerApp.instance.automationEngine.stop(releaseCapture = true)
            SelectionOverlayService.stop(this)
            FloatingToolbarService.hide(this)
            Toast.makeText(this, "Floating menu disabled", Toast.LENGTH_SHORT).show()
        }

        binding.btnSelectArea.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Grant overlay permission first", Toast.LENGTH_SHORT).show()
                requestOverlayPermission()
                return@setOnClickListener
            }
            SelectionOverlayService.startNewArea(this)
        }

        binding.btnMacroSettings.setOnClickListener {
            startActivity(Intent(this, MacroEditorActivity::class.java))
        }

        binding.btnAutoSkip.setOnClickListener {
            startActivity(Intent(this, AutoSkipActivity::class.java))
        }

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnBatteryKeepAlive.setOnClickListener {
            requestBatteryOptimizationExemption()
        }

        binding.headerDiagToggle.setOnClickListener {
            val expand = binding.bodyDiagnostics.visibility != View.VISIBLE
            binding.bodyDiagnostics.visibility = if (expand) View.VISIBLE else View.GONE
            binding.tvDiagChevron.text = if (expand) "▾" else "▸"
        }

        binding.btnHubSmartAuto.setOnClickListener {
            startActivity(Intent(this, SmartAutomationActivity::class.java))
        }
        binding.btnHubTracking.setOnClickListener {
            startActivity(Intent(this, DynamicTrackingActivity::class.java))
        }
        binding.btnHubMacroStudio.setOnClickListener {
            startActivity(Intent(this, MacroEditorActivity::class.java))
        }
        binding.btnHubOcrRules.setOnClickListener {
            startActivity(Intent(this, OcrRulesActivity::class.java))
        }
        binding.btnHubRecovery.setOnClickListener {
            startActivity(Intent(this, ErrorRecoveryActivity::class.java))
        }
        binding.btnHubHistory.setOnClickListener {
            startActivity(Intent(this, AutomationHistoryActivity::class.java))
        }
        binding.tvToggleHubSwitches.setOnClickListener {
            val show = binding.containerHubSwitches.visibility != View.VISIBLE
            binding.containerHubSwitches.visibility = if (show) View.VISIBLE else View.GONE
        }

        val repo = AiAutoClickerApp.instance.repository
        binding.swHubNl.setOnCheckedChangeListener { v, checked ->
            if (!v.isPressed) return@setOnCheckedChangeListener
            RuntimeState.setSettings(repo.updateSettings { it.copy(nlAutomationEnabled = checked) })
        }
        binding.swHubTracking.setOnCheckedChangeListener { v, checked ->
            if (!v.isPressed) return@setOnCheckedChangeListener
            RuntimeState.setSettings(repo.updateSettings { it.copy(dynamicTrackingEnabled = checked) })
        }
        binding.swHubMacro.setOnCheckedChangeListener { v, checked ->
            if (!v.isPressed) return@setOnCheckedChangeListener
            RuntimeState.setSettings(repo.updateSettings { it.copy(advancedMacroEnabled = checked) })
        }
        binding.swHubOcrRules.setOnCheckedChangeListener { v, checked ->
            if (!v.isPressed) return@setOnCheckedChangeListener
            RuntimeState.setSettings(repo.updateSettings { it.copy(smartOcrRulesEnabled = checked) })
        }
        binding.swHubRecovery.setOnCheckedChangeListener { v, checked ->
            if (!v.isPressed) return@setOnCheckedChangeListener
            RuntimeState.setSettings(repo.updateSettings { it.copy(errorRecoveryEnabled = checked) })
        }
        binding.swHubHistory.setOnCheckedChangeListener { v, checked ->
            if (!v.isPressed) return@setOnCheckedChangeListener
            RuntimeState.setSettings(repo.updateSettings { it.copy(historyLoggingEnabled = checked) })
        }
    }

    private fun setMode(mode: AutomationMode) {
        val repo = AiAutoClickerApp.instance.repository
        val updated = repo.updateSettings { it.copy(activeMode = mode) }
        RuntimeState.setSettings(updated)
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
                com.adskipper.universal.Engine.stop()
                Toast.makeText(this, "Mode: Auto Clicker Only (Ad Skipper OFF)", Toast.LENGTH_SHORT).show()
            }
            AppRunMode.SKIPPER_ONLY -> {
                engine.stop(releaseCapture = false)
                com.adskipper.universal.Engine.start()
                if ((updated.autoSkipUseOcr || updated.autoSkipUseTemplateMatching) && !RuntimeState.screenCaptureActive.value) {
                    ProjectionPermissionActivity.launch(this, startAutoSkipOnGrant = true)
                }
                Toast.makeText(this, "Mode: Ad Skipper Only", Toast.LENGTH_SHORT).show()
            }
            AppRunMode.BOTH_AUTO -> {
                if (RuntimeState.automationState.value == AutomationState.RUNNING) {
                    com.adskipper.universal.Engine.startGuardWatch()
                } else {
                    com.adskipper.universal.Engine.stop()
                }
                Toast.makeText(this, "Mode: Both (Ad Skipper waits in standby for ads)", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            RuntimeState.accessibilityConnected.collectLatest { connected ->
                updateAccessibilityCard(connected)
            }
        }

        lifecycleScope.launch {
            RuntimeState.screenCaptureActive.collectLatest { active ->
                binding.tvCaptureStatus.text = getString(
                    if (active) R.string.status_active else R.string.status_inactive
                )
                binding.tvCaptureStatus.setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (active) R.color.status_ok else R.color.text_muted
                    )
                )
            }
        }

        lifecycleScope.launch {
            RuntimeState.automationState.collectLatest { state ->
                val (label, colorRes) = when (state) {
                    AutomationState.RUNNING -> getString(R.string.status_running) to R.color.status_ok
                    AutomationState.PAUSED -> getString(R.string.status_paused) to R.color.status_warn
                    AutomationState.STOPPED -> getString(R.string.status_stopped) to R.color.text_secondary
                }
                binding.tvAutomationStatus.text = label
                binding.tvAutomationStatus.setTextColor(ContextCompat.getColor(this@MainActivity, colorRes))
                binding.tvStatePill.text = label.uppercase()
                binding.tvStatePill.setTextColor(ContextCompat.getColor(this@MainActivity, colorRes))
            }
        }

        lifecycleScope.launch {
            RuntimeState.settings.collectLatest { settings ->
                val activeFg = ContextCompat.getColor(this@MainActivity, R.color.text_primary)
                val mutedFg = ContextCompat.getColor(this@MainActivity, R.color.text_secondary)

                fun styleBtn(btn: com.google.android.material.button.MaterialButton, active: Boolean) {
                    btn.backgroundTintList = null
                    btn.setBackgroundResource(if (active) R.drawable.bg_btn_primary_glass else R.drawable.bg_btn_secondary_glass)
                    btn.setTextColor(if (active) activeFg else mutedFg)
                }

                styleBtn(binding.btnRunClickerOnly, settings.runMode == AppRunMode.CLICKER_ONLY)
                styleBtn(binding.btnRunSkipperOnly, settings.runMode == AppRunMode.SKIPPER_ONLY)
                styleBtn(binding.btnRunBothAuto, settings.runMode == AppRunMode.BOTH_AUTO)
                binding.tvRunModeHint.text = getString(
                    when (settings.runMode) {
                        AppRunMode.CLICKER_ONLY -> R.string.run_mode_clicker_only
                        AppRunMode.SKIPPER_ONLY -> R.string.run_mode_skipper_only
                        AppRunMode.BOTH_AUTO -> R.string.run_mode_both_auto
                    }
                )
                binding.btnLanguage.text = "🌐 ${LanguageManager.shortLabel(this@MainActivity, settings.languageCode)}"

                styleBtn(binding.btnModeOcr, settings.activeMode == AutomationMode.OCR_MATCH)
                styleBtn(binding.btnModeMacro, settings.activeMode == AutomationMode.MACRO)
                styleBtn(binding.btnModeAi, settings.activeMode == AutomationMode.AI_SMART_CLICK)
                binding.cardAiSmartGoal.visibility =
                    if (settings.activeMode == AutomationMode.AI_SMART_CLICK) View.VISIBLE else View.GONE
                if (!binding.etAiClickGoal.hasFocus() && binding.etAiClickGoal.text.toString() != settings.aiSmartClickPrompt) {
                    binding.etAiClickGoal.setText(settings.aiSmartClickPrompt)
                }
                binding.tvAiCallsMain.text = getString(
                    R.string.ai_goal_calls_today,
                    RuntimeState.aiCallsToday.value,
                    settings.aiDailyCallLimit
                )
                binding.tvTestModeBadge.visibility = if (settings.ocrTestMode || settings.autoSkipTestMode) View.VISIBLE else View.GONE

                // Re-render saved goals so the active goal highlight updates immediately
                renderAiSmartGoals(RuntimeState.aiSmartGoals.value, settings.activeAiGoalId)

                // Sync Smart Automation Hub quick switches + localized live ON/OFF labels
                val onLabel = getString(R.string.status_on).uppercase()
                val offLabel = getString(R.string.status_off).uppercase()
                binding.swHubNl.isChecked = settings.nlAutomationEnabled
                binding.swHubTracking.isChecked = settings.dynamicTrackingEnabled
                binding.swHubMacro.isChecked = settings.advancedMacroEnabled
                binding.swHubOcrRules.isChecked = settings.smartOcrRulesEnabled
                binding.swHubRecovery.isChecked = settings.errorRecoveryEnabled
                binding.swHubHistory.isChecked = settings.historyLoggingEnabled
                binding.btnHubSmartAuto.text = "${getString(R.string.hub_smart_auto)} • ${if (settings.nlAutomationEnabled) onLabel else offLabel}"
                binding.btnHubTracking.text = "${getString(R.string.hub_tracking)} • ${if (settings.dynamicTrackingEnabled) onLabel else offLabel}"
                binding.btnHubMacroStudio.text = "${getString(R.string.hub_macro_studio)} • ${if (settings.advancedMacroEnabled) onLabel else offLabel}"
                binding.btnHubOcrRules.text = "${getString(R.string.hub_ocr_rules)} • ${if (settings.smartOcrRulesEnabled) onLabel else offLabel}"
                binding.btnHubRecovery.text = "${getString(R.string.hub_recovery)} • ${if (settings.errorRecoveryEnabled) onLabel else offLabel}"
                binding.btnHubHistory.text = "${getString(R.string.hub_history)} • ${if (settings.historyLoggingEnabled) onLabel else offLabel}"
            }
        }

        lifecycleScope.launch {
            RuntimeState.aiSmartGoals.collectLatest { goals ->
                renderAiSmartGoals(goals, RuntimeState.settings.value.activeAiGoalId)
            }
        }

        lifecycleScope.launch {
            RuntimeState.inAppAlerts.collectLatest { alerts ->
                renderInAppAlerts(alerts)
            }
        }

        lifecycleScope.launch {
            RuntimeState.aiStatusSummary.collectLatest { summary ->
                binding.tvAiStatusMain.text = summary
            }
        }

        lifecycleScope.launch {
            RuntimeState.aiCallsToday.collectLatest { count ->
                val limit = RuntimeState.settings.value.aiDailyCallLimit
                binding.tvAiCallsMain.text = getString(R.string.ai_goal_calls_today, count, limit)
            }
        }

        lifecycleScope.launch {
            RuntimeState.targetAreas.collectLatest { areas ->
                renderTargetAreas(areas)
            }
        }

        lifecycleScope.launch {
            RuntimeState.diagnostics.collectLatest { d ->
                binding.tvDiagStatus.text = d.statusMessage
                binding.tvDiagTarget.text = "Target: ${d.targetText.ifBlank { "—" }}"
                binding.tvDiagCandidate.text = "Candidate: ${d.candidateText.ifBlank { "—" }}" +
                    if (d.ambiguousCount > 1) " (AMBIGUOUS: ${d.ambiguousCount})" else ""
                val coords = if (d.tapX >= 0 && d.tapY >= 0) "(${d.tapX}, ${d.tapY})" else "—"
                val sim = if (d.similarity > 0f) "${"%.1f".format(d.similarity)}%" else "—"
                binding.tvDiagSimilarity.text = "Similarity: $sim  |  Coords: $coords"
                binding.tvDiagLastAction.text = "Last action: ${d.lastAction}"

                val macroStr = if (d.currentMacroName.isNotBlank()) {
                    val cycles = if (d.targetCycles == 0) "${d.currentCycle}/∞" else "${d.currentCycle}/${d.targetCycles}"
                    "${d.currentMacroName} • Action ${d.currentActionIndex}/${d.totalActions} • Cycle $cycles"
                } else {
                    "—"
                }
                binding.tvDiagMacro.text = "Macro: $macroStr"
                binding.tvDiagAutoSkip.text = "Auto Skip: ${d.autoSkipStatus.displayLabel} — ${d.autoSkipDetail}"
            }
        }
    }

    private fun renderInAppAlerts(alerts: List<InAppAlert>) {
        val unread = alerts.filterNot { it.read }
        binding.btnAlerts.text = if (unread.isEmpty()) "🔔" else "🔔 ${unread.size}"
        val latest = unread.firstOrNull()
        if (latest != null) {
            binding.cardInAppAlert.visibility = View.VISIBLE
            binding.tvInAppAlertTitle.text = latest.title
            binding.tvInAppAlertMessage.text = latest.message
        } else {
            binding.cardInAppAlert.visibility = View.GONE
        }
    }

    private fun showInAppAlertsDialog() {
        val alerts = RuntimeState.inAppAlerts.value
        val df = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val message = if (alerts.isEmpty()) {
            getString(R.string.alerts_empty)
        } else {
            alerts.joinToString("\n\n") { a ->
                "[${df.format(Date(a.timestamp))}] ${a.title}\n${a.message}"
            }
        }
        RuntimeState.markAllAlertsRead()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.alerts_title))
            .setMessage(message)
            .setPositiveButton(getString(R.string.close), null)
            .setNeutralButton(getString(R.string.alerts_clear)) { _, _ ->
                RuntimeState.clearInAppAlerts()
            }
            .show()
    }

    private fun showLanguagePickerDialog() {
        val langs = LanguageManager.supportedLanguages
        val current = LanguageManager.currentCode(RuntimeState.settings.value.languageCode)
        val labels = langs.map { opt ->
            if (opt.nativeName == opt.englishName) opt.nativeName else "${opt.nativeName} (${opt.englishName})"
        }.toTypedArray()
        val checkedIdx = langs.indexOfFirst { it.code == current }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.select_language_title))
            .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                val chosen = langs[which]
                dialog.dismiss()
                if (chosen.code != current) {
                    LanguageManager.applyLanguage(chosen.code)
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun showSaveAiGoalDialog(existing: AiSmartGoal?) {
        val repo = AiAutoClickerApp.instance.repository
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = DisplayHelper.dpToPx(this@MainActivity, 16f)
            setPadding(p, p, p, p)
        }
        val etName = EditText(this).apply {
            hint = getString(R.string.ai_goal_name_hint)
            setText(existing?.name.orEmpty())
            setSingleLine(true)
        }
        val initialPrompt = existing?.prompt ?: binding.etAiClickGoal.text.toString().trim()
        val etPrompt = EditText(this).apply {
            hint = getString(R.string.ai_goal_hint)
            setText(initialPrompt)
            minLines = 2
            maxLines = 4
        }
        wrap.addView(etName)
        wrap.addView(etPrompt)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) getString(R.string.ai_goal_save_preset) else getString(R.string.edit))
            .setView(wrap)
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.save)) { _, _ ->
                val prompt = etPrompt.text.toString().trim()
                if (prompt.isBlank()) {
                    Toast.makeText(this, "Enter an AI goal command first", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val name = etName.text.toString().trim().ifBlank { prompt.take(24) }
                val goal = (existing ?: AiSmartGoal(name = name, prompt = prompt)).copy(
                    name = name,
                    prompt = prompt
                )
                val updatedGoals = repo.upsertAiSmartGoal(goal)
                RuntimeState.setAiSmartGoals(updatedGoals)
                val updatedSettings = repo.updateSettings {
                    it.copy(aiSmartClickPrompt = prompt, activeAiGoalId = goal.id)
                }
                RuntimeState.setSettings(updatedSettings)
                binding.etAiClickGoal.setText(prompt)
                Toast.makeText(this, "Saved AI goal '$name'", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun renderAiSmartGoals(goals: List<AiSmartGoal>, activeId: String?) {
        binding.tvAiGoalsCount.text = getString(R.string.saved_count, goals.size)
        binding.containerAiGoals.removeAllViews()
        binding.tvNoAiGoals.visibility = if (goals.isEmpty()) View.VISIBLE else View.GONE
        val repo = AiAutoClickerApp.instance.repository

        for (goal in goals) {
            val isActive = goal.id == activeId
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(if (isActive) R.drawable.bg_btn_primary_glass else R.drawable.bg_monitor_btn)
                setPadding(
                    DisplayHelper.dpToPx(context, 10f),
                    DisplayHelper.dpToPx(context, 7f),
                    DisplayHelper.dpToPx(context, 4f),
                    DisplayHelper.dpToPx(context, 7f)
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = DisplayHelper.dpToPx(context, 5f)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val updated = repo.updateSettings {
                        it.copy(aiSmartClickPrompt = goal.prompt, activeAiGoalId = goal.id)
                    }
                    RuntimeState.setSettings(updated)
                    binding.etAiClickGoal.setText(goal.prompt)
                    Toast.makeText(this@MainActivity, "Active goal: ${goal.name}", Toast.LENGTH_SHORT).show()
                }
            }

            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(TextView(this).apply {
                text = if (isActive) "● ${goal.name}" else goal.name
                setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (isActive) R.color.gold_bright else R.color.text_primary
                    )
                )
                textSize = 12f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            info.addView(TextView(this).apply {
                text = goal.prompt
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                textSize = 10.2f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(info)

            val btnEdit = ImageButton(this).apply {
                setImageResource(R.drawable.ic_edit)
                setColorFilter(ContextCompat.getColor(this@MainActivity, R.color.gold_bright))
                background = null
                val s = DisplayHelper.dpToPx(context, 30f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                contentDescription = getString(R.string.edit)
                setOnClickListener { showSaveAiGoalDialog(goal) }
            }
            row.addView(btnEdit)

            val btnDel = ImageButton(this).apply {
                setImageResource(R.drawable.ic_delete)
                setColorFilter(Color.parseColor("#EF4444"))
                background = null
                val s = DisplayHelper.dpToPx(context, 30f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                contentDescription = getString(R.string.delete)
                setOnClickListener {
                    val remaining = repo.deleteAiSmartGoal(goal.id)
                    RuntimeState.setAiSmartGoals(remaining)
                    RuntimeState.setSettings(repo.loadSettings())
                    Toast.makeText(this@MainActivity, "Deleted '${goal.name}'", Toast.LENGTH_SHORT).show()
                }
            }
            row.addView(btnDel)

            binding.containerAiGoals.addView(row)
        }
    }

    private fun renderTargetAreas(areas: List<TargetArea>) {
        binding.tvAreasCount.text = getString(R.string.saved_count, areas.size)
        binding.containerTargetAreas.removeAllViews()
        binding.tvNoAreas.visibility = if (areas.isEmpty()) View.VISIBLE else View.GONE

        val metrics = DisplayHelper.getMetrics(this)
        val repo = AiAutoClickerApp.instance.repository

        for (area in areas) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.parseColor("#141418"))
                setPadding(
                    DisplayHelper.dpToPx(context, 10f),
                    DisplayHelper.dpToPx(context, 6f),
                    DisplayHelper.dpToPx(context, 6f),
                    DisplayHelper.dpToPx(context, 6f)
                )
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = DisplayHelper.dpToPx(context, 6f)
                }
                layoutParams = lp
            }

            val sw = MaterialSwitch(this).apply {
                isChecked = area.enabled
                setOnCheckedChangeListener { _, checked ->
                    val updated = repo.toggleTargetArea(area.id, checked)
                    RuntimeState.setTargetAreas(updated)
                }
            }
            row.addView(sw)

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = DisplayHelper.dpToPx(context, 8f)
                }
            }
            val title = TextView(this).apply {
                text = area.name
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                textSize = 13f
            }
            val w = (area.rect.width() * metrics.width).toInt()
            val h = (area.rect.height() * metrics.height).toInt()
            val sub = TextView(this).apply {
                text = "${w}×${h}px  (${(area.rect.left * 100).toInt()}%, ${(area.rect.top * 100).toInt()}%)"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                textSize = 10.5f
            }
            infoCol.addView(title)
            infoCol.addView(sub)
            row.addView(infoCol)

            val btnEdit = ImageButton(this).apply {
                setImageResource(R.drawable.ic_edit)
                setColorFilter(ContextCompat.getColor(this@MainActivity, R.color.gold_bright))
                background = null
                val s = DisplayHelper.dpToPx(context, 34f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                contentDescription = "Edit area"
                setOnClickListener {
                    if (!Settings.canDrawOverlays(this@MainActivity)) {
                        requestOverlayPermission()
                        return@setOnClickListener
                    }
                    SelectionOverlayService.startEditArea(this@MainActivity, area.id, area.name)
                }
            }
            row.addView(btnEdit)

            val btnDel = ImageButton(this).apply {
                setImageResource(R.drawable.ic_delete)
                setColorFilter(Color.parseColor("#EF4444"))
                background = null
                val s = DisplayHelper.dpToPx(context, 34f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                contentDescription = "Delete area"
                setOnClickListener {
                    val updated = repo.deleteTargetArea(area.id)
                    RuntimeState.setTargetAreas(updated)
                    Toast.makeText(this@MainActivity, "Deleted '${area.name}'", Toast.LENGTH_SHORT).show()
                }
            }
            row.addView(btnDel)

            binding.containerTargetAreas.addView(row)
        }
    }

    private fun updateAccessibilityCard(connected: Boolean) {
        val enabledInSettings = AutoClickerAccessibilityService.isEnabledInSystemSettings(this)
        when {
            connected -> {
                binding.tvAccessibilityStatus.text = getString(R.string.status_on)
                binding.tvAccessibilityStatus.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
            }
            enabledInSettings -> {
                binding.tvAccessibilityStatus.text = getString(R.string.status_binding)
                binding.tvAccessibilityStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
            }
            else -> {
                binding.tvAccessibilityStatus.text = getString(R.string.status_off)
                binding.tvAccessibilityStatus.setTextColor(ContextCompat.getColor(this, R.color.status_error))
            }
        }
    }

    private fun refreshPermissionCards() {
        val overlayGranted = Settings.canDrawOverlays(this)
        binding.tvOverlayStatus.text = getString(if (overlayGranted) R.string.status_ok else R.string.status_missing)
        binding.tvOverlayStatus.setTextColor(
            ContextCompat.getColor(this, if (overlayGranted) R.color.status_ok else R.color.status_warn)
        )
        updateAccessibilityCard(RuntimeState.accessibilityConnected.value)

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        binding.btnBatteryKeepAlive.text = getString(if (ignoring) R.string.battery_ok else R.string.battery_keep_alive)
        binding.btnBatteryKeepAlive.setTextColor(
            ContextCompat.getColor(this, if (ignoring) R.color.status_ok else R.color.status_warn)
        )
    }

    private fun requestBatteryOptimizationExemption() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Already unrestricted — battery saver won't stop Accessibility", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun requestOverlayPermission() {
        if (Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Overlay permission already granted", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        runCatching { startActivity(intent) }.onFailure {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun openAccessibilitySettingsWithHint() {
        Toast.makeText(
            this,
            "Enable 'Clicxy-AI-autoclicker' manually under Downloaded / Installed apps",
            Toast.LENGTH_LONG
        ).show()
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }
}
