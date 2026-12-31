package com.aiautoclicker.ui

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.core.Macro
import com.aiautoclicker.core.MacroAction
import com.aiautoclicker.core.MacroActionType
import com.aiautoclicker.core.RepeatMode
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.databinding.ActivityMacroEditorBinding
import com.aiautoclicker.overlay.FloatingToolbarService
import com.aiautoclicker.util.DisplayHelper
import com.aiautoclicker.util.applySystemBarInsets
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MacroEditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMacroEditorBinding
    private var selectedMacroId: String? = null

    private val exportMacroLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val macro = currentMacro() ?: return@registerForActivityResult
        runCatching {
            val json = com.aiautoclicker.automation.MacroFormatCodec.exportToJson(macro)
            contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        }.onSuccess {
            Toast.makeText(this, "Exported '${macro.name}'", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "Export failed: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private val importMacroLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val raw = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        }.getOrDefault("")
        val parsed = com.aiautoclicker.automation.MacroFormatCodec.importFromJson(raw)
        parsed.onSuccess { imported ->
            val repo = AiAutoClickerApp.instance.repository
            RuntimeState.setMacros(repo.upsertMacro(imported))
            selectedMacroId = imported.id
            renderAll()
            Toast.makeText(this, "Imported '${imported.name}' (${imported.actions.size} steps)", Toast.LENGTH_SHORT).show()
        }.onFailure { err ->
            Toast.makeText(this, "Invalid macro file: ${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMacroEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(binding.root)

        val repo = AiAutoClickerApp.instance.repository
        binding.swAdvancedMacro.isChecked = repo.loadSettings().advancedMacroEnabled
        binding.swAdvancedMacro.setOnCheckedChangeListener { _, checked ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(advancedMacroEnabled = checked) })
        }
        binding.btnImportMacro.setOnClickListener {
            importMacroLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
        binding.btnExportMacro.setOnClickListener {
            val macro = currentMacro()
            if (macro == null) {
                Toast.makeText(this, "Create a macro first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val safeName = macro.name.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "macro" }
            exportMacroLauncher.launch("${safeName}.clicxy.json")
        }

        binding.btnBack.setOnClickListener { finish() }
        binding.btnAiCreateMacro.setOnClickListener { showAiCreateMacroDialog() }
        binding.btnNewMacro.setOnClickListener { showCreateMacroDialog() }
        binding.btnRenameMacro.setOnClickListener { showRenameMacroDialog() }
        binding.btnDuplicateMacro.setOnClickListener { duplicateSelectedMacro() }
        binding.btnDeleteMacro.setOnClickListener { deleteSelectedMacro() }
        binding.btnAddAction.setOnClickListener { showActionDialog(existing = null) }
        binding.btnToggleMarkers.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Grant overlay permission first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (RuntimeState.tapMarkersVisible.value) {
                FloatingToolbarService.hideMarkers(this)
                Toast.makeText(this, "Tap markers hidden", Toast.LENGTH_SHORT).show()
            } else {
                FloatingToolbarService.showMarkers(this)
                Toast.makeText(this, "Tap markers shown on screen", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnClearMarkers.setOnClickListener {
            FloatingToolbarService.clearMarkers(this)
            Toast.makeText(this, "All tap points removed", Toast.LENGTH_SHORT).show()
        }

        lifecycleScope.launch {
            RuntimeState.tapMarkersVisible.collectLatest { visible ->
                updateMarkersButtonUi(visible)
            }
        }
        lifecycleScope.launch {
            RuntimeState.macroStepStatuses.collectLatest {
                renderAll()
            }
        }

        binding.rgRepeatMode.setOnCheckedChangeListener { _, checkedId ->
            binding.layoutRepeatCount.visibility = if (checkedId == R.id.rbCount) View.VISIBLE else View.GONE
            applyRepeatSettings()
        }
        binding.btnSaveRepeat.setOnClickListener {
            applyRepeatSettings()
            Toast.makeText(this, "Repeat settings saved", Toast.LENGTH_SHORT).show()
        }

        val existingMacros = repo.loadMacros()
        selectedMacroId = repo.loadSettings().activeMacroId
            ?.takeIf { id -> existingMacros.any { it.id == id } }
            ?: existingMacros.firstOrNull()?.id

        renderAll()
        updateMarkersButtonUi(RuntimeState.tapMarkersVisible.value)
        com.aiautoclicker.util.UiEffects.animateEntrance(binding.root, startDelayMs = 10L)
    }

    private fun updateMarkersButtonUi(visible: Boolean) {
        val activeFg = ContextCompat.getColor(this, R.color.text_primary)
        val brightAccent = ContextCompat.getColor(this, R.color.teal_bright)
        binding.btnToggleMarkers.text = if (visible) "Hide Markers" else "Show Markers"
        binding.btnToggleMarkers.backgroundTintList = null
        binding.btnToggleMarkers.setBackgroundResource(if (visible) R.drawable.bg_btn_primary_glass else R.drawable.bg_btn_secondary_glass)
        binding.btnToggleMarkers.setTextColor(if (visible) activeFg else brightAccent)
        binding.btnToggleMarkers.iconTint = android.content.res.ColorStateList.valueOf(if (visible) activeFg else brightAccent)
    }

    override fun onResume() {
        super.onResume()
        renderAll()
        updateMarkersButtonUi(RuntimeState.tapMarkersVisible.value)
    }

    private fun currentMacro(): Macro? {
        val list = AiAutoClickerApp.instance.repository.loadMacros()
        return list.firstOrNull { it.id == selectedMacroId } ?: list.firstOrNull()
    }

    private fun renderAll() {
        val repo = AiAutoClickerApp.instance.repository
        val macros = repo.loadMacros()
        RuntimeState.setMacros(macros)

        binding.containerMacroList.removeAllViews()
        binding.tvNoMacros.visibility = if (macros.isEmpty()) View.VISIBLE else View.GONE

        for (macro in macros) {
            val isSelected = macro.id == selectedMacroId
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(
                    ContextCompat.getColor(
                        this@MacroEditorActivity,
                        if (isSelected) R.color.row_selected_bg else R.color.row_normal_bg
                    )
                )
                setPadding(
                    DisplayHelper.dpToPx(context, 10f),
                    DisplayHelper.dpToPx(context, 8f),
                    DisplayHelper.dpToPx(context, 10f),
                    DisplayHelper.dpToPx(context, 8f)
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DisplayHelper.dpToPx(context, 6f) }
                setOnClickListener {
                    selectedMacroId = macro.id
                    val updated = repo.updateSettings { it.copy(activeMacroId = macro.id) }
                    RuntimeState.setSettings(updated)
                    renderAll()
                }
            }

            val tv = TextView(this).apply {
                text = macro.name + if (isSelected) "  (Active)" else ""
                setTextColor(
                    ContextCompat.getColor(
                        this@MacroEditorActivity,
                        if (isSelected) R.color.gold_bright else R.color.text_primary
                    )
                )
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val meta = TextView(this).apply {
                text = "${macro.actions.size} actions"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 11f
            }
            row.addView(tv)
            row.addView(meta)
            binding.containerMacroList.addView(row)
        }

        val active = currentMacro()
        if (active == null) {
            binding.cardEditor.visibility = View.GONE
            return
        }
        selectedMacroId = active.id
        binding.cardEditor.visibility = View.VISIBLE
        binding.tvEditingMacroName.text = active.name

        when (active.repeatMode) {
            RepeatMode.ONCE -> binding.rgRepeatMode.check(R.id.rbOnce)
            RepeatMode.COUNT -> binding.rgRepeatMode.check(R.id.rbCount)
            RepeatMode.INFINITE -> binding.rgRepeatMode.check(R.id.rbInfinite)
        }
        binding.layoutRepeatCount.visibility = if (active.repeatMode == RepeatMode.COUNT) View.VISIBLE else View.GONE
        binding.etRepeatCount.setText(active.repeatCount.toString())

        renderActions(active)
    }

    private fun renderActions(macro: Macro) {
        binding.containerActions.removeAllViews()
        binding.tvNoActions.visibility = if (macro.actions.isEmpty()) View.VISIBLE else View.GONE
        val metrics = DisplayHelper.getMetrics(this)

        macro.actions.forEachIndexed { index, action ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.parseColor("#141418"))
                setPadding(
                    DisplayHelper.dpToPx(context, 6f),
                    DisplayHelper.dpToPx(context, 6f),
                    DisplayHelper.dpToPx(context, 4f),
                    DisplayHelper.dpToPx(context, 6f)
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DisplayHelper.dpToPx(context, 6f) }
            }

            val sw = MaterialSwitch(this).apply {
                isChecked = action.enabled
                setOnCheckedChangeListener { _, checked ->
                    mutateActions { list ->
                        list.map { if (it.id == action.id) it.copy(enabled = checked) else it }
                    }
                }
            }
            card.addView(sw)

            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = DisplayHelper.dpToPx(context, 6f)
                }
                setOnClickListener { showActionDialog(existing = action) }
            }
            val stepStatus = RuntimeState.macroStepStatuses.value[action.id]
            val title = TextView(this).apply {
                text = "${index + 1}. ${action.label}" + (if (!stepStatus.isNullOrBlank()) "  [$stepStatus]" else "")
                setTextColor(Color.parseColor(if (action.enabled) "#F0F9FF" else "#5A7B96"))
                textSize = 12.5f
            }
            val detail = when (action.type) {
                MacroActionType.FIXED_TAP -> {
                    val px = (action.normX * metrics.width).roundToInt()
                    val py = (action.normY * metrics.height).roundToInt()
                    "Tap ($px, $py) • pre ${action.delayBeforeMs}ms • post ${action.delayAfterMs}ms"
                }

                MacroActionType.LONG_PRESS -> {
                    val px = (action.normX * metrics.width).roundToInt()
                    val py = (action.normY * metrics.height).roundToInt()
                    "Long Press ($px, $py) • ${action.durationMs}ms"
                }

                MacroActionType.SWIPE -> {
                    val x1 = (action.normX * metrics.width).roundToInt()
                    val y1 = (action.normY * metrics.height).roundToInt()
                    val x2 = (action.endNormX * metrics.width).roundToInt()
                    val y2 = (action.endNormY * metrics.height).roundToInt()
                    "Swipe ($x1,$y1)→($x2,$y2) • ${action.durationMs}ms"
                }

                MacroActionType.OCR_MATCH -> {
                    "OCR '${action.fixedText.orEmpty().ifBlank { "area text" }}' • pre ${action.delayBeforeMs}ms • post ${action.delayAfterMs}ms"
                }

                MacroActionType.WAIT_TEXT -> {
                    "Wait Text '${action.fixedText.orEmpty()}' (${action.matchModeName}) • timeout ${action.timeoutMs / 1000}s"
                }

                MacroActionType.WAIT_IMAGE -> {
                    "Wait Image '${action.templateRefId.orEmpty()}' • timeout ${action.timeoutMs / 1000}s"
                }

                MacroActionType.DELAY -> {
                    "Wait ${action.durationMs}ms"
                }

                MacroActionType.REPEAT -> {
                    "Repeat ${action.repeatCount}× from #${action.repeatFromIndex + 1}"
                }
            }
            val sub = TextView(this).apply {
                text = detail
                setTextColor(Color.parseColor("#9FC5E0"))
                textSize = 10.5f
            }
            col.addView(title)
            col.addView(sub)
            card.addView(col)

            val btnDup = ImageButton(this).apply {
                setImageResource(R.drawable.ic_copy)
                setColorFilter(Color.parseColor("#7DD3FC"))
                background = null
                val s = DisplayHelper.dpToPx(context, 26f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                contentDescription = "Duplicate step"
                setOnClickListener {
                    val copy = action.copy(id = java.util.UUID.randomUUID().toString(), label = "${action.label} (Copy)")
                    mutateActions { list ->
                        val m = list.toMutableList()
                        m.add((index + 1).coerceAtMost(m.size), copy)
                        m
                    }
                }
            }
            val btnUp = ImageButton(this).apply {
                setImageResource(R.drawable.ic_arrow_up)
                setColorFilter(Color.parseColor("#94A3B8"))
                background = null
                val s = DisplayHelper.dpToPx(context, 26f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                isEnabled = index > 0
                alpha = if (index > 0) 1f else 0.3f
                setOnClickListener { moveAction(index, -1) }
            }
            val btnDown = ImageButton(this).apply {
                setImageResource(R.drawable.ic_arrow_down)
                setColorFilter(Color.parseColor("#94A3B8"))
                background = null
                val s = DisplayHelper.dpToPx(context, 26f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                isEnabled = index < macro.actions.lastIndex
                alpha = if (index < macro.actions.lastIndex) 1f else 0.3f
                setOnClickListener { moveAction(index, +1) }
            }
            val btnDel = ImageButton(this).apply {
                setImageResource(R.drawable.ic_delete)
                setColorFilter(Color.parseColor("#FB7185"))
                background = null
                val s = DisplayHelper.dpToPx(context, 26f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                setOnClickListener {
                    mutateActions { list -> list.filterNot { it.id == action.id } }
                }
            }
            card.addView(btnDup)
            card.addView(btnUp)
            card.addView(btnDown)
            card.addView(btnDel)
            binding.containerActions.addView(card)
        }
    }

    private fun moveAction(index: Int, delta: Int) {
        mutateActions { list ->
            val target = (index + delta).coerceIn(0, list.lastIndex)
            if (target == index) list else {
                val m = list.toMutableList()
                val item = m.removeAt(index)
                m.add(target, item)
                m
            }
        }
    }

    private fun mutateActions(transform: (List<MacroAction>) -> List<MacroAction>) {
        val active = currentMacro() ?: return
        val updated = active.copy(actions = transform(active.actions))
        val repo = AiAutoClickerApp.instance.repository
        RuntimeState.setMacros(repo.upsertMacro(updated))
        renderAll()
    }

    private fun applyRepeatSettings() {
        val active = currentMacro() ?: return
        val mode = when (binding.rgRepeatMode.checkedRadioButtonId) {
            R.id.rbCount -> RepeatMode.COUNT
            R.id.rbInfinite -> RepeatMode.INFINITE
            else -> RepeatMode.ONCE
        }
        val count = binding.etRepeatCount.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 1
        val repo = AiAutoClickerApp.instance.repository
        val updated = active.copy(repeatMode = mode, repeatCount = count)
        RuntimeState.setMacros(repo.upsertMacro(updated))
    }

    private fun showCreateMacroDialog() {
        val input = EditText(this).apply {
            hint = "Macro name"
            setText("Macro ${AiAutoClickerApp.instance.repository.loadMacros().size + 1}")
        }
        AlertDialog.Builder(this)
            .setTitle("New Macro")
            .setView(input)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim().ifBlank { "Untitled Macro" }
                val macro = Macro(name = name)
                val repo = AiAutoClickerApp.instance.repository
                val list = repo.upsertMacro(macro)
                RuntimeState.setMacros(list)
                selectedMacroId = macro.id
                RuntimeState.setSettings(repo.updateSettings { it.copy(activeMacroId = macro.id) })
                renderAll()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showRenameMacroDialog() {
        val active = currentMacro() ?: return
        val input = EditText(this).apply { setText(active.name) }
        AlertDialog.Builder(this)
            .setTitle("Rename Macro")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim().ifBlank { active.name }
                val repo = AiAutoClickerApp.instance.repository
                RuntimeState.setMacros(repo.upsertMacro(active.copy(name = name)))
                renderAll()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun duplicateSelectedMacro() {
        val active = currentMacro() ?: return
        val repo = AiAutoClickerApp.instance.repository
        val copy = repo.duplicateMacro(active.id) ?: return
        selectedMacroId = copy.id
        RuntimeState.setMacros(repo.loadMacros())
        RuntimeState.setSettings(repo.updateSettings { it.copy(activeMacroId = copy.id) })
        Toast.makeText(this, "Duplicated '${copy.name}'", Toast.LENGTH_SHORT).show()
        renderAll()
    }

    private fun deleteSelectedMacro() {
        val active = currentMacro() ?: return
        AlertDialog.Builder(this)
            .setTitle("Delete Macro?")
            .setMessage("Delete '${active.name}' and all its actions?")
            .setPositiveButton("Delete") { _, _ ->
                val repo = AiAutoClickerApp.instance.repository
                val remaining = repo.deleteMacro(active.id)
                RuntimeState.setMacros(remaining)
                selectedMacroId = remaining.firstOrNull()?.id
                renderAll()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showActionDialog(existing: MacroAction?) {
        val active = currentMacro() ?: return
        val metrics = DisplayHelper.getMetrics(this)
        val pad = DisplayHelper.dpToPx(this, 14f)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }

        val types = MacroActionType.values()
        val typeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MacroEditorActivity,
                android.R.layout.simple_spinner_dropdown_item,
                types.map { it.name.replace('_', ' ') }
            )
            setSelection(existing?.type?.ordinal ?: 0)
        }
        root.addView(makeLabel("Action type:"))
        root.addView(typeSpinner)

        val etLabel = EditText(this).apply {
            hint = "Label"
            setText(existing?.label ?: "")
        }
        root.addView(makeLabel("Label:"))
        root.addView(etLabel)

        val etX = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "X pixels"
            setText(((existing?.normX ?: 0.5f) * metrics.width).roundToInt().toString())
        }
        val etY = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Y pixels"
            setText(((existing?.normY ?: 0.5f) * metrics.height).roundToInt().toString())
        }
        val coordRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(etX, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(etY, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(makeLabel("Start / tap coordinates X / Y (px):"))
        root.addView(coordRow)

        val etEndX = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "End X"
            setText(((existing?.endNormX ?: 0.5f) * metrics.width).roundToInt().toString())
        }
        val etEndY = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "End Y"
            setText(((existing?.endNormY ?: 0.25f) * metrics.height).roundToInt().toString())
        }
        val endCoordRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(etEndX, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(etEndY, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(makeLabel("Swipe end coordinates X2 / Y2 (px):"))
        root.addView(endCoordRow)

        val etText = EditText(this).apply {
            hint = "OCR / Wait text (optional if area chosen)"
            setText(existing?.fixedText.orEmpty())
        }
        root.addView(makeLabel("OCR / Wait target text:"))
        root.addView(etText)

        val matchModes = com.aiautoclicker.automation.TextMatchMode.entries
        val spMatchMode = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MacroEditorActivity,
                android.R.layout.simple_spinner_dropdown_item,
                matchModes.map { it.label }
            )
            val pre = matchModes.indexOfFirst { it.name == existing?.matchModeName }
            setSelection(if (pre >= 0) pre else 1)
        }
        root.addView(makeLabel("Text match mode:"))
        root.addView(spMatchMode)

        val refs = AiAutoClickerApp.instance.repository.loadSkipReferences()
        val refLabels = listOf("None") + refs.map { it.name }
        val refSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MacroEditorActivity,
                android.R.layout.simple_spinner_dropdown_item,
                refLabels
            )
            val preIdx = refs.indexOfFirst { it.id == existing?.templateRefId || it.name.equals(existing?.templateRefId, true) }
            setSelection(if (preIdx >= 0) preIdx + 1 else 0)
        }
        root.addView(makeLabel("Image reference (for WAIT IMAGE):"))
        root.addView(refSpinner)

        val areas = AiAutoClickerApp.instance.repository.loadTargetAreas()
        val areaLabels = listOf("None") + areas.map { it.name }
        val areaSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MacroEditorActivity,
                android.R.layout.simple_spinner_dropdown_item,
                areaLabels
            )
            val preIdx = areas.indexOfFirst { it.id == existing?.targetAreaId }
            setSelection(if (preIdx >= 0) preIdx + 1 else 0)
        }
        root.addView(makeLabel("Or read text from saved area:"))
        root.addView(areaSpinner)

        val etTimeout = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((existing?.timeoutMs ?: 15_000L).toString())
        }
        root.addView(makeLabel("Condition timeout (ms):"))
        root.addView(etTimeout)

        val etDuration = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((existing?.durationMs ?: 500L).toString())
        }
        root.addView(makeLabel("Delay / Long Press / Swipe duration (ms):"))
        root.addView(etDuration)

        val etRepeatCnt = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((existing?.repeatCount ?: 2).toString())
        }
        val etRepeatFrom = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(((existing?.repeatFromIndex ?: 0) + 1).toString())
        }
        val repRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(etRepeatCnt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(etRepeatFrom, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(makeLabel("Repeat count / from action #:"))
        root.addView(repRow)

        val etPre = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((existing?.delayBeforeMs ?: 100L).toString())
        }
        val etPost = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((existing?.delayAfterMs ?: 200L).toString())
        }
        val delayRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(etPre, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(etPost, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(makeLabel("Delay before / after action (ms):"))
        root.addView(delayRow)

        val scroll = android.widget.ScrollView(this).apply { addView(root) }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add Action" else "Edit Action")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                val chosenType = types[typeSpinner.selectedItemPosition]
                val areaIdx = areaSpinner.selectedItemPosition - 1
                val areaId = if (areaIdx in areas.indices) areas[areaIdx].id else null
                val refIdx = refSpinner.selectedItemPosition - 1
                val refId = if (refIdx in refs.indices) refs[refIdx].id else existing?.templateRefId
                val xPx = etX.text.toString().toFloatOrNull() ?: (metrics.width / 2f)
                val yPx = etY.text.toString().toFloatOrNull() ?: (metrics.height / 2f)
                val x2Px = etEndX.text.toString().toFloatOrNull() ?: (metrics.width / 2f)
                val y2Px = etEndY.text.toString().toFloatOrNull() ?: (metrics.height * 0.25f)
                val defaultLabel = when (chosenType) {
                    MacroActionType.FIXED_TAP -> "Tap (${xPx.roundToInt()}, ${yPx.roundToInt()})"
                    MacroActionType.LONG_PRESS -> "Long Press (${xPx.roundToInt()}, ${yPx.roundToInt()})"
                    MacroActionType.SWIPE -> "Swipe"
                    MacroActionType.OCR_MATCH -> "OCR Match"
                    MacroActionType.WAIT_TEXT -> "Wait Text"
                    MacroActionType.WAIT_IMAGE -> "Wait Image"
                    MacroActionType.DELAY -> "Delay ${etDuration.text}ms"
                    MacroActionType.REPEAT -> "Repeat ${etRepeatCnt.text}×"
                }
                val action = (existing ?: MacroAction(type = chosenType, label = defaultLabel)).copy(
                    type = chosenType,
                    label = etLabel.text.toString().trim().ifBlank { defaultLabel },
                    normX = (xPx / metrics.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                    normY = (yPx / metrics.height.coerceAtLeast(1)).coerceIn(0f, 1f),
                    endNormX = (x2Px / metrics.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                    endNormY = (y2Px / metrics.height.coerceAtLeast(1)).coerceIn(0f, 1f),
                    fixedText = etText.text.toString().trim().ifBlank { null },
                    targetAreaId = areaId,
                    templateRefId = refId,
                    matchModeName = matchModes[spMatchMode.selectedItemPosition].name,
                    timeoutMs = etTimeout.text.toString().toLongOrNull()?.coerceIn(1_000L, 120_000L) ?: 15_000L,
                    durationMs = etDuration.text.toString().toLongOrNull()?.coerceAtLeast(0L) ?: 500L,
                    repeatCount = etRepeatCnt.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 2,
                    repeatFromIndex = ((etRepeatFrom.text.toString().toIntOrNull() ?: 1) - 1).coerceAtLeast(0),
                    delayBeforeMs = etPre.text.toString().toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                    delayAfterMs = etPost.text.toString().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                )
                val err = com.aiautoclicker.automation.MacroFormatCodec.validateStep(action)
                if (err != null) {
                    Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                mutateActions { list ->
                    if (existing == null) list + action
                    else list.map { if (it.id == existing.id) action else it }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAiCreateMacroDialog() {
        val app = AiAutoClickerApp.instance
        val keyStore = app.aiKeyStore
        if (!keyStore.hasApiKey()) {
            AlertDialog.Builder(this)
                .setTitle("Gemini API Key Needed")
                .setMessage("Add your free Google AI Studio API key in Settings to generate macros from prompts.")
                .setPositiveButton("Open Settings") { _, _ ->
                    startActivity(android.content.Intent(this, SettingsActivity::class.java))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        val pad = DisplayHelper.dpToPx(this, 14f)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val hintTv = TextView(this).apply {
            text = "Describe what the macro should do (e.g. \"Tap Next, wait 2 seconds, tap Claim, repeat 10 times\"):"
            setTextColor(Color.parseColor("#B0A899"))
            textSize = 11.5f
            setPadding(0, 0, 0, DisplayHelper.dpToPx(context, 8f))
        }
        val etPrompt = EditText(this).apply {
            hint = "Tap the Play button, wait 3s, tap Claim..."
            minLines = 3
            maxLines = 5
            gravity = Gravity.TOP or Gravity.START
            setTextColor(Color.parseColor("#F8F5EC"))
            setHintTextColor(Color.parseColor("#6F6A60"))
        }
        val captureActive = RuntimeState.screenCaptureActive.value &&
            com.aiautoclicker.service.ScreenCaptureService.instance != null
        val cbAttachShot = android.widget.CheckBox(this).apply {
            text = if (captureActive) {
                "Attach current screen for exact coordinates"
            } else {
                "Attach current screen (start Screen Capture first)"
            }
            isEnabled = captureActive
            isChecked = false
            setTextColor(
                ContextCompat.getColor(
                    this@MacroEditorActivity,
                    if (captureActive) R.color.gold_bright else R.color.text_muted
                )
            )
            textSize = 11.5f
        }
        container.addView(hintTv)
        container.addView(etPrompt)
        container.addView(cbAttachShot)

        AlertDialog.Builder(this)
            .setTitle("AI Create Macro (Free Gemini)")
            .setView(container)
            .setPositiveButton("Generate") { _, _ ->
                val prompt = etPrompt.text.toString().trim()
                if (prompt.isEmpty()) {
                    Toast.makeText(this, "Enter a macro description first", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val s = RuntimeState.settings.value
                val wallNow = System.currentTimeMillis()
                val gate = app.aiRateLimiter.canCall(
                    wallNow,
                    s.aiMinCooldownSec,
                    keyStore.getCallsToday(),
                    s.aiDailyCallLimit
                )
                if (gate != null && gate != "Cooldown") {
                    Toast.makeText(this, gate, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }

                binding.btnAiCreateMacro.isEnabled = false
                binding.btnAiCreateMacro.text = "Creating..."
                Toast.makeText(this, "Generating macro with Gemini...", Toast.LENGTH_SHORT).show()

                lifecycleScope.launch {
                    val shotBmp = if (cbAttachShot.isChecked) {
                        com.aiautoclicker.service.ScreenCaptureService.instance
                            ?.captureFrameInfo(hideOverlaysTemporarily = false)?.bitmap
                    } else null
                    val res = try {
                        com.aiautoclicker.ai.GeminiVisionClient.generateMacroFromPrompt(
                            userPrompt = prompt,
                            screenshot = shotBmp,
                            apiKey = keyStore.getApiKey(),
                            modelId = s.aiModelId
                        )
                    } finally {
                        shotBmp?.recycle()
                    }
                    binding.btnAiCreateMacro.isEnabled = true
                    binding.btnAiCreateMacro.text = "AI Create"

                    when (res) {
                        is com.aiautoclicker.ai.AiCallResult.Success -> {
                            val gm = res.value
                            keyStore.recordCall()
                            app.aiRateLimiter.markCalled(System.currentTimeMillis())
                            val repeatMode = when (gm.repeatMode) {
                                "COUNT" -> RepeatMode.COUNT
                                "INFINITE" -> RepeatMode.INFINITE
                                else -> RepeatMode.ONCE
                            }
                            val actions = gm.actions.map { a ->
                                val t = when (a.type) {
                                    "OCR_MATCH" -> MacroActionType.OCR_MATCH
                                    "DELAY" -> MacroActionType.DELAY
                                    "REPEAT" -> MacroActionType.REPEAT
                                    else -> MacroActionType.FIXED_TAP
                                }
                                MacroAction(
                                    type = t,
                                    label = a.label,
                                    enabled = true,
                                    delayBeforeMs = a.delayBeforeMs,
                                    delayAfterMs = a.delayAfterMs,
                                    normX = a.normX,
                                    normY = a.normY,
                                    fixedText = a.fixedText,
                                    durationMs = a.durationMs,
                                    repeatCount = a.repeatCount,
                                    repeatFromIndex = a.repeatFromIndex
                                )
                            }
                            val newMacro = Macro(
                                name = gm.name,
                                actions = actions,
                                repeatMode = repeatMode,
                                repeatCount = gm.repeatCount
                            )
                            val repo = app.repository
                            RuntimeState.setMacros(repo.upsertMacro(newMacro))
                            selectedMacroId = newMacro.id
                            RuntimeState.setSettings(repo.updateSettings { it.copy(activeMacroId = newMacro.id) })
                            renderAll()
                            Toast.makeText(
                                this@MacroEditorActivity,
                                "Created '${newMacro.name}' with ${actions.size} step(s)!",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        is com.aiautoclicker.ai.AiCallResult.RateLimited -> {
                            app.aiRateLimiter.markRateLimited(System.currentTimeMillis(), res.retryAfterMs)
                            Toast.makeText(this@MacroEditorActivity, res.message, Toast.LENGTH_LONG).show()
                        }
                        is com.aiautoclicker.ai.AiCallResult.Error -> {
                            Toast.makeText(this@MacroEditorActivity, "AI error: ${res.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun makeLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor("#94A3B8"))
        textSize = 11f
        setPadding(0, DisplayHelper.dpToPx(context, 6f), 0, 0)
    }
}
