package com.aiautoclicker.ui

import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.automation.AutomationRule
import com.aiautoclicker.automation.RuleActionType
import com.aiautoclicker.automation.RuleConditionType
import com.aiautoclicker.automation.TextMatchMode
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.util.DisplayHelper
import com.google.android.material.materialswitch.MaterialSwitch

/**
 * Dedicated screen for Feature 4: Smart OCR + Conditional Automation (IF / THEN Rule Builder).
 * Reuses the existing ML Kit OcrEngine & TemplateMatcher with zero duplication.
 */
class OcrRulesActivity : AppCompatActivity() {

    private lateinit var ui: AutomationUi.ScreenScaffold
    private lateinit var rulesContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = AiAutoClickerApp.instance.repository
        val s = repo.loadSettings()

        ui = AutomationUi.buildScaffold(
            activity = this,
            title = "OCR & Conditions",
            subtitle = "IF/THEN rules (Latin offline OCR via ML Kit)",
            toggleLabel = "Enable Smart OCR & Rules",
            initialEnabled = s.smartOcrRulesEnabled
        ) { enabled ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(smartOcrRulesEnabled = enabled) })
            if (!enabled) AiAutoClickerApp.instance.coordinator.stopActiveJob()
        }

        val ctrlCard = AutomationUi.card(this)
        ctrlCard.addView(AutomationUi.sectionTitle(this, "RULE CONTROLS"))
        val btnAdd = AutomationUi.glassButton(this, "+ Add Rule", true) { showRuleDialog(null) }
        val btnRun = AutomationUi.glassButton(this, "Start Rules", false) {
            AiAutoClickerApp.instance.coordinator.startConditionalRules { msg ->
                runOnUiThread { ui.statusText.text = msg }
            }
            Toast.makeText(this, "Rule watcher started — switch to target app", Toast.LENGTH_SHORT).show()
        }
        val btnStop = AutomationUi.glassButton(this, "Stop", false) {
            AiAutoClickerApp.instance.coordinator.stopActiveJob()
            AiAutoClickerApp.instance.automationEngine.stop(releaseCapture = false)
            ui.statusText.text = "Stopped"
        }
        ctrlCard.addView(btnAdd)
        ctrlCard.addView(AutomationUi.buttonRow(this, btnRun, btnStop))
        ctrlCard.addView(
            AutomationUi.bodyText(
                this,
                "Note: Bundled ML Kit recognizes Latin script offline (English, Spanish, French, German, romanized text). Non-Latin scripts require extra model packs.",
                muted = true
            ).apply {
                setPadding(0, DisplayHelper.dpToPx(this@OcrRulesActivity, 6f), 0, 0)
            }
        )
        ui.content.addView(ctrlCard)

        val listCard = AutomationUi.card(this)
        listCard.addView(AutomationUi.sectionTitle(this, "SAVED RULES"))
        rulesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listCard.addView(rulesContainer)
        ui.content.addView(listCard)

        renderRules()
    }

    private fun renderRules() {
        val repo = AiAutoClickerApp.instance.repository
        val rules = repo.loadAutomationRules()
        RuntimeState.setAutomationRules(rules)
        rulesContainer.removeAllViews()

        if (rules.isEmpty()) {
            rulesContainer.addView(AutomationUi.bodyText(this, "No rules yet. Tap '+ Add Rule' to create an IF/THEN automation rule.", muted = true))
            return
        }

        for (r in rules) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_monitor_btn)
                val p = DisplayHelper.dpToPx(this@OcrRulesActivity, 10f)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DisplayHelper.dpToPx(this@OcrRulesActivity, 8f) }
            }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(TextView(this).apply {
                text = r.name
                setTextColor(ContextCompat.getColor(this@OcrRulesActivity, R.color.text_primary))
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
            })
            info.addView(TextView(this).apply {
                text = "IF ${r.conditionType.label} '${r.targetPhrases.ifBlank { "any" }}' (${r.matchMode.label}) → THEN ${r.actionType.label}\nConf ≥ ${(r.confidenceThreshold * 100).toInt()}% • Retry ${r.retryLimit} • Every ${r.recheckIntervalMs}ms"
                setTextColor(ContextCompat.getColor(this@OcrRulesActivity, R.color.text_secondary))
                textSize = 11f
            })
            top.addView(info)
            top.addView(MaterialSwitch(this).apply {
                isChecked = r.enabled
                setOnCheckedChangeListener { _, checked ->
                    RuntimeState.setAutomationRules(repo.upsertAutomationRule(r.copy(enabled = checked)))
                }
            })
            box.addView(top)

            val btnEdit = AutomationUi.glassButton(this, "Edit", false) { showRuleDialog(r) }
            val btnDel = AutomationUi.glassButton(this, "Delete", false) {
                RuntimeState.setAutomationRules(repo.deleteAutomationRule(r.id))
                renderRules()
            }
            box.addView(AutomationUi.buttonRow(this, btnEdit, btnDel))
            rulesContainer.addView(box)
        }
    }

    private fun showRuleDialog(existing: AutomationRule?) {
        val repo = AiAutoClickerApp.instance.repository
        val areas = repo.loadTargetAreas()
        val macros = repo.loadMacros()
        val refs = repo.loadSkipReferences()
        val targets = repo.loadTrackedTargets()

        val scroll = android.widget.ScrollView(this)
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = DisplayHelper.dpToPx(this@OcrRulesActivity, 16f)
            setPadding(p, p, p, p)
        }
        scroll.addView(wrap)

        val etName = AutomationUi.inputField(this, "Rule name", existing?.name.orEmpty())
        val spCond = Spinner(this).apply {
            adapter = ArrayAdapter(this@OcrRulesActivity, android.R.layout.simple_spinner_dropdown_item, RuleConditionType.entries.map { it.label })
            setSelection(existing?.conditionType?.ordinal ?: 0)
        }
        val etPhrases = AutomationUi.inputField(this, "Target phrase(s), comma-separated", existing?.targetPhrases.orEmpty())
        val spMode = Spinner(this).apply {
            adapter = ArrayAdapter(this@OcrRulesActivity, android.R.layout.simple_spinner_dropdown_item, TextMatchMode.entries.map { it.label })
            setSelection(existing?.matchMode?.ordinal ?: 1)
        }
        val cbCase = CheckBox(this).apply {
            text = "Case sensitive"
            setTextColor(ContextCompat.getColor(this@OcrRulesActivity, R.color.text_primary))
            isChecked = existing?.caseSensitive ?: false
        }
        val spRegion = Spinner(this).apply {
            val items = listOf("Full Screen") + areas.map { it.name }
            adapter = ArrayAdapter(this@OcrRulesActivity, android.R.layout.simple_spinner_dropdown_item, items)
            val idx = areas.indexOfFirst { it.id == existing?.regionAreaId }
            setSelection(if (idx >= 0) idx + 1 else 0)
        }
        val spAction = Spinner(this).apply {
            adapter = ArrayAdapter(this@OcrRulesActivity, android.R.layout.simple_spinner_dropdown_item, RuleActionType.entries.map { it.label })
            setSelection(existing?.actionType?.ordinal ?: 0)
        }
        val spMacro = Spinner(this).apply {
            val items = if (macros.isEmpty()) listOf("No macros") else macros.map { it.name }
            adapter = ArrayAdapter(this@OcrRulesActivity, android.R.layout.simple_spinner_dropdown_item, items)
            val idx = macros.indexOfFirst { it.id == existing?.macroId }
            if (idx >= 0) setSelection(idx)
        }
        val spRef = Spinner(this).apply {
            val items = if (refs.isEmpty()) listOf("No image refs") else refs.map { it.name }
            adapter = ArrayAdapter(this@OcrRulesActivity, android.R.layout.simple_spinner_dropdown_item, items)
            val idx = refs.indexOfFirst { it.id == existing?.templateRefId }
            if (idx >= 0) setSelection(idx)
        }
        val spTarget = Spinner(this).apply {
            val items = if (targets.isEmpty()) listOf("No tracked targets") else targets.map { it.name }
            adapter = ArrayAdapter(this@OcrRulesActivity, android.R.layout.simple_spinner_dropdown_item, items)
            val idx = targets.indexOfFirst { it.id == existing?.trackedTargetId }
            if (idx >= 0) setSelection(idx)
        }
        val etConf = AutomationUi.inputField(this, "Confidence % (55-99)", ((existing?.confidenceThreshold ?: 0.85f) * 100).toInt().toString())
        val etInterval = AutomationUi.inputField(this, "Recheck interval (ms)", (existing?.recheckIntervalMs ?: 600L).toString())
        val etTimeout = AutomationUi.inputField(this, "Timeout (ms)", (existing?.timeoutMs ?: 20_000L).toString())
        val etRetry = AutomationUi.inputField(this, "Retry limit", (existing?.retryLimit ?: 3).toString())
        val etNotify = AutomationUi.inputField(this, "Notification message (optional)", existing?.notifyMessage.orEmpty())

        wrap.addView(etName)
        wrap.addView(AutomationUi.bodyText(this, "IF condition:", true))
        wrap.addView(spCond)
        wrap.addView(etPhrases)
        wrap.addView(AutomationUi.bodyText(this, "Match mode:", true))
        wrap.addView(spMode)
        wrap.addView(cbCase)
        wrap.addView(AutomationUi.bodyText(this, "Region:", true))
        wrap.addView(spRegion)
        wrap.addView(AutomationUi.bodyText(this, "Image ref (optional):", true))
        wrap.addView(spRef)
        wrap.addView(AutomationUi.bodyText(this, "Tracked target (optional):", true))
        wrap.addView(spTarget)
        wrap.addView(AutomationUi.bodyText(this, "THEN action:", true))
        wrap.addView(spAction)
        wrap.addView(AutomationUi.bodyText(this, "Macro (if Run Macro):", true))
        wrap.addView(spMacro)
        wrap.addView(etConf)
        wrap.addView(etInterval)
        wrap.addView(etTimeout)
        wrap.addView(etRetry)
        wrap.addView(etNotify)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "New Conditional Rule" else "Edit Rule")
            .setView(scroll)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val rule = AutomationRule(
                    id = existing?.id ?: java.util.UUID.randomUUID().toString(),
                    name = etName.text.toString().trim().ifBlank { "Rule" },
                    enabled = existing?.enabled ?: true,
                    conditionType = RuleConditionType.entries[spCond.selectedItemPosition],
                    targetPhrases = etPhrases.text.toString().trim(),
                    matchMode = TextMatchMode.entries[spMode.selectedItemPosition],
                    caseSensitive = cbCase.isChecked,
                    regionAreaId = areas.getOrNull(spRegion.selectedItemPosition - 1)?.id,
                    templateRefId = if (refs.isNotEmpty()) refs.getOrNull(spRef.selectedItemPosition)?.id else null,
                    trackedTargetId = if (targets.isNotEmpty()) targets.getOrNull(spTarget.selectedItemPosition)?.id else null,
                    actionType = RuleActionType.entries[spAction.selectedItemPosition],
                    macroId = if (macros.isNotEmpty()) macros.getOrNull(spMacro.selectedItemPosition)?.id else null,
                    confidenceThreshold = (etConf.text.toString().toFloatOrNull() ?: 85f).coerceIn(55f, 99f) / 100f,
                    recheckIntervalMs = (etInterval.text.toString().toLongOrNull() ?: 600L).coerceIn(400L, 10_000L),
                    timeoutMs = (etTimeout.text.toString().toLongOrNull() ?: 20_000L).coerceIn(2_000L, 120_000L),
                    retryLimit = (etRetry.text.toString().toIntOrNull() ?: 3).coerceIn(0, 10),
                    notifyMessage = etNotify.text.toString().trim()
                )
                RuntimeState.setAutomationRules(repo.upsertAutomationRule(rule))
                renderRules()
            }
            .show()
    }
}
