package com.aiautoclicker.ui

import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.automation.AutomationWorkflow
import com.aiautoclicker.automation.NaturalLanguageParser
import com.aiautoclicker.automation.WorkflowStep
import com.aiautoclicker.automation.WorkflowStepType
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.util.DisplayHelper
import kotlinx.coroutines.launch

/**
 * Dedicated screen for Feature 2: Natural Language Automation.
 * Parses plain English offline (or optionally via Gemini AI) into structured, editable,
 * validated [AutomationWorkflow] steps — never executes arbitrary AI code.
 */
class SmartAutomationActivity : AppCompatActivity() {

    private lateinit var ui: AutomationUi.ScreenScaffold
    private lateinit var etPrompt: EditText
    private lateinit var workflowContainer: LinearLayout
    private lateinit var warningsText: TextView
    private var currentWorkflow: AutomationWorkflow? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = AiAutoClickerApp.instance.repository
        val s = repo.loadSettings()

        ui = AutomationUi.buildScaffold(
            activity = this,
            title = "Smart Automation",
            subtitle = "Natural language workflow builder",
            toggleLabel = "Enable Natural Language Automation",
            initialEnabled = s.nlAutomationEnabled
        ) { enabled ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(nlAutomationEnabled = enabled) })
        }

        // Input Card
        val inputCard = AutomationUi.card(this)
        inputCard.addView(AutomationUi.sectionTitle(this, "DESCRIBE YOUR TASK"))
        inputCard.addView(
            AutomationUi.bodyText(
                this,
                "Examples:\n• When the Next button appears, click it and wait until the Done text appears.\n• Find the Continue button and click it. Repeat 3 times.\n• Wait for the loading screen to finish.",
                muted = true
            )
        )
        etPrompt = AutomationUi.inputField(
            this,
            "e.g. Find Continue button, click it, and wait for Done text",
            value = RuntimeState.activeWorkflow.value?.rawInstruction.orEmpty(),
            minLines = 3
        )
        inputCard.addView(etPrompt)

        val btnParseOffline = AutomationUi.glassButton(this, "Parse Offline", true) {
            val wf = NaturalLanguageParser.parseOffline(etPrompt.text.toString())
            currentWorkflow = wf
            RuntimeState.setActiveWorkflow(wf)
            renderWorkflow(wf)
        }
        val btnParseAi = AutomationUi.glassButton(this, "AI Enhance", false) {
            enhanceWithAi(etPrompt.text.toString())
        }
        inputCard.addView(AutomationUi.buttonRow(this, btnParseOffline, btnParseAi))
        ui.content.addView(inputCard)

        // Preview / Editor Card
        val wfCard = AutomationUi.card(this)
        wfCard.addView(AutomationUi.sectionTitle(this, "GENERATED WORKFLOW (EDITABLE)"))
        warningsText = AutomationUi.bodyText(this, "Parse an instruction to preview and validate steps.", muted = true)
        wfCard.addView(warningsText)
        workflowContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = DisplayHelper.dpToPx(this@SmartAutomationActivity, 8f) }
        }
        wfCard.addView(workflowContainer)

        val btnSaveMacro = AutomationUi.glassButton(this, "Save as Macro", false) {
            val wf = currentWorkflow ?: return@glassButton Toast.makeText(this, "Parse a workflow first", Toast.LENGTH_SHORT).show()
            val macro = NaturalLanguageParser.toMacro(wf)
            val updated = repo.upsertMacro(macro)
            RuntimeState.setMacros(updated)
            Toast.makeText(this, "Saved '${macro.name}' (${macro.actions.size} steps) in Macro Studio", Toast.LENGTH_SHORT).show()
        }
        val btnRun = AutomationUi.glassButton(this, "Run Workflow", true) {
            val wf = currentWorkflow ?: return@glassButton Toast.makeText(this, "Parse a workflow first", Toast.LENGTH_SHORT).show()
            if (!RuntimeState.settings.value.nlAutomationEnabled) {
                Toast.makeText(this, "Turn Natural Language Automation ON first", Toast.LENGTH_SHORT).show()
                return@glassButton
            }
            val errs = NaturalLanguageParser.validate(wf)
            if (errs.isNotEmpty() || wf.isSensitive) {
                AlertDialog.Builder(this)
                    .setTitle(if (wf.isSensitive) "Sensitive Instruction Warning" else "Review Workflow")
                    .setMessage((errs + wf.warnings).distinct().joinToString("\n• ", prefix = "• "))
                    .setNegativeButton("Edit", null)
                    .apply {
                        if (errs.isEmpty() && wf.isSensitive) {
                            setPositiveButton("I Confirm & Run") { _, _ -> startWorkflow(wf) }
                        }
                    }
                    .show()
                return@glassButton
            }
            startWorkflow(wf)
        }
        wfCard.addView(AutomationUi.buttonRow(this, btnSaveMacro, btnRun))
        wfCard.addView(AutomationUi.glassButton(this, "Stop Active Run", false) {
            AiAutoClickerApp.instance.coordinator.stopActiveJob()
            AiAutoClickerApp.instance.automationEngine.stop(releaseCapture = false)
            ui.statusText.text = "Stopped"
        })
        ui.content.addView(wfCard)

        RuntimeState.activeWorkflow.value?.let {
            currentWorkflow = it
            renderWorkflow(it)
        }
    }

    private fun startWorkflow(wf: AutomationWorkflow) {
        ui.statusText.text = "Running workflow..."
        AiAutoClickerApp.instance.coordinator.runWorkflow(wf) { progress ->
            runOnUiThread {
                currentWorkflow = progress
                renderWorkflow(progress)
            }
        }
        Toast.makeText(this, "Workflow started — switch to target app", Toast.LENGTH_SHORT).show()
    }

    private fun enhanceWithAi(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) {
            Toast.makeText(this, "Type an instruction first", Toast.LENGTH_SHORT).show()
            return
        }
        val app = AiAutoClickerApp.instance
        val s = RuntimeState.settings.value
        if (!s.aiEnabled || !app.aiKeyStore.hasApiKey()) {
            Toast.makeText(this, "AI key not set — using offline parser instead", Toast.LENGTH_SHORT).show()
            val wf = NaturalLanguageParser.parseOffline(text)
            currentWorkflow = wf
            RuntimeState.setActiveWorkflow(wf)
            renderWorkflow(wf)
            return
        }
        ui.statusText.text = "Enhancing with Gemini AI..."
        lifecycleScope.launch {
            val res = com.aiautoclicker.ai.GeminiVisionClient.generateMacroFromPrompt(
                userPrompt = text,
                screenshot = null,
                apiKey = app.aiKeyStore.getApiKey(),
                modelId = s.aiModelId
            )
            when (res) {
                is com.aiautoclicker.ai.AiCallResult.Success -> {
                    app.aiKeyStore.recordCall()
                    val gen = res.value
                    val wfSteps = mutableListOf(WorkflowStep(type = WorkflowStepType.MONITOR, title = "Monitor screen"))
                    gen.actions.forEach { a ->
                        val stepType = when (a.type.uppercase()) {
                            "OCR_MATCH" -> WorkflowStepType.TAP_TARGET
                            "DELAY" -> WorkflowStepType.DELAY
                            "REPEAT" -> WorkflowStepType.REPEAT
                            else -> WorkflowStepType.TAP_TARGET
                        }
                        wfSteps.add(
                            WorkflowStep(
                                type = stepType,
                                title = a.label,
                                targetText = a.fixedText.orEmpty(),
                                durationMs = a.durationMs,
                                repeatCount = a.repeatCount,
                                normX = a.normX,
                                normY = a.normY
                            )
                        )
                    }
                    wfSteps.add(WorkflowStep(type = WorkflowStepType.COMPLETE, title = "Report completion"))
                    val base = NaturalLanguageParser.parseOffline(text)
                    val wf = base.copy(
                        name = gen.name,
                        steps = wfSteps,
                        repeatCount = gen.repeatCount,
                        source = "Gemini AI + Validator",
                        isAmbiguous = false
                    )
                    currentWorkflow = wf
                    RuntimeState.setActiveWorkflow(wf)
                    renderWorkflow(wf)
                    ui.statusText.text = "AI workflow ready"
                }
                is com.aiautoclicker.ai.AiCallResult.RateLimited,
                is com.aiautoclicker.ai.AiCallResult.Error -> {
                    Toast.makeText(this@SmartAutomationActivity, "AI unavailable — fell back to offline parser", Toast.LENGTH_SHORT).show()
                    val wf = NaturalLanguageParser.parseOffline(text)
                    currentWorkflow = wf
                    RuntimeState.setActiveWorkflow(wf)
                    renderWorkflow(wf)
                }
            }
        }
    }

    private fun renderWorkflow(wf: AutomationWorkflow) {
        val header = "Source: ${wf.source} • Repeat: ${wf.repeatCount}× • Timeout: ${wf.timeoutMs / 1000}s"
        val warn = if (wf.warnings.isEmpty()) "" else "\n⚠ ${wf.warnings.joinToString("\n⚠ ")}"
        warningsText.text = header + warn
        warningsText.setTextColor(
            ContextCompat.getColor(this, if (wf.warnings.isEmpty()) R.color.teal_bright else R.color.status_error)
        )

        workflowContainer.removeAllViews()
        wf.steps.forEachIndexed { idx, step ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_monitor_btn)
                val p = DisplayHelper.dpToPx(this@SmartAutomationActivity, 9f)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DisplayHelper.dpToPx(this@SmartAutomationActivity, 6f) }
            }
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(TextView(this).apply {
                text = "STEP ${idx + 1}: ${step.title}"
                setTextColor(ContextCompat.getColor(this@SmartAutomationActivity, R.color.text_primary))
                textSize = 12.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            val detail = buildString {
                append(step.type.label)
                if (step.targetText.isNotBlank()) append(" • '${step.targetText}'")
                if (step.templateName.isNotBlank()) append(" • img='${step.templateName}'")
                append(" • ${step.lastStatus}")
            }
            info.addView(TextView(this).apply {
                text = detail
                setTextColor(ContextCompat.getColor(this@SmartAutomationActivity, R.color.text_secondary))
                textSize = 11f
            })
            row.addView(info)

            row.addView(TextView(this).apply {
                text = "Edit"
                setTextColor(ContextCompat.getColor(this@SmartAutomationActivity, R.color.teal_bright))
                textSize = 11.5f
                setPadding(12, 8, 12, 8)
                setOnClickListener { showEditStepDialog(idx, step) }
            })
            row.addView(TextView(this).apply {
                text = "×"
                setTextColor(ContextCompat.getColor(this@SmartAutomationActivity, R.color.status_error))
                textSize = 16f
                setPadding(12, 4, 8, 4)
                setOnClickListener {
                    val next = wf.steps.toMutableList().also { it.removeAt(idx) }
                    val updated = wf.copy(steps = next)
                    currentWorkflow = updated
                    RuntimeState.setActiveWorkflow(updated)
                    renderWorkflow(updated)
                }
            })
            workflowContainer.addView(row)
        }
    }

    private fun showEditStepDialog(index: Int, step: WorkflowStep) {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = DisplayHelper.dpToPx(this@SmartAutomationActivity, 16f)
            setPadding(p, p, p, 0)
        }
        val etTitle = AutomationUi.inputField(this, "Step title", step.title)
        val etTarget = AutomationUi.inputField(this, "Target text (optional)", step.targetText)
        val etTimeout = AutomationUi.inputField(this, "Timeout (ms)", step.timeoutMs.toString())
        wrap.addView(etTitle)
        wrap.addView(etTarget)
        wrap.addView(etTimeout)

        AlertDialog.Builder(this)
            .setTitle("Edit Step ${index + 1}")
            .setView(wrap)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val wf = currentWorkflow ?: return@setPositiveButton
                val next = wf.steps.toMutableList()
                next[index] = step.copy(
                    title = etTitle.text.toString().trim().ifBlank { step.title },
                    targetText = etTarget.text.toString().trim(),
                    timeoutMs = etTimeout.text.toString().toLongOrNull()?.coerceIn(2_000L, 120_000L) ?: step.timeoutMs
                )
                val updated = wf.copy(steps = next, isAmbiguous = false)
                currentWorkflow = updated
                RuntimeState.setActiveWorkflow(updated)
                renderWorkflow(updated)
            }
            .show()
    }
}
