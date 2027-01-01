package com.aiautoclicker.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.automation.TextMatchMode
import com.aiautoclicker.automation.TrackResult
import com.aiautoclicker.automation.TrackedTarget
import com.aiautoclicker.automation.TrackingMethod
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.overlay.SelectionOverlayService
import com.aiautoclicker.service.AutoClickerAccessibilityService
import com.aiautoclicker.service.ScreenCaptureService
import com.aiautoclicker.util.DisplayHelper
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

/**
 * Dedicated screen for Feature 1: Dynamic Element Tracking.
 * Supports OCR text, AI Vision goal, Manual 4-corner screen region, and Image Template targets,
 * with per-target On/Off switches, live Scan & Highlight, and user ambiguity selection dialog.
 */
class DynamicTrackingActivity : AppCompatActivity() {

    private lateinit var ui: AutomationUi.ScreenScaffold
    private lateinit var listContainer: LinearLayout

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
        val repo = AiAutoClickerApp.instance.repository
        val s = repo.loadSettings()

        ui = AutomationUi.buildScaffold(
            activity = this,
            title = "Dynamic Tracking",
            subtitle = "Track moving buttons, text, icons & images",
            toggleLabel = "Enable Dynamic Element Tracking",
            initialEnabled = s.dynamicTrackingEnabled
        ) { enabled ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(dynamicTrackingEnabled = enabled) })
            if (!enabled) RuntimeState.clearHighlights()
        }

        val addCard = AutomationUi.card(this)
        addCard.addView(AutomationUi.sectionTitle(this, "ADD TRACKED TARGET"))
        val btnAddText = AutomationUi.glassButton(this, "+ Add Target", true) { showAddDialog() }
        val btnCrop = AutomationUi.glassButton(this, "Crop Image Ref", false) {
            showAddImageRefChooser()
        }
        val btnSelectArea = AutomationUi.glassButton(this, "Draw Region", false) {
            SelectionOverlayService.startNewArea(this)
            Toast.makeText(this, "Drag 4 corners to save a reusable region", Toast.LENGTH_SHORT).show()
        }
        addCard.addView(btnAddText)
        addCard.addView(AutomationUi.buttonRow(this, btnCrop, btnSelectArea))
        ui.content.addView(addCard)

        val targetsCard = AutomationUi.card(this)
        targetsCard.addView(AutomationUi.sectionTitle(this, "TRACKED TARGETS"))
        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        targetsCard.addView(listContainer)
        ui.content.addView(targetsCard)

        renderTargets()
    }

    override fun onResume() {
        super.onResume()
        renderTargets()
    }

    private fun showAddImageRefChooser() {
        val options = arrayOf("Pick Screenshot / Image", "Capture Current Screen")
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ocr_add_image_ref))
            .setItems(options) { _, which ->
                if (which == 0) {
                    pickImageLauncher.launch(arrayOf("image/*"))
                } else {
                    val captureSvc = ScreenCaptureService.instance
                    if (captureSvc == null || !RuntimeState.screenCaptureActive.value) {
                        ProjectionPermissionActivity.launch(this, notifyReady = true)
                        return@setItems
                    }
                    lifecycleScope.launch {
                        val cap = captureSvc.captureFrameInfo(hideOverlaysTemporarily = true)
                        if (cap == null) {
                            Toast.makeText(this@DynamicTrackingActivity, "Could not capture screen frame", Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        val tempFile = File(cacheDir, "temp_track_ref_capture.png")
                        val ok = runCatching {
                            FileOutputStream(tempFile).use { fos ->
                                cap.bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
                            }
                        }.isSuccess
                        cap.bitmap.recycle()
                        if (ok) {
                            val intent = Intent(this@DynamicTrackingActivity, ReferenceCropActivity::class.java).apply {
                                putExtra(ReferenceCropActivity.EXTRA_TEMP_PATH, tempFile.absolutePath)
                            }
                            startActivity(intent)
                        }
                    }
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun renderTargets() {
        val repo = AiAutoClickerApp.instance.repository
        val targets = repo.loadTrackedTargets()
        RuntimeState.setTrackedTargets(targets)
        listContainer.removeAllViews()

        if (targets.isEmpty()) {
            listContainer.addView(
                AutomationUi.bodyText(this, "No tracked targets yet. Tap '+ Add Target' to track text, AI vision elements, regions, or images.", muted = true)
            )
            return
        }

        for (t in targets) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_monitor_btn)
                val p = DisplayHelper.dpToPx(this@DynamicTrackingActivity, 10f)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DisplayHelper.dpToPx(this@DynamicTrackingActivity, 8f) }
            }

            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(TextView(this).apply {
                text = t.name
                setTextColor(ContextCompat.getColor(this@DynamicTrackingActivity, R.color.text_primary))
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
            })
            val queryDesc = when (t.method) {
                TrackingMethod.OCR_TEXT -> "'${t.textQuery}' (${t.matchMode.label})"
                TrackingMethod.AI_VISION -> "AI: '${t.aiPrompt}'"
                TrackingMethod.IMAGE_TEMPLATE -> "Template match"
                TrackingMethod.MANUAL_REGION -> "Saved screen region"
            }
            titleCol.addView(TextView(this).apply {
                text = "${t.method.label} • $queryDesc\nStatus: ${t.lastStatus}"
                setTextColor(ContextCompat.getColor(this@DynamicTrackingActivity, R.color.text_secondary))
                textSize = 11f
            })
            top.addView(titleCol)
            top.addView(MaterialSwitch(this).apply {
                isChecked = t.enabled
                setOnCheckedChangeListener { _, checked ->
                    RuntimeState.setTrackedTargets(repo.upsertTrackedTarget(t.copy(enabled = checked)))
                }
            })
            row.addView(top)

            val btnScan = AutomationUi.glassButton(this, "Scan & Track", true) { scanTarget(t, tapAfter = false) }
            val btnTap = AutomationUi.glassButton(this, "Verify & Tap", false) { scanTarget(t, tapAfter = true) }
            val btnDel = AutomationUi.glassButton(this, "Delete", false) {
                RuntimeState.setTrackedTargets(repo.deleteTrackedTarget(t.id))
                renderTargets()
            }
            row.addView(AutomationUi.buttonRow(this, btnScan, btnTap, btnDel))
            listContainer.addView(row)
        }
    }

    private fun scanTarget(target: TrackedTarget, tapAfter: Boolean) {
        ui.statusText.text = "Scanning '${target.name}'..."
        lifecycleScope.launch {
            val res = AiAutoClickerApp.instance.coordinator.scanTargetOnce(target)
            when (res) {
                is TrackResult.Found -> {
                    ui.statusText.text = "Locked '${target.name}' ${(res.candidate.confidence * 100).toInt()}%"
                    Toast.makeText(
                        this@DynamicTrackingActivity,
                        "Found at (${res.candidate.rect.centerX()},${res.candidate.rect.centerY()})${if (res.moved) " [MOVED]" else ""}",
                        Toast.LENGTH_SHORT
                    ).show()
                    if (tapAfter) {
                        val gen = RuntimeState.bumpGeneration()
                        RuntimeState.setAutomationState(com.aiautoclicker.core.AutomationState.RUNNING)
                        AutoClickerAccessibilityService.instance?.performTap(
                            res.candidate.rect.centerX().toFloat(),
                            res.candidate.rect.centerY().toFloat(),
                            RuntimeState.settings.value.tapDurationMs,
                            gen
                        )
                        RuntimeState.setAutomationState(com.aiautoclicker.core.AutomationState.STOPPED)
                    }
                    renderTargets()
                }
                is TrackResult.Ambiguous -> {
                    ui.statusText.text = "Ambiguous — select target"
                    showDisambiguateDialog(target, res)
                    renderTargets()
                }
                is TrackResult.NotFound -> {
                    ui.statusText.text = res.reason
                    Toast.makeText(this@DynamicTrackingActivity, res.reason, Toast.LENGTH_SHORT).show()
                    renderTargets()
                }
            }
        }
    }

    private fun showDisambiguateDialog(target: TrackedTarget, amb: TrackResult.Ambiguous) {
        if (amb.candidates.isEmpty()) {
            Toast.makeText(this, amb.reason, Toast.LENGTH_LONG).show()
            return
        }
        val labels = amb.candidates.mapIndexed { idx, c ->
            "#${idx + 1} '${c.label}' at (${c.rect.centerX()},${c.rect.centerY()}) — ${(c.confidence * 100).toInt()}%"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Multiple Matches — Choose Target")
            .setItems(labels) { _, which ->
                val picked = amb.candidates[which]
                val repo = AiAutoClickerApp.instance.repository
                RuntimeState.setTrackedTargets(
                    repo.upsertTrackedTarget(
                        target.copy(
                            lastNormRect = picked.normRect,
                            lastConfidence = picked.confidence,
                            lastStatus = "User selected #${which + 1}"
                        )
                    )
                )
                renderTargets()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddDialog() {
        val repo = AiAutoClickerApp.instance.repository
        val areas = repo.loadTargetAreas()
        val refs = repo.loadSkipReferences()

        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = DisplayHelper.dpToPx(this@DynamicTrackingActivity, 16f)
            setPadding(p, p, p, 0)
        }
        val etName = AutomationUi.inputField(this, "Target name (e.g. Continue Button)")
        val spMethod = Spinner(this).apply {
            adapter = ArrayAdapter(this@DynamicTrackingActivity, android.R.layout.simple_spinner_dropdown_item, TrackingMethod.entries.map { it.label })
        }
        val etQuery = AutomationUi.inputField(this, "OCR text / AI goal (comma for multiple phrases)")
        val spMode = Spinner(this).apply {
            adapter = ArrayAdapter(this@DynamicTrackingActivity, android.R.layout.simple_spinner_dropdown_item, TextMatchMode.entries.map { it.label })
        }
        val spRegion = Spinner(this).apply {
            val items = listOf("Full Screen") + areas.map { it.name }
            adapter = ArrayAdapter(this@DynamicTrackingActivity, android.R.layout.simple_spinner_dropdown_item, items)
        }
        val spRef = Spinner(this).apply {
            val items = if (refs.isEmpty()) listOf("No cropped image refs") else refs.map { it.name }
            adapter = ArrayAdapter(this@DynamicTrackingActivity, android.R.layout.simple_spinner_dropdown_item, items)
        }
        val etConf = AutomationUi.inputField(this, "Min confidence % (55-99)", "80")

        wrap.addView(etName)
        wrap.addView(AutomationUi.bodyText(this, "Recognition method:", true))
        wrap.addView(spMethod)
        wrap.addView(etQuery)
        wrap.addView(AutomationUi.bodyText(this, "Text match mode:", true))
        wrap.addView(spMode)
        wrap.addView(AutomationUi.bodyText(this, "Search region:", true))
        wrap.addView(spRegion)
        wrap.addView(AutomationUi.bodyText(this, "Image reference (for Template mode):", true))
        wrap.addView(spRef)
        wrap.addView(etConf)

        AlertDialog.Builder(this)
            .setTitle("New Tracked Target")
            .setView(wrap)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val method = TrackingMethod.entries[spMethod.selectedItemPosition]
                val area = areas.getOrNull(spRegion.selectedItemPosition - 1)
                val ref = if (refs.isNotEmpty()) refs.getOrNull(spRef.selectedItemPosition) else null
                val name = etName.text.toString().trim().ifBlank { etQuery.text.toString().trim().ifBlank { "Target" } }
                val conf = (etConf.text.toString().toFloatOrNull() ?: 80f).coerceIn(55f, 99f) / 100f
                val target = TrackedTarget(
                    name = name,
                    method = method,
                    textQuery = etQuery.text.toString().trim(),
                    aiPrompt = etQuery.text.toString().trim(),
                    region = area?.rect,
                    templateRefId = ref?.id,
                    matchMode = TextMatchMode.entries[spMode.selectedItemPosition],
                    minConfidence = conf
                )
                RuntimeState.setTrackedTargets(repo.upsertTrackedTarget(target))
                renderTargets()
            }
            .show()
    }
}
