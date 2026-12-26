package com.aiautoclicker.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.core.AutomationMode
import com.aiautoclicker.core.AutomationState
import com.aiautoclicker.core.Macro
import com.aiautoclicker.core.MacroAction
import com.aiautoclicker.core.MacroActionType
import com.aiautoclicker.core.PixelRect
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.TapMarker
import com.aiautoclicker.core.ToolbarLayout
import com.aiautoclicker.ui.AutoSkipActivity
import com.aiautoclicker.ui.MacroEditorActivity
import com.aiautoclicker.ui.ProjectionPermissionActivity
import com.aiautoclicker.ui.SettingsActivity
import com.aiautoclicker.util.DisplayHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

class FloatingToolbarService : Service() {

    private lateinit var windowManager: WindowManager
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var toolbarView: View? = null
    private var toolbarParams: WindowManager.LayoutParams? = null
    private var collapsedHandleView: View? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var highlightView: HighlightOverlayView? = null
    private var hudView: TextView? = null
    private var hudParams: WindowManager.LayoutParams? = null

    private var playPauseIcon: ImageView? = null
    private var playPauseLabel: TextView? = null
    private var skipIcon: ImageView? = null
    private var skipLabel: TextView? = null
    private var currentToolbarLayout: ToolbarLayout? = null
    private var isCollapsed: Boolean = false
    private var touchSlop: Int = 12

    private val tapMarkerViews = linkedMapOf<String, Pair<View, WindowManager.LayoutParams>>()
    private var tapMarkers: List<TapMarker> = emptyList()

    private val overlayVisibilityCallback: (Boolean) -> Unit = { visible ->
        val vis = if (visible) View.VISIBLE else View.INVISIBLE
        toolbarView?.visibility = vis
        collapsedHandleView?.visibility = vis
        highlightView?.visibility = vis
        hudView?.visibility = if (visible && RuntimeState.settings.value.showFloatingDiagnostics) View.VISIBLE else View.INVISIBLE
        for ((markerView, _) in tapMarkerViews.values) {
            markerView.visibility = vis
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        tapMarkers = AiAutoClickerApp.instance.repository.loadTapMarkers()

        RuntimeState.registerOverlayVisibilityCallback(overlayVisibilityCallback)
        observeRuntimeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE_ALL -> {
                removeAllOverlays()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_EXIT_APP -> {
                performFullExit()
                return START_NOT_STICKY
            }

            ACTION_ADD_TAP_MARKER -> {
                if (canDrawOverlays()) {
                    ensureHighlightOverlay()
                    addTapMarkerOnScreen()
                }
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_MARKERS -> {
                if (canDrawOverlays()) {
                    toggleTapMarkers()
                }
                return START_NOT_STICKY
            }

            else -> {
                if (!canDrawOverlays()) {
                    Toast.makeText(this, "Grant overlay permission first", Toast.LENGTH_SHORT).show()
                    stopSelf()
                    return START_NOT_STICKY
                }
                ensureHighlightOverlay()
                val settings = RuntimeState.settings.value
                isCollapsed = settings.toolbarCollapsed
                currentToolbarLayout = settings.toolbarLayout
                if (isCollapsed) {
                    showCollapsedHandle()
                } else {
                    showExpandedToolbar(settings.toolbarLayout)
                }
                RuntimeState.setOverlayMenuVisible(true)
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        clampToolbarInsideScreen()
        clampHandleInsideScreen()
        repositionAllTapMarkers()
    }

    override fun onDestroy() {
        RuntimeState.unregisterOverlayVisibilityCallback(overlayVisibilityCallback)
        removeAllOverlays()
        serviceScope.cancel()
        RuntimeState.setOverlayMenuVisible(false)
        instance = null
        super.onDestroy()
    }

    private fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(this)

    private fun observeRuntimeState() {
        serviceScope.launch {
            RuntimeState.automationState.collectLatest { state ->
                updatePlayPauseUi(state)
            }
        }
        serviceScope.launch {
            RuntimeState.settings.collectLatest { settings ->
                updateSkipUi(settings.autoSkipEnabled)
                if (toolbarView != null && currentToolbarLayout != settings.toolbarLayout && !isCollapsed) {
                    currentToolbarLayout = settings.toolbarLayout
                    showExpandedToolbar(settings.toolbarLayout)
                }
                if (settings.showFloatingDiagnostics && RuntimeState.overlayMenuVisible.value) {
                    ensureHudOverlay()
                } else {
                    removeHudOverlay()
                }
            }
        }
        serviceScope.launch {
            RuntimeState.highlights.collectLatest { boxes ->
                highlightView?.setBoxes(boxes)
            }
        }
        serviceScope.launch {
            RuntimeState.diagnostics.collectLatest { diag ->
                hudView?.text = buildString {
                    append(if (diag.isTestMode) "[TEST] " else "")
                    append(diag.statusMessage)
                    if (diag.targetText.isNotBlank()) {
                        append("\nTarget: ${diag.targetText.take(22)}")
                    }
                    if (diag.similarity > 0f) {
                        append("  ${"%.0f".format(diag.similarity)}%")
                    }
                    if (diag.autoSkipStatus.displayLabel != "Disabled") {
                        append("\nSkip: ${diag.autoSkipStatus.displayLabel}")
                    }
                }
            }
        }
    }

    private fun overlayWindowType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun ensureHighlightOverlay() {
        if (highlightView != null) return
        val hv = HighlightOverlayView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        runCatching {
            windowManager.addView(hv, lp)
            highlightView = hv
        }
    }

    private fun ensureHudOverlay() {
        if (hudView != null) return
        val metrics = DisplayHelper.getMetrics(this)
        val tv = TextView(this).apply {
            setBackgroundResource(R.drawable.bg_toolbar)
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 10.5f
            setPadding(
                DisplayHelper.dpToPx(context, 10f),
                DisplayHelper.dpToPx(context, 6f),
                DisplayHelper.dpToPx(context, 10f),
                DisplayHelper.dpToPx(context, 6f)
            )
            maxWidth = (metrics.width * 0.72f).toInt()
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = metrics.usableBounds.top + DisplayHelper.dpToPx(this@FloatingToolbarService, 8f)
        }
        runCatching {
            windowManager.addView(tv, lp)
            hudView = tv
            hudParams = lp
        }
    }

    private fun removeHudOverlay() {
        hudView?.let { runCatching { windowManager.removeView(it) } }
        hudView = null
        hudParams = null
    }

    private fun showExpandedToolbar(layoutMode: ToolbarLayout) {
        removeCollapsedHandle()
        val prevX = toolbarParams?.x
        val prevY = toolbarParams?.y
        removeToolbarView()

        val metrics = DisplayHelper.getMetrics(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_toolbar)
            elevation = DisplayHelper.dpToPx(context, 8f).toFloat()
            setPadding(
                DisplayHelper.dpToPx(context, 4f),
                DisplayHelper.dpToPx(context, 4f),
                DisplayHelper.dpToPx(context, 4f),
                DisplayHelper.dpToPx(context, 4f)
            )
        }

        // Dedicated draggable grip strip at top
        val dragStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, DisplayHelper.dpToPx(context, 3f), 0, DisplayHelper.dpToPx(context, 4f))
            contentDescription = "Drag toolbar"
        }
        val dragIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_drag)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#64748B"))
            val s = DisplayHelper.dpToPx(context, 16f)
            layoutParams = LinearLayout.LayoutParams(s, s)
        }
        dragStrip.addView(dragIcon)
        container.addView(dragStrip)

        val grid = GridLayout(this).apply {
            columnCount = if (layoutMode == ToolbarLayout.TWO_COLUMN) 2 else 1
        }

        val btnPlay = createToolbarItem(R.drawable.ic_play, getString(R.string.tb_play), "#14B8A6") {
            handlePlayPauseClicked()
        }
        playPauseIcon = btnPlay.findViewWithTag("icon")
        playPauseLabel = btnPlay.findViewWithTag("label")
        grid.addView(btnPlay)

        grid.addView(createToolbarItem(R.drawable.ic_stop, getString(R.string.tb_stop), "#F59E0B") {
            AiAutoClickerApp.instance.automationEngine.stop(releaseCapture = true)
            Toast.makeText(this, "Automation stopped", Toast.LENGTH_SHORT).show()
        })

        grid.addView(createToolbarItem(R.drawable.ic_area, getString(R.string.tb_area), "#2DD4BF") {
            SelectionOverlayService.startNewArea(this)
        })

        grid.addView(createToolbarItem(R.drawable.ic_point, getString(R.string.tb_point), "#38BDF8") {
            addTapMarkerOnScreen()
        })

        grid.addView(createToolbarItem(R.drawable.ic_macro, getString(R.string.tb_macro), "#A78BFA") {
            openActivityFromOverlay(MacroEditorActivity::class.java)
        })

        val btnSkip = createToolbarItem(R.drawable.ic_skip, getString(R.string.tb_skip), "#94A3B8") {
            handleQuickToggleAutoSkip()
        }
        skipIcon = btnSkip.findViewWithTag("icon")
        skipLabel = btnSkip.findViewWithTag("label")
        grid.addView(btnSkip)

        grid.addView(createToolbarItem(R.drawable.ic_settings, getString(R.string.tb_settings), "#94A3B8") {
            openActivityFromOverlay(SettingsActivity::class.java)
        })

        grid.addView(createToolbarItem(R.drawable.ic_hide, getString(R.string.tb_hide), "#94A3B8") {
            collapseToHandle()
        })

        grid.addView(createToolbarItem(R.drawable.ic_exit, getString(R.string.tb_exit), "#EF4444") {
            performFullExit()
        })

        container.addView(grid)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prevX ?: DisplayHelper.dpToPx(this@FloatingToolbarService, 10f)
            y = prevY ?: (metrics.usableBounds.top + DisplayHelper.dpToPx(this@FloatingToolbarService, 90f))
        }

        attachDragListener(dragStrip, container, params) {
            updateToolbarExclusionRect()
        }

        windowManager.addView(container, params)
        toolbarView = container
        toolbarParams = params
        currentToolbarLayout = layoutMode
        isCollapsed = false

        updatePlayPauseUi(RuntimeState.automationState.value)
        updateSkipUi(RuntimeState.settings.value.autoSkipEnabled)
        container.post {
            clampToolbarInsideScreen()
            updateToolbarExclusionRect()
        }
    }

    private fun createToolbarItem(
        iconRes: Int,
        labelText: String,
        tintHex: String,
        onClick: () -> Unit
    ): View {
        val pad = DisplayHelper.dpToPx(this, 4f)
        val itemW = DisplayHelper.dpToPx(this, 46f)
        val iconSize = DisplayHelper.dpToPx(this, 18f)

        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumWidth = itemW
            setPadding(pad, pad, pad, pad)
            isClickable = true
            isFocusable = false
            contentDescription = labelText
            val lp = GridLayout.LayoutParams().apply {
                setMargins(2, 2, 2, 2)
                width = itemW
            }
            layoutParams = lp
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                tooltipText = labelText
            }
            setBackgroundResource(R.drawable.bg_card)
        }

        val icon = ImageView(this).apply {
            tag = "icon"
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(Color.parseColor(tintHex))
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
        }
        val label = TextView(this).apply {
            tag = "label"
            text = labelText
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 9f
            maxLines = 1
            gravity = Gravity.CENTER
        }

        item.addView(icon)
        item.addView(label)

        // Ensure dragging starting on any button moves the toolbar instead of triggering a click!
        var downRawX = 0f
        var downRawY = 0f
        var startParamX = 0
        var startParamY = 0
        var dragging = false

        item.setOnTouchListener { _, event ->
            val p = toolbarParams ?: return@setOnTouchListener false
            val root = toolbarView ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startParamX = p.x
                    startParamY = p.y
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val metrics = DisplayHelper.getMetrics(this)
                        p.x = (startParamX + dx.roundToInt()).coerceIn(
                            metrics.usableBounds.left,
                            (metrics.usableBounds.right - root.width).coerceAtLeast(metrics.usableBounds.left)
                        )
                        p.y = (startParamY + dy.roundToInt()).coerceIn(
                            metrics.usableBounds.top,
                            (metrics.usableBounds.bottom - root.height).coerceAtLeast(metrics.usableBounds.top)
                        )
                        runCatching { windowManager.updateViewLayout(root, p) }
                        updateToolbarExclusionRect()
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        onClick()
                    }
                    dragging = false
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    true
                }

                else -> false
            }
        }
        return item
    }

    private fun attachDragListener(
        dragTarget: View,
        overlayRoot: View,
        params: WindowManager.LayoutParams,
        onMoved: () -> Unit
    ) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        dragTarget.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val metrics = DisplayHelper.getMetrics(this)
                    params.x = (startX + (event.rawX - downRawX).roundToInt()).coerceIn(
                        metrics.usableBounds.left,
                        (metrics.usableBounds.right - overlayRoot.width).coerceAtLeast(metrics.usableBounds.left)
                    )
                    params.y = (startY + (event.rawY - downRawY).roundToInt()).coerceIn(
                        metrics.usableBounds.top,
                        (metrics.usableBounds.bottom - overlayRoot.height).coerceAtLeast(metrics.usableBounds.top)
                    )
                    runCatching { windowManager.updateViewLayout(overlayRoot, params) }
                    onMoved()
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    private fun collapseToHandle() {
        val repo = AiAutoClickerApp.instance.repository
        val updated = repo.updateSettings { it.copy(toolbarCollapsed = true) }
        RuntimeState.setSettings(updated)
        isCollapsed = true
        showCollapsedHandle()
    }

    private fun showCollapsedHandle() {
        val prevX = toolbarParams?.x ?: handleParams?.x
        val prevY = toolbarParams?.y ?: handleParams?.y
        removeToolbarView()
        removeCollapsedHandle()

        val size = DisplayHelper.dpToPx(this, 44f)
        val metrics = DisplayHelper.getMetrics(this)
        val handle = ImageView(this).apply {
            setImageResource(R.drawable.ic_play)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#0B1416"))
            setBackgroundResource(R.drawable.bg_collapsed_handle)
            setPadding(
                DisplayHelper.dpToPx(context, 10f),
                DisplayHelper.dpToPx(context, 10f),
                DisplayHelper.dpToPx(context, 10f),
                DisplayHelper.dpToPx(context, 10f)
            )
            elevation = DisplayHelper.dpToPx(context, 8f).toFloat()
            contentDescription = "Reopen AI Auto Clicker menu"
        }

        val lp = WindowManager.LayoutParams(
            size,
            size,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (prevX ?: 12).coerceIn(metrics.usableBounds.left, (metrics.usableBounds.right - size).coerceAtLeast(0))
            y = (prevY ?: (metrics.usableBounds.top + 180)).coerceIn(metrics.usableBounds.top, (metrics.usableBounds.bottom - size).coerceAtLeast(0))
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        moved = true
                    }
                    if (moved) {
                        val m = DisplayHelper.getMetrics(this)
                        lp.x = (startX + dx.roundToInt()).coerceIn(
                            m.usableBounds.left,
                            (m.usableBounds.right - size).coerceAtLeast(m.usableBounds.left)
                        )
                        lp.y = (startY + dy.roundToInt()).coerceIn(
                            m.usableBounds.top,
                            (m.usableBounds.bottom - size).coerceAtLeast(m.usableBounds.top)
                        )
                        runCatching { windowManager.updateViewLayout(handle, lp) }
                        RuntimeState.setExclusionRect("toolbar", PixelRect(lp.x, lp.y, lp.x + size, lp.y + size))
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val repo = AiAutoClickerApp.instance.repository
                        val updated = repo.updateSettings { it.copy(toolbarCollapsed = false) }
                        RuntimeState.setSettings(updated)
                        showExpandedToolbar(updated.toolbarLayout)
                    }
                    true
                }

                else -> false
            }
        }

        windowManager.addView(handle, lp)
        collapsedHandleView = handle
        handleParams = lp
        RuntimeState.setExclusionRect("toolbar", PixelRect(lp.x, lp.y, lp.x + size, lp.y + size))
    }

    private fun handlePlayPauseClicked() {
        val engine = AiAutoClickerApp.instance.automationEngine
        val state = RuntimeState.automationState.value
        if (state == AutomationState.RUNNING) {
            engine.pause()
            return
        }

        if (!RuntimeState.accessibilityConnected.value) {
            Toast.makeText(this, "Enable Accessibility Service first", Toast.LENGTH_SHORT).show()
            return
        }

        val settings = RuntimeState.settings.value
        val needsCapture = settings.activeMode == AutomationMode.OCR_MATCH ||
            (settings.activeMode == AutomationMode.MACRO && hasEnabledOcrAction())

        if (needsCapture && !RuntimeState.screenCaptureActive.value) {
            ProjectionPermissionActivity.launch(this, startAutomationOnGrant = true)
            return
        }

        engine.startOrResume()
    }

    private fun hasEnabledOcrAction(): Boolean {
        val activeId = RuntimeState.settings.value.activeMacroId
        val macro = RuntimeState.macros.value.firstOrNull { it.id == activeId }
            ?: RuntimeState.macros.value.firstOrNull()
            ?: return false
        return macro.actions.any { it.enabled && it.type == MacroActionType.OCR_MATCH }
    }

    private fun handleQuickToggleAutoSkip() {
        val repo = AiAutoClickerApp.instance.repository
        val next = !RuntimeState.settings.value.autoSkipEnabled
        val updated = repo.updateSettings { it.copy(autoSkipEnabled = next) }
        RuntimeState.setSettings(updated)

        if (next) {
            AiAutoClickerApp.instance.automationEngine.startAutoSkipIfEnabled()
            if ((updated.autoSkipUseOcr || updated.autoSkipUseTemplateMatching) && !RuntimeState.screenCaptureActive.value) {
                ProjectionPermissionActivity.launch(this, startAutoSkipOnGrant = true)
            }
            Toast.makeText(this, "Auto Skip enabled", Toast.LENGTH_SHORT).show()
        } else {
            AiAutoClickerApp.instance.automationEngine.stopAutoSkip()
            Toast.makeText(this, "Auto Skip disabled", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updatePlayPauseUi(state: AutomationState) {
        val icon = playPauseIcon ?: return
        val label = playPauseLabel ?: return
        if (state == AutomationState.RUNNING) {
            icon.setImageResource(R.drawable.ic_pause)
            icon.imageTintList = ColorStateList.valueOf(Color.parseColor("#F59E0B"))
            label.text = getString(R.string.tb_pause)
        } else {
            icon.setImageResource(R.drawable.ic_play)
            icon.imageTintList = ColorStateList.valueOf(Color.parseColor("#14B8A6"))
            label.text = getString(R.string.tb_play)
        }
    }

    private fun updateSkipUi(enabled: Boolean) {
        val icon = skipIcon ?: return
        val label = skipLabel ?: return
        val color = if (enabled) "#10B981" else "#94A3B8"
        icon.imageTintList = ColorStateList.valueOf(Color.parseColor(color))
        label.setTextColor(Color.parseColor(if (enabled) "#10B981" else "#CBD5E1"))
    }

    private fun updateToolbarExclusionRect() {
        val v = toolbarView ?: return
        val p = toolbarParams ?: return
        if (v.width > 0 && v.height > 0) {
            RuntimeState.setExclusionRect("toolbar", PixelRect(p.x, p.y, p.x + v.width, p.y + v.height))
        }
    }

    private fun clampToolbarInsideScreen() {
        val v = toolbarView ?: return
        val p = toolbarParams ?: return
        val m = DisplayHelper.getMetrics(this)
        p.x = p.x.coerceIn(m.usableBounds.left, (m.usableBounds.right - v.width).coerceAtLeast(m.usableBounds.left))
        p.y = p.y.coerceIn(m.usableBounds.top, (m.usableBounds.bottom - v.height).coerceAtLeast(m.usableBounds.top))
        runCatching { windowManager.updateViewLayout(v, p) }
        updateToolbarExclusionRect()
    }

    private fun clampHandleInsideScreen() {
        val v = collapsedHandleView ?: return
        val p = handleParams ?: return
        val m = DisplayHelper.getMetrics(this)
        p.x = p.x.coerceIn(m.usableBounds.left, (m.usableBounds.right - p.width).coerceAtLeast(m.usableBounds.left))
        p.y = p.y.coerceIn(m.usableBounds.top, (m.usableBounds.bottom - p.height).coerceAtLeast(m.usableBounds.top))
        runCatching { windowManager.updateViewLayout(v, p) }
    }

    // ---- Movable numbered tap markers ----

    private fun toggleTapMarkers() {
        if (tapMarkerViews.isNotEmpty()) {
            removeAllTapMarkerViews()
            RuntimeState.setTapMarkersVisible(false)
        } else {
            if (tapMarkers.isEmpty()) {
                addTapMarkerOnScreen()
            } else {
                tapMarkers.forEach { attachMarkerView(it) }
                RuntimeState.setTapMarkersVisible(true)
            }
        }
    }

    private fun addTapMarkerOnScreen() {
        val nextNum = (tapMarkers.maxOfOrNull { it.number } ?: 0) + 1
        val offset = ((nextNum - 1) % 5) * 0.045f
        val marker = TapMarker(
            number = nextNum,
            normX = (0.5f + offset).coerceIn(0.15f, 0.85f),
            normY = (0.45f + offset).coerceIn(0.15f, 0.85f),
            label = "Point $nextNum"
        )
        tapMarkers = tapMarkers + marker
        AiAutoClickerApp.instance.repository.saveTapMarkers(tapMarkers)
        attachMarkerView(marker)
        RuntimeState.setTapMarkersVisible(true)
        Toast.makeText(this, "Point $nextNum added — drag to position, tap to add to macro", Toast.LENGTH_SHORT).show()
    }

    private fun attachMarkerView(marker: TapMarker) {
        if (tapMarkerViews.containsKey(marker.id)) return
        val size = DisplayHelper.dpToPx(this, 34f)
        val m = DisplayHelper.getMetrics(this)

        val tv = TextView(this).apply {
            text = marker.number.toString()
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_collapsed_handle)
            elevation = DisplayHelper.dpToPx(context, 6f).toFloat()
        }

        val lp = WindowManager.LayoutParams(
            size,
            size,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (marker.normX * m.width - size / 2f).roundToInt()
            y = (marker.normY * m.height - size / 2f).roundToInt()
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        tv.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        moved = true
                    }
                    if (moved) {
                        val dm = DisplayHelper.getMetrics(this)
                        lp.x = (startX + dx.roundToInt()).coerceIn(0, (dm.width - size).coerceAtLeast(0))
                        lp.y = (startY + dy.roundToInt()).coerceIn(0, (dm.height - size).coerceAtLeast(0))
                        runCatching { windowManager.updateViewLayout(tv, lp) }
                        val nx = (lp.x + size / 2f) / dm.width.coerceAtLeast(1)
                        val ny = (lp.y + size / 2f) / dm.height.coerceAtLeast(1)
                        updateMarkerCoords(marker.id, nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        addMarkerToActiveMacro(marker.id)
                    }
                    true
                }

                else -> false
            }
        }

        runCatching {
            windowManager.addView(tv, lp)
            tapMarkerViews[marker.id] = tv to lp
            RuntimeState.setExclusionRect("marker_${marker.id}", PixelRect(lp.x, lp.y, lp.x + size, lp.y + size))
        }
    }

    private fun updateMarkerCoords(markerId: String, nx: Float, ny: Float) {
        tapMarkers = tapMarkers.map {
            if (it.id == markerId) it.copy(normX = nx, normY = ny) else it
        }
        AiAutoClickerApp.instance.repository.saveTapMarkers(tapMarkers)
    }

    private fun addMarkerToActiveMacro(markerId: String) {
        val marker = tapMarkers.firstOrNull { it.id == markerId } ?: return
        val repo = AiAutoClickerApp.instance.repository
        val macros = repo.loadMacros().toMutableList()
        val settings = repo.loadSettings()
        val targetMacro = macros.firstOrNull { it.id == settings.activeMacroId }
            ?: macros.firstOrNull()
            ?: Macro(name = "Macro 1").also {
                macros.add(it)
                repo.saveMacros(macros)
                val updatedSettings = repo.updateSettings { s -> s.copy(activeMacroId = it.id) }
                RuntimeState.setSettings(updatedSettings)
            }

        val action = MacroAction(
            type = MacroActionType.FIXED_TAP,
            label = "Tap ${marker.label}",
            normX = marker.normX,
            normY = marker.normY
        )
        val updatedMacro = targetMacro.copy(actions = targetMacro.actions + action)
        val newList = repo.upsertMacro(updatedMacro)
        RuntimeState.setMacros(newList)
        val m = DisplayHelper.getMetrics(this)
        val px = (marker.normX * m.width).roundToInt()
        val py = (marker.normY * m.height).roundToInt()
        Toast.makeText(
            this,
            "Added '${action.label}' ($px, $py) to ${updatedMacro.name}",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun repositionAllTapMarkers() {
        val size = DisplayHelper.dpToPx(this, 34f)
        val m = DisplayHelper.getMetrics(this)
        for (marker in tapMarkers) {
            val pair = tapMarkerViews[marker.id] ?: continue
            val (view, lp) = pair
            lp.x = (marker.normX * m.width - size / 2f).roundToInt().coerceIn(0, (m.width - size).coerceAtLeast(0))
            lp.y = (marker.normY * m.height - size / 2f).roundToInt().coerceIn(0, (m.height - size).coerceAtLeast(0))
            runCatching { windowManager.updateViewLayout(view, lp) }
        }
    }

    private fun removeAllTapMarkerViews() {
        for ((id, pair) in tapMarkerViews) {
            runCatching { windowManager.removeView(pair.first) }
            RuntimeState.removeExclusionRect("marker_$id")
        }
        tapMarkerViews.clear()
    }

    private fun removeToolbarView() {
        toolbarView?.let { runCatching { windowManager.removeView(it) } }
        toolbarView = null
        toolbarParams = null
        playPauseIcon = null
        playPauseLabel = null
        skipIcon = null
        skipLabel = null
        RuntimeState.removeExclusionRect("toolbar")
    }

    private fun removeCollapsedHandle() {
        collapsedHandleView?.let { runCatching { windowManager.removeView(it) } }
        collapsedHandleView = null
        handleParams = null
        RuntimeState.removeExclusionRect("toolbar")
    }

    private fun removeAllOverlays() {
        removeAllTapMarkerViews()
        removeToolbarView()
        removeCollapsedHandle()
        removeHudOverlay()
        highlightView?.let { runCatching { windowManager.removeView(it) } }
        highlightView = null
    }

    private fun openActivityFromOverlay(clazz: Class<*>) {
        val intent = Intent(this, clazz).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
    }

    private fun performFullExit() {
        com.adskipper.universal.Engine.stop()
        com.adskipper.universal.MonitorService.stop(this)
        AiAutoClickerApp.instance.automationEngine.shutdownAll()
        SelectionOverlayService.stop(this)
        removeAllOverlays()
        RuntimeState.setOverlayMenuVisible(false)
        RuntimeState.setTapMarkersVisible(false)

        // Reset collapsed flag so next time user explicitly enables menu it opens cleanly
        sendBroadcast(Intent(BROADCAST_EXIT_APP).setPackage(packageName))
        stopSelf()
    }

    companion object {
        const val ACTION_SHOW = "com.aiautoclicker.toolbar.SHOW"
        const val ACTION_HIDE_ALL = "com.aiautoclicker.toolbar.HIDE_ALL"
        const val ACTION_EXIT_APP = "com.aiautoclicker.toolbar.EXIT_APP"
        const val ACTION_ADD_TAP_MARKER = "com.aiautoclicker.toolbar.ADD_MARKER"
        const val ACTION_TOGGLE_MARKERS = "com.aiautoclicker.toolbar.TOGGLE_MARKERS"
        const val BROADCAST_EXIT_APP = "com.aiautoclicker.broadcast.EXIT_APP"

        @Volatile
        var instance: FloatingToolbarService? = null
            private set

        fun show(context: Context) {
            context.startService(Intent(context, FloatingToolbarService::class.java).apply {
                action = ACTION_SHOW
            })
        }

        fun hide(context: Context) {
            context.startService(Intent(context, FloatingToolbarService::class.java).apply {
                action = ACTION_HIDE_ALL
            })
        }

        fun exitApp(context: Context) {
            context.startService(Intent(context, FloatingToolbarService::class.java).apply {
                action = ACTION_EXIT_APP
            })
        }

        fun toggleMarkers(context: Context) {
            context.startService(Intent(context, FloatingToolbarService::class.java).apply {
                action = ACTION_TOGGLE_MARKERS
            })
        }
    }
}
