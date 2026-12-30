package com.aiautoclicker.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.core.AppRunMode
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

    private var adMonitorView: View? = null
    private var adMonitorParams: WindowManager.LayoutParams? = null
    private var adMonitorDot: TextView? = null
    private var adMonitorStatus: TextView? = null
    private var adMonitorStats: TextView? = null
    private var adMonitorTestBadge: TextView? = null
    private var adMonitorSkipBtn: TextView? = null
    private var adMonitorTestBtn: TextView? = null
    private var adMonitorPauseBtn: TextView? = null
    private var adMonitorBody: View? = null
    private var adMonitorToggle: TextView? = null

    private val adEngineListener: () -> Unit = { refreshAdMonitorUi() }

    private var playPauseIcon: ImageView? = null
    private var playPauseLabel: TextView? = null
    private var skipIcon: ImageView? = null
    private var skipLabel: TextView? = null
    private var currentToolbarLayout: ToolbarLayout? = null
    private var currentToolbarScale: Float = 0.82f
    private var currentShowLabels: Boolean = true
    private var currentToolbarOrder: List<String> = emptyList()
    private var isCollapsed: Boolean = false
    private var touchSlop: Int = 12

    private val buttonViews = linkedMapOf<String, View>()
    private var gridView: GridLayout? = null

    private val tapMarkerViews = linkedMapOf<String, Pair<View, WindowManager.LayoutParams>>()
    private var tapMarkers: List<TapMarker> = emptyList()

    private val overlayVisibilityCallback: (Boolean) -> Unit = { visible ->
        val vis = if (visible) View.VISIBLE else View.INVISIBLE
        toolbarView?.visibility = vis
        collapsedHandleView?.visibility = vis
        highlightView?.visibility = vis
        adMonitorView?.visibility = if (visible && RuntimeState.settings.value.showAdMonitor) View.VISIBLE else View.INVISIBLE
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
        com.adskipper.universal.Engine.addListener(adEngineListener)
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

            ACTION_SHOW_MARKERS -> {
                if (canDrawOverlays()) {
                    showTapMarkers()
                }
                return START_NOT_STICKY
            }

            ACTION_HIDE_MARKERS -> {
                hideTapMarkers()
                return START_NOT_STICKY
            }

            ACTION_CLEAR_MARKERS -> {
                clearAllTapMarkers()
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
                currentToolbarScale = settings.toolbarScale
                currentShowLabels = settings.toolbarShowLabels
                currentToolbarOrder = settings.toolbarOrder
                if (isCollapsed) {
                    showCollapsedHandle(animateIn = true)
                } else {
                    showExpandedToolbar(settings.toolbarLayout, animateIn = true)
                }
                if (settings.showAdMonitor) {
                    ensureAdMonitorOverlay()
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
        clampAdMonitorInsideScreen()
        repositionAllTapMarkers()
    }

    override fun onDestroy() {
        com.adskipper.universal.Engine.removeListener(adEngineListener)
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
                updatePlayPauseUi(state, RuntimeState.pausedForAd.value)
            }
        }
        serviceScope.launch {
            RuntimeState.pausedForAd.collectLatest { adPaused ->
                updatePlayPauseUi(RuntimeState.automationState.value, adPaused)
                refreshAdMonitorUi()
            }
        }
        serviceScope.launch {
            RuntimeState.adGuardWatching.collectLatest { _ ->
                updateSkipUi(RuntimeState.settings.value.autoSkipEnabled, RuntimeState.adDetectedActive.value)
                refreshAdMonitorUi()
            }
        }
        serviceScope.launch {
            RuntimeState.adDetectedActive.collectLatest { adActive ->
                updateSkipUi(RuntimeState.settings.value.autoSkipEnabled, adActive)
                refreshAdMonitorUi()
            }
        }
        serviceScope.launch {
            RuntimeState.aiStatusSummary.collectLatest { _ ->
                refreshAdMonitorUi()
            }
        }
        serviceScope.launch {
            RuntimeState.aiCallsToday.collectLatest { _ ->
                refreshAdMonitorUi()
            }
        }
        serviceScope.launch {
            RuntimeState.settings.collectLatest { settings ->
                updatePlayPauseUi(RuntimeState.automationState.value, RuntimeState.pausedForAd.value)
                updateSkipUi(settings.autoSkipEnabled, RuntimeState.adDetectedActive.value)
                refreshAdMonitorUi()
                val needsRebuild = toolbarView != null && !isCollapsed && (
                    currentToolbarLayout != settings.toolbarLayout ||
                        abs(currentToolbarScale - settings.toolbarScale) > 0.01f ||
                        currentShowLabels != settings.toolbarShowLabels ||
                        currentToolbarOrder != settings.toolbarOrder
                    )
                if (needsRebuild) {
                    currentToolbarLayout = settings.toolbarLayout
                    currentToolbarScale = settings.toolbarScale
                    currentShowLabels = settings.toolbarShowLabels
                    currentToolbarOrder = settings.toolbarOrder
                    showExpandedToolbar(settings.toolbarLayout)
                }
                if (settings.showAdMonitor && RuntimeState.overlayMenuVisible.value) {
                    ensureAdMonitorOverlay()
                    refreshAdMonitorUi()
                } else {
                    removeAdMonitorOverlay()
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
            setTextColor(Color.parseColor("#F8F5EC"))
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

    // ---- Compact draggable, collapsible live Ad Detection Status Monitor ----

    private fun ensureAdMonitorOverlay() {
        if (adMonitorView != null) return
        if (!canDrawOverlays()) return
        val metrics = DisplayHelper.getMetrics(this)
        val settings = RuntimeState.settings.value

        val monScale = settings.adMonitorScale.let { if (it <= 0f) 1.0f else it.coerceIn(0.65f, 1.55f) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_toolbar)
            elevation = DisplayHelper.dpToPx(context, 8f).toFloat()
            val pH = DisplayHelper.dpToPx(context, (8f * monScale).coerceIn(5f, 14f))
            val pV = DisplayHelper.dpToPx(context, (6f * monScale).coerceIn(4f, 11f))
            setPadding(pH, pV, pH, pV)
        }

        // Header strip: status dot + title + TEST badge + S/M/L resize chip + minimize chevron
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = TextView(this).apply {
            text = "●"
            textSize = (11f * monScale).coerceIn(8f, 16f)
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.text_muted))
        }
        adMonitorDot = dot
        header.addView(dot)

        val title = TextView(this).apply {
            text = "AD MONITOR"
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.gold_bright))
            textSize = (10f * monScale).coerceIn(7.5f, 14.5f)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = DisplayHelper.dpToPx(context, 5f * monScale)
                marginEnd = DisplayHelper.dpToPx(context, 6f * monScale)
            }
        }
        header.addView(title)

        val testBadge = TextView(this).apply {
            text = "TEST"
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.text_on_teal))
            textSize = (8.5f * monScale).coerceIn(6.5f, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundResource(R.drawable.bg_collapsed_handle)
            val bpH = DisplayHelper.dpToPx(context, 5f)
            val bpV = DisplayHelper.dpToPx(context, 1f)
            setPadding(bpH, bpV, bpH, bpV)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = DisplayHelper.dpToPx(context, 4f) }
        }
        adMonitorTestBadge = testBadge
        header.addView(testBadge)

        val sizeChip = TextView(this).apply {
            text = when {
                monScale < 0.85f -> "S"
                monScale > 1.15f -> "L"
                else -> "M"
            }
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.gold_bright))
            textSize = (9f * monScale).coerceIn(7.5f, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundResource(R.drawable.bg_monitor_btn)
            val spH = DisplayHelper.dpToPx(context, 5f)
            val spV = DisplayHelper.dpToPx(context, 1.5f)
            setPadding(spH, spV, spH, spV)
            contentDescription = "Cycle Ad Monitor size (Small / Medium / Large)"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = DisplayHelper.dpToPx(context, 4f) }
            setOnClickListener {
                val cur = RuntimeState.settings.value.adMonitorScale
                val next = when {
                    cur < 0.85f -> 1.0f
                    cur < 1.15f -> 1.30f
                    else -> 0.72f
                }
                val repo = AiAutoClickerApp.instance.repository
                val updated = repo.updateSettings { it.copy(adMonitorScale = next) }
                RuntimeState.setSettings(updated)
                rebuildAdMonitorOverlay()
            }
        }
        header.addView(sizeChip)

        val toggle = TextView(this).apply {
            text = if (settings.adMonitorExpanded) "▾" else "▴"
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.text_primary))
            textSize = (13f * monScale).coerceIn(10f, 18f)
            setPadding(
                DisplayHelper.dpToPx(context, 6f),
                0,
                DisplayHelper.dpToPx(context, 2f),
                0
            )
            contentDescription = "Minimize or expand Ad Monitor"
            setOnClickListener {
                val repo = AiAutoClickerApp.instance.repository
                val body = adMonitorBody
                val expand = body?.visibility != View.VISIBLE
                text = if (expand) "▾" else "▴"
                val updated = repo.updateSettings { it.copy(adMonitorExpanded = expand) }
                RuntimeState.setSettings(updated)
                if (body != null) {
                    body.animate().cancel()
                    if (expand) {
                        body.alpha = 0f
                        body.scaleY = 0.85f
                        body.visibility = View.VISIBLE
                        body.animate().alpha(1f).scaleY(1f).setDuration(190L)
                            .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f))
                            .withEndAction {
                                clampAdMonitorInsideScreen()
                                updateAdMonitorExclusionRect()
                            }.start()
                    } else {
                        body.animate().alpha(0f).scaleY(0.85f).setDuration(150L)
                            .withEndAction {
                                body.visibility = View.GONE
                                body.scaleY = 1f
                                body.alpha = 1f
                                clampAdMonitorInsideScreen()
                                updateAdMonitorExclusionRect()
                            }.start()
                    }
                }
            }
        }
        adMonitorToggle = toggle
        header.addView(toggle)
        root.addView(header)

        // Collapsible body: live status + stats + quick micro-controls + resize handle
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = DisplayHelper.dpToPx(context, (186f * monScale).coerceIn(124f, 290f))
            visibility = if (settings.adMonitorExpanded) View.VISIBLE else View.GONE
            setPadding(0, DisplayHelper.dpToPx(context, 3f * monScale), 0, 0)
        }
        adMonitorBody = body

        val statusTv = TextView(this).apply {
            text = "Stopped"
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.text_primary))
            textSize = (10.5f * monScale).coerceIn(8f, 15f)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        adMonitorStatus = statusTv
        body.addView(statusTv)

        val statsTv = TextView(this).apply {
            text = "Ads 0 • Taps 0 • Closed 0 • Scans 0"
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.text_secondary))
            textSize = (9.5f * monScale).coerceIn(7f, 13.5f)
            setPadding(0, DisplayHelper.dpToPx(context, 2f * monScale), 0, DisplayHelper.dpToPx(context, 4f * monScale))
        }
        adMonitorStats = statsTv
        body.addView(statsTv)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val skipBtn = makeMonitorBtn("SKIP", themeHex(R.color.gold_bright), monScale) { handleQuickToggleAutoSkip() }
        val testBtn = makeMonitorBtn("TEST", themeHex(R.color.text_secondary), monScale) {
            val next = !com.adskipper.universal.Prefs.testMode
            com.adskipper.universal.Prefs.testMode = next
            val repo = AiAutoClickerApp.instance.repository
            RuntimeState.setSettings(repo.updateSettings { it.copy(autoSkipTestMode = next) })
            refreshAdMonitorUi()
            Toast.makeText(this, if (next) "Ad Skipper Test Mode ON" else "Ad Skipper Live Mode ON", Toast.LENGTH_SHORT).show()
        }
        val pauseBtn = makeMonitorBtn("PAUSE", themeHex(R.color.text_primary), monScale) {
            val eng = com.adskipper.universal.Engine
            when (eng.state) {
                com.adskipper.universal.EngineState.RUNNING -> eng.pause()
                com.adskipper.universal.EngineState.PAUSED -> eng.resume()
                com.adskipper.universal.EngineState.STOPPED -> handleQuickToggleAutoSkip()
            }
            refreshAdMonitorUi()
        }
        val logBtn = makeMonitorBtn("LOG", themeHex(R.color.gold_primary), monScale) {
            openActivityFromOverlay(AutoSkipActivity::class.java)
        }
        adMonitorSkipBtn = skipBtn
        adMonitorTestBtn = testBtn
        adMonitorPauseBtn = pauseBtn
        btnRow.addView(skipBtn)
        btnRow.addView(testBtn)
        btnRow.addView(pauseBtn)
        btnRow.addView(logBtn)
        body.addView(btnRow)

        val monFooter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(0, DisplayHelper.dpToPx(context, 2f), 0, 0)
        }
        val resizeHint = TextView(this).apply {
            text = "${(monScale * 100).roundToInt()}%"
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.text_muted))
            textSize = 7.5f
            setPadding(0, 0, DisplayHelper.dpToPx(context, 4f), 0)
        }
        val monResizeHandle = TextView(this).apply {
            text = "◢"
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.gold_bright))
            textSize = (12f * monScale).coerceIn(10f, 16f)
            setPadding(
                DisplayHelper.dpToPx(context, 8f),
                DisplayHelper.dpToPx(context, 1f),
                DisplayHelper.dpToPx(context, 2f),
                0
            )
            contentDescription = "Drag to resize Ad Monitor"
        }
        attachAdMonitorResizeListener(monResizeHandle, monScale, resizeHint)
        monFooter.addView(resizeHint)
        monFooter.addView(monResizeHandle)
        body.addView(monFooter)
        root.addView(body)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = settings.adMonitorX.takeIf { it >= 0 }
                ?: (metrics.usableBounds.left + DisplayHelper.dpToPx(this@FloatingToolbarService, 68f))
            y = settings.adMonitorY.takeIf { it >= 0 }
                ?: (metrics.usableBounds.top + DisplayHelper.dpToPx(this@FloatingToolbarService, 12f))
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        header.setOnTouchListener { _, event ->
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
                    val m = DisplayHelper.getMetrics(this)
                    lp.x = (startX + (event.rawX - downRawX).roundToInt()).coerceIn(
                        m.usableBounds.left,
                        (m.usableBounds.right - root.width).coerceAtLeast(m.usableBounds.left)
                    )
                    lp.y = (startY + (event.rawY - downRawY).roundToInt()).coerceIn(
                        m.usableBounds.top,
                        (m.usableBounds.bottom - root.height).coerceAtLeast(m.usableBounds.top)
                    )
                    moved = true
                    runCatching { windowManager.updateViewLayout(root, lp) }
                    updateAdMonitorExclusionRect()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moved) {
                        val repo = AiAutoClickerApp.instance.repository
                        val updated = repo.updateSettings { it.copy(adMonitorX = lp.x, adMonitorY = lp.y) }
                        RuntimeState.setSettings(updated)
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(root, lp)
            adMonitorView = root
            adMonitorParams = lp
            root.post {
                clampAdMonitorInsideScreen()
                updateAdMonitorExclusionRect()
            }
            refreshAdMonitorUi()
        }
    }

    private fun themeHex(colorRes: Int): String {
        val c = androidx.core.content.ContextCompat.getColor(this, colorRes)
        return String.format("#%06X", 0xFFFFFF and c)
    }

    private fun rebuildAdMonitorOverlay() {
        val wasVisible = adMonitorView != null
        removeAdMonitorOverlay()
        if (wasVisible && canDrawOverlays()) {
            ensureAdMonitorOverlay()
        }
    }

    private fun attachAdMonitorResizeListener(handle: View, startScale: Float, hintTv: TextView) {
        var downRawX = 0f
        var downRawY = 0f
        var liveScale = startScale
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    liveScale = RuntimeState.settings.value.adMonitorScale.let { if (it <= 0f) 1.0f else it.coerceIn(0.65f, 1.55f) }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    val deltaPx = (dx + dy) * 0.5f
                    val next = (startScale + deltaPx / 260f).coerceIn(0.65f, 1.55f)
                    if (abs(next - liveScale) >= 0.02f) {
                        liveScale = next
                        hintTv.text = "${(liveScale * 100).roundToInt()}%"
                        val root = adMonitorView
                        if (root != null) {
                            val ratio = (liveScale / startScale).coerceIn(0.55f, 1.75f)
                            root.pivotX = 0f
                            root.pivotY = 0f
                            root.scaleX = ratio
                            root.scaleY = ratio
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val repo = AiAutoClickerApp.instance.repository
                    val updated = repo.updateSettings { it.copy(adMonitorScale = liveScale) }
                    RuntimeState.setSettings(updated)
                    rebuildAdMonitorOverlay()
                    true
                }
                else -> false
            }
        }
    }

    private fun makeMonitorBtn(text: String, textColorHex: String, scale: Float = 1.0f, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor(textColorHex))
            textSize = (8.5f * scale).coerceIn(7f, 12f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_monitor_btn)
            val pH = DisplayHelper.dpToPx(context, (4f * scale).coerceIn(2.5f, 8f))
            val pV = DisplayHelper.dpToPx(context, (4f * scale).coerceIn(2.5f, 7f))
            setPadding(pH, pV, pH, pV)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(2, 0, 2, 0)
            }
            isClickable = true
            setOnClickListener { onClick() }
        }
    }

    private fun refreshAdMonitorUi() {
        val eng = com.adskipper.universal.Engine
        val st = eng.state
        val mode = RuntimeState.settings.value.runMode
        val adActive = RuntimeState.adDetectedActive.value
        val adPausedClick = RuntimeState.pausedForAd.value
        val guardWatching = RuntimeState.adGuardWatching.value
        val testOn = com.adskipper.universal.Prefs.testMode

        val dotColor = when {
            mode == AppRunMode.CLICKER_ONLY -> themeHex(R.color.text_muted)            // Muted: disabled by mode
            st == com.adskipper.universal.EngineState.RUNNING && adActive -> themeHex(R.color.gold_bright) // Accent: active ad (auto-clicker paused)
            st == com.adskipper.universal.EngineState.RUNNING -> "#22C55E"             // Active green: standby / monitoring
            st == com.adskipper.universal.EngineState.PAUSED -> "#F5B041"              // Amber: paused
            else -> themeHex(R.color.text_muted)                                       // Muted: standby/stopped
        }
        adMonitorDot?.setTextColor(Color.parseColor(dotColor))
        adMonitorTestBadge?.visibility = if (testOn && mode != AppRunMode.CLICKER_ONLY) View.VISIBLE else View.GONE
        adMonitorStatus?.text = when {
            mode == AppRunMode.CLICKER_ONLY -> "OFF (Clicker Only mode)"
            adPausedClick && adActive -> "AD ACTIVE (Clicker paused) • ${eng.status}"
            adActive -> "AD ACTIVE • ${eng.status}"
            mode == AppRunMode.BOTH_AUTO && st == com.adskipper.universal.EngineState.STOPPED -> "STANDBY (Starts with Auto Clicker)"
            guardWatching && st == com.adskipper.universal.EngineState.RUNNING -> "STANDBY • ${eng.status}"
            mode == AppRunMode.SKIPPER_ONLY && st == com.adskipper.universal.EngineState.RUNNING -> "MONITORING • ${eng.status}"
            else -> eng.status
        }
        val settings = RuntimeState.settings.value
        val aiSuffix = if (settings.aiEnabled) {
            " • AI ${RuntimeState.aiCallsToday.value}/${settings.aiDailyCallLimit}"
        } else {
            ""
        }
        adMonitorStats?.text = "Ads ${eng.adsDetected} • Taps ${eng.taps} • Closed ${eng.dismissed} • Scans ${eng.scans}$aiSuffix"

        val isRunning = st != com.adskipper.universal.EngineState.STOPPED
        adMonitorSkipBtn?.text = if (isRunning) "OFF" else "SKIP"
        adMonitorSkipBtn?.setTextColor(
            Color.parseColor(
                if (isRunning) "#EF4444"
                else if (mode == AppRunMode.CLICKER_ONLY) themeHex(R.color.text_muted)
                else themeHex(R.color.gold_bright)
            )
        )
        adMonitorTestBtn?.setTextColor(
            Color.parseColor(if (testOn) themeHex(R.color.gold_bright) else themeHex(R.color.text_muted))
        )
        adMonitorPauseBtn?.text = if (st == com.adskipper.universal.EngineState.PAUSED) "RES" else "PAUSE"
    }

    private fun updateAdMonitorExclusionRect() {
        val v = adMonitorView ?: return
        val p = adMonitorParams ?: return
        if (v.width > 0 && v.height > 0) {
            RuntimeState.setExclusionRect("ad_monitor", PixelRect(p.x, p.y, p.x + v.width, p.y + v.height))
        }
    }

    private fun clampAdMonitorInsideScreen() {
        val v = adMonitorView ?: return
        val p = adMonitorParams ?: return
        val m = DisplayHelper.getMetrics(this)
        p.x = p.x.coerceIn(m.usableBounds.left, (m.usableBounds.right - v.width).coerceAtLeast(m.usableBounds.left))
        p.y = p.y.coerceIn(m.usableBounds.top, (m.usableBounds.bottom - v.height).coerceAtLeast(m.usableBounds.top))
        runCatching { windowManager.updateViewLayout(v, p) }
        updateAdMonitorExclusionRect()
    }

    private fun removeAdMonitorOverlay() {
        adMonitorView?.let { runCatching { windowManager.removeView(it) } }
        adMonitorView = null
        adMonitorParams = null
        adMonitorDot = null
        adMonitorStatus = null
        adMonitorStats = null
        adMonitorTestBadge = null
        adMonitorSkipBtn = null
        adMonitorTestBtn = null
        adMonitorPauseBtn = null
        adMonitorBody = null
        adMonitorToggle = null
        RuntimeState.removeExclusionRect("ad_monitor")
    }

    private fun showExpandedToolbar(layoutMode: ToolbarLayout, animateIn: Boolean = false) {
        removeCollapsedHandle()
        val settings = RuntimeState.settings.value
        val scale = settings.toolbarScale.coerceIn(0.60f, 1.45f)
        val showLabels = settings.toolbarShowLabels && scale >= 0.74f
        val order = settings.toolbarOrder.ifEmpty { com.aiautoclicker.core.AppSettings.DEFAULT_TOOLBAR_ORDER }

        val prevX = toolbarParams?.x ?: settings.toolbarX.takeIf { it >= 0 }
        val prevY = toolbarParams?.y ?: settings.toolbarY.takeIf { it >= 0 }
        removeToolbarView()

        val metrics = DisplayHelper.getMetrics(this)
        val outerPad = DisplayHelper.dpToPx(this, (3f * scale).coerceAtLeast(2f))
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_toolbar)
            elevation = DisplayHelper.dpToPx(context, 8f).toFloat()
            setPadding(outerPad, outerPad, outerPad, outerPad)
        }

        // Top header: draggable grip + quick layout cycle button
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                DisplayHelper.dpToPx(context, 2f),
                DisplayHelper.dpToPx(context, 1f),
                DisplayHelper.dpToPx(context, 2f),
                DisplayHelper.dpToPx(context, 3f)
            )
        }
        val dragStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            contentDescription = "Drag toolbar"
        }
        val dragIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_drag)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#6F6A60"))
            val s = DisplayHelper.dpToPx(context, (15f * scale).coerceIn(11f, 20f))
            layoutParams = LinearLayout.LayoutParams(s, s)
        }
        dragStrip.addView(dragIcon)
        header.addView(dragStrip)

        val btnCycleLayout = TextView(this).apply {
            text = when (layoutMode) {
                ToolbarLayout.VERTICAL -> "1C"
                ToolbarLayout.TWO_COLUMN -> "2C"
                ToolbarLayout.THREE_COLUMN -> "3C"
                ToolbarLayout.HORIZONTAL -> "RW"
            }
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.gold_bright))
            textSize = (8.5f * scale).coerceIn(7f, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val pH = DisplayHelper.dpToPx(context, 4f)
            val pV = DisplayHelper.dpToPx(context, 1f)
            setPadding(pH, pV, pH, pV)
            contentDescription = "Switch toolbar layout"
            setOnClickListener {
                cycleToolbarLayout()
            }
        }
        header.addView(btnCycleLayout)
        container.addView(header)

        // Button grid respecting user's custom order & layout
        val colCount = when (layoutMode) {
            ToolbarLayout.VERTICAL -> 1
            ToolbarLayout.TWO_COLUMN -> 2
            ToolbarLayout.THREE_COLUMN -> 3
            ToolbarLayout.HORIZONTAL -> order.size.coerceAtLeast(1)
        }
        val grid = GridLayout(this).apply {
            columnCount = colCount
        }
        gridView = grid
        buttonViews.clear()

        for (key in order) {
            val view = buildToolbarButton(key, scale, showLabels) ?: continue
            buttonViews[key] = view
            grid.addView(view)
        }
        container.addView(grid)

        // Bottom strip: subtle hint + corner resize handle
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(
                DisplayHelper.dpToPx(context, 2f),
                DisplayHelper.dpToPx(context, 1f),
                0,
                0
            )
        }
        val resizeHandle = TextView(this).apply {
            text = "◢"
            setTextColor(Color.parseColor("#6F6A60"))
            textSize = (11f * scale).coerceIn(9f, 14f)
            setPadding(
                DisplayHelper.dpToPx(context, 6f),
                DisplayHelper.dpToPx(context, 1f),
                DisplayHelper.dpToPx(context, 2f),
                0
            )
            contentDescription = "Drag to resize toolbar"
        }
        footer.addView(resizeHandle)
        container.addView(footer)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prevX ?: DisplayHelper.dpToPx(this@FloatingToolbarService, 8f)
            y = prevY ?: (metrics.usableBounds.top + DisplayHelper.dpToPx(this@FloatingToolbarService, 80f))
        }

        attachDragListener(dragStrip, container, params) {
            updateToolbarExclusionRect()
            persistToolbarPosition(params.x, params.y)
        }
        attachResizeListener(resizeHandle, scale)

        windowManager.addView(container, params)
        toolbarView = container
        toolbarParams = params
        currentToolbarLayout = layoutMode
        currentToolbarScale = scale
        currentShowLabels = settings.toolbarShowLabels
        currentToolbarOrder = order
        isCollapsed = false

        updatePlayPauseUi(RuntimeState.automationState.value, RuntimeState.pausedForAd.value)
        updateSkipUi(settings.autoSkipEnabled, RuntimeState.adDetectedActive.value)
        container.post {
            clampToolbarInsideScreen()
            updateToolbarExclusionRect()
        }

        if (animateIn) {
            container.alpha = 0f
            container.scaleX = 0.80f
            container.scaleY = 0.80f
            container.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(260L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.25f))
                .start()

            for (i in 0 until grid.childCount) {
                val child = grid.getChildAt(i)
                child.alpha = 0f
                child.scaleX = 0.72f
                child.scaleY = 0.72f
                child.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay(30L + i * 24L)
                    .setDuration(220L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.4f))
                    .start()
            }
        }
    }

    private fun cycleToolbarLayout() {
        val next = when (RuntimeState.settings.value.toolbarLayout) {
            ToolbarLayout.VERTICAL -> ToolbarLayout.TWO_COLUMN
            ToolbarLayout.TWO_COLUMN -> ToolbarLayout.THREE_COLUMN
            ToolbarLayout.THREE_COLUMN -> ToolbarLayout.HORIZONTAL
            ToolbarLayout.HORIZONTAL -> ToolbarLayout.VERTICAL
        }
        val repo = AiAutoClickerApp.instance.repository
        val updated = repo.updateSettings { it.copy(toolbarLayout = next) }
        RuntimeState.setSettings(updated)
    }

    private fun persistToolbarPosition(x: Int, y: Int) {
        val repo = AiAutoClickerApp.instance.repository
        val updated = repo.updateSettings { it.copy(toolbarX = x, toolbarY = y) }
        RuntimeState.setSettings(updated)
    }

    private fun attachResizeListener(handle: View, startScale: Float) {
        var downRawX = 0f
        var downRawY = 0f
        var liveScale = startScale
        var pendingRebuild = false

        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    liveScale = currentToolbarScale
                    pendingRebuild = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaPx = ((event.rawX - downRawX) + (event.rawY - downRawY)) / 2f
                    val deltaScale = deltaPx / DisplayHelper.dpToPx(this, 160f).coerceAtLeast(1)
                    val target = (startScale + deltaScale).coerceIn(0.60f, 1.45f)
                    if (abs(target - liveScale) >= 0.04f) {
                        liveScale = target
                        pendingRebuild = true
                        toolbarView?.let { v ->
                            val rel = liveScale / currentToolbarScale.coerceAtLeast(0.5f)
                            v.pivotX = 0f
                            v.pivotY = 0f
                            v.scaleX = rel
                            v.scaleY = rel
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (pendingRebuild) {
                        val repo = AiAutoClickerApp.instance.repository
                        val updated = repo.updateSettings { it.copy(toolbarScale = liveScale) }
                        RuntimeState.setSettings(updated)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun buildToolbarButton(key: String, scale: Float, showLabels: Boolean): View? {
        return when (key) {
            "play" -> createToolbarItem(key, R.drawable.ic_play, getString(R.string.tb_play), themeHex(R.color.gold_primary), scale, showLabels) {
                handlePlayPauseClicked()
            }.also {
                playPauseIcon = it.findViewWithTag("icon")
                playPauseLabel = it.findViewWithTag("label")
            }
            "stop" -> createToolbarItem(key, R.drawable.ic_stop, getString(R.string.tb_stop), "#F59E0B", scale, showLabels) {
                AiAutoClickerApp.instance.automationEngine.stop(releaseCapture = true)
                Toast.makeText(this, "Automation stopped", Toast.LENGTH_SHORT).show()
            }
            "area" -> createToolbarItem(key, R.drawable.ic_area, getString(R.string.tb_area), themeHex(R.color.gold_bright), scale, showLabels) {
                SelectionOverlayService.startNewArea(this)
            }
            "point" -> createToolbarItem(key, R.drawable.ic_point, getString(R.string.tb_point), themeHex(R.color.accent_alt_1), scale, showLabels) {
                addTapMarkerOnScreen()
            }
            "macro" -> createToolbarItem(key, R.drawable.ic_macro, getString(R.string.tb_macro), themeHex(R.color.accent_alt_2), scale, showLabels) {
                openActivityFromOverlay(MacroEditorActivity::class.java)
            }
            "skip" -> createToolbarItem(key, R.drawable.ic_skip, getString(R.string.tb_skip), themeHex(R.color.text_secondary), scale, showLabels) {
                handleQuickToggleAutoSkip()
            }.also {
                skipIcon = it.findViewWithTag("icon")
                skipLabel = it.findViewWithTag("label")
            }
            "settings" -> createToolbarItem(key, R.drawable.ic_settings, getString(R.string.tb_settings), themeHex(R.color.text_secondary), scale, showLabels) {
                openActivityFromOverlay(SettingsActivity::class.java)
            }
            "hide" -> createToolbarItem(key, R.drawable.ic_hide, getString(R.string.tb_hide), "#B0A899", scale, showLabels) {
                collapseToHandle()
            }
            "exit" -> createToolbarItem(key, R.drawable.ic_exit, getString(R.string.tb_exit), "#EF4444", scale, showLabels) {
                performFullExit()
            }
            else -> null
        }
    }

    private fun createToolbarItem(
        key: String,
        iconRes: Int,
        labelText: String,
        tintHex: String,
        scale: Float,
        showLabels: Boolean,
        onClick: () -> Unit
    ): View {
        val pad = DisplayHelper.dpToPx(this, (3.5f * scale).coerceIn(2f, 6f))
        val itemW = DisplayHelper.dpToPx(this, (if (showLabels) 46f else 36f) * scale)
        val iconSize = DisplayHelper.dpToPx(this, (18f * scale).coerceIn(12f, 26f))
        val margin = DisplayHelper.dpToPx(this, (1.5f * scale).coerceIn(1f, 3f))

        val item = LinearLayout(this).apply {
            tag = "btn_$key"
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumWidth = itemW
            setPadding(pad, pad, pad, pad)
            isClickable = true
            isFocusable = false
            contentDescription = labelText
            val lp = GridLayout.LayoutParams().apply {
                setMargins(margin, margin, margin, margin)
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
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.text_primary))
            textSize = (8.8f * scale).coerceIn(7f, 11.5f)
            maxLines = 1
            gravity = Gravity.CENTER
            visibility = if (showLabels) View.VISIBLE else View.GONE
        }

        item.addView(icon)
        item.addView(label)

        // Tap = click; quick drag = move toolbar; long-press + drag = rearrange button slot!
        var downRawX = 0f
        var downRawY = 0f
        var startParamX = 0
        var startParamY = 0
        var draggingToolbar = false
        var reordering = false
        var longPressJob: kotlinx.coroutines.Job? = null

        item.setOnTouchListener { v, event ->
            val p = toolbarParams ?: return@setOnTouchListener false
            val root = toolbarView ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startParamX = p.x
                    startParamY = p.y
                    draggingToolbar = false
                    reordering = false
                    longPressJob?.cancel()
                    longPressJob = serviceScope.launch {
                        kotlinx.coroutines.delay(350L)
                        if (!draggingToolbar) {
                            reordering = true
                            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                            v.alpha = 0.65f
                            v.setBackgroundResource(R.drawable.bg_pill_teal)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (reordering) {
                        val hoverKey = findButtonKeyAtRaw(event.rawX, event.rawY)
                        if (hoverKey != null && hoverKey != key) {
                            swapButtonOrder(key, hoverKey)
                        }
                        true
                    } else {
                        if (!draggingToolbar && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                            longPressJob?.cancel()
                            draggingToolbar = true
                        }
                        if (draggingToolbar) {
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
                }

                MotionEvent.ACTION_UP -> {
                    longPressJob?.cancel()
                    if (reordering) {
                        v.alpha = 1f
                        v.setBackgroundResource(R.drawable.bg_card)
                        val repo = AiAutoClickerApp.instance.repository
                        val updated = repo.updateSettings { it.copy(toolbarOrder = currentToolbarOrder) }
                        RuntimeState.setSettings(updated)
                        Toast.makeText(this, "Button order saved", Toast.LENGTH_SHORT).show()
                    } else if (draggingToolbar) {
                        persistToolbarPosition(p.x, p.y)
                    } else {
                        onClick()
                    }
                    draggingToolbar = false
                    reordering = false
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    longPressJob?.cancel()
                    v.alpha = 1f
                    v.setBackgroundResource(R.drawable.bg_card)
                    draggingToolbar = false
                    reordering = false
                    true
                }

                else -> false
            }
        }
        return item
    }

    private fun findButtonKeyAtRaw(rawX: Float, rawY: Float): String? {
        val loc = IntArray(2)
        for ((key, view) in buttonViews) {
            view.getLocationOnScreen(loc)
            if (rawX >= loc[0] && rawX <= loc[0] + view.width &&
                rawY >= loc[1] && rawY <= loc[1] + view.height
            ) {
                return key
            }
        }
        return null
    }

    private fun swapButtonOrder(aKey: String, bKey: String) {
        val list = currentToolbarOrder.toMutableList()
        val ia = list.indexOf(aKey)
        val ib = list.indexOf(bKey)
        if (ia < 0 || ib < 0 || ia == ib) return
        list[ia] = bKey
        list[ib] = aKey
        currentToolbarOrder = list

        val grid = gridView ?: return
        grid.removeAllViews()
        val orderedMap = linkedMapOf<String, View>()
        for (k in list) {
            val view = buttonViews[k] ?: continue
            orderedMap[k] = view
            grid.addView(view)
        }
        buttonViews.clear()
        buttonViews.putAll(orderedMap)
    }

    private fun attachDragListener(
        dragTarget: View,
        overlayRoot: View,
        params: WindowManager.LayoutParams,
        onDragFinished: () -> Unit
    ) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        dragTarget.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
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
                    moved = true
                    runCatching { windowManager.updateViewLayout(overlayRoot, params) }
                    updateToolbarExclusionRect()
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moved) onDragFinished()
                    true
                }
                else -> false
            }
        }
    }

    private var isToolbarTransitioning = false

    private fun collapseToHandle() {
        if (isToolbarTransitioning) return
        val repo = AiAutoClickerApp.instance.repository
        val updated = repo.updateSettings { it.copy(toolbarCollapsed = true) }
        RuntimeState.setSettings(updated)
        isCollapsed = true

        val currentToolbar = toolbarView
        if (currentToolbar == null) {
            showCollapsedHandle(animateIn = true)
            return
        }
        isToolbarTransitioning = true
        val slideDir = if ((toolbarParams?.x ?: 0) < DisplayHelper.getMetrics(this).width / 2) -1f else 1f
        val d = DisplayHelper.dpToPx(this, 18f).toFloat()
        currentToolbar.animate().cancel()
        currentToolbar.animate()
            .alpha(0f)
            .scaleX(0.72f)
            .scaleY(0.72f)
            .translationX(slideDir * d)
            .setDuration(200L)
            .setInterpolator(android.view.animation.AccelerateInterpolator(1.3f))
            .withEndAction {
                isToolbarTransitioning = false
                showCollapsedHandle(animateIn = true)
            }
            .start()
    }

    private fun showCollapsedHandle(animateIn: Boolean = false) {
        val prevX = toolbarParams?.x ?: handleParams?.x
        val prevY = toolbarParams?.y ?: handleParams?.y
        removeToolbarView()
        removeCollapsedHandle()

        val size = DisplayHelper.dpToPx(this, 44f)
        val metrics = DisplayHelper.getMetrics(this)
        val handle = ImageView(this).apply {
            setImageResource(R.drawable.ic_play)
            imageTintList = ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.text_on_teal))
            setBackgroundResource(R.drawable.bg_collapsed_handle)
            setPadding(
                DisplayHelper.dpToPx(context, 10f),
                DisplayHelper.dpToPx(context, 10f),
                DisplayHelper.dpToPx(context, 10f),
                DisplayHelper.dpToPx(context, 10f)
            )
            elevation = DisplayHelper.dpToPx(context, 8f).toFloat()
            contentDescription = "Reopen Clicxy floating menu"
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
                    handle.animate().scaleX(0.90f).scaleY(0.90f).setDuration(80L).start()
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

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handle.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                    if (!moved && event.actionMasked == MotionEvent.ACTION_UP && !isToolbarTransitioning) {
                        isToolbarTransitioning = true
                        val repo = AiAutoClickerApp.instance.repository
                        val updated = repo.updateSettings { it.copy(toolbarCollapsed = false) }
                        RuntimeState.setSettings(updated)
                        handle.animate().cancel()
                        handle.animate()
                            .alpha(0f)
                            .scaleX(0.45f)
                            .scaleY(0.45f)
                            .rotation(25f)
                            .setDuration(150L)
                            .setInterpolator(android.view.animation.AccelerateInterpolator())
                            .withEndAction {
                                isToolbarTransitioning = false
                                showExpandedToolbar(updated.toolbarLayout, animateIn = true)
                            }
                            .start()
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

        if (animateIn) {
            handle.alpha = 0f
            handle.scaleX = 0.35f
            handle.scaleY = 0.35f
            handle.rotation = -20f
            handle.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .rotation(0f)
                .setDuration(260L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.8f))
                .start()
        }
    }

    private fun handlePlayPauseClicked() {
        val settings = RuntimeState.settings.value
        if (settings.runMode == AppRunMode.SKIPPER_ONLY) {
            Toast.makeText(this, "Mode is Skipper Only — switch to Clicker Only or Both", Toast.LENGTH_SHORT).show()
            return
        }
        val engine = AiAutoClickerApp.instance.automationEngine
        val state = RuntimeState.automationState.value
        if (state == AutomationState.RUNNING || RuntimeState.pausedForAd.value) {
            engine.pause()
            return
        }

        if (!RuntimeState.accessibilityConnected.value) {
            Toast.makeText(this, "Enable Accessibility Service first", Toast.LENGTH_SHORT).show()
            return
        }

        val needsCapture = settings.activeMode == AutomationMode.OCR_MATCH ||
            settings.activeMode == AutomationMode.AI_SMART_CLICK ||
            (settings.runMode == AppRunMode.BOTH_AUTO && settings.autoSwitchOnAd) ||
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
        val settings = RuntimeState.settings.value
        if (settings.runMode == AppRunMode.CLICKER_ONLY) {
            Toast.makeText(this, "Mode is Clicker Only — switch to Both or Skipper Only", Toast.LENGTH_SHORT).show()
            return
        }
        val repo = AiAutoClickerApp.instance.repository
        val currentlyActive = com.adskipper.universal.Engine.state != com.adskipper.universal.EngineState.STOPPED || settings.autoSkipEnabled
        val next = !currentlyActive
        val updated = repo.updateSettings { it.copy(autoSkipEnabled = next) }
        RuntimeState.setSettings(updated)

        if (next) {
            com.adskipper.universal.Engine.start()
            if ((updated.autoSkipUseOcr || updated.autoSkipUseTemplateMatching) && !RuntimeState.screenCaptureActive.value) {
                ProjectionPermissionActivity.launch(this, startAutoSkipOnGrant = true)
            }
            Toast.makeText(this, "Ad Skipper started", Toast.LENGTH_SHORT).show()
        } else {
            AiAutoClickerApp.instance.automationEngine.stopAutoSkip()
            Toast.makeText(
                this,
                if (updated.runMode == AppRunMode.BOTH_AUTO) "Ad Skipper stopped (back to standby)" else "Ad Skipper stopped",
                Toast.LENGTH_SHORT
            ).show()
        }
        refreshAdMonitorUi()
    }

    private fun updatePlayPauseUi(state: AutomationState, pausedForAd: Boolean = false) {
        val icon = playPauseIcon ?: return
        val label = playPauseLabel ?: return
        val skipperOnly = RuntimeState.settings.value.runMode == AppRunMode.SKIPPER_ONLY
        when {
            skipperOnly -> {
                icon.setImageResource(R.drawable.ic_play)
                icon.imageTintList = ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(this, R.color.text_muted))
                label.text = "Off"
            }
            pausedForAd -> {
                icon.setImageResource(R.drawable.ic_pause)
                icon.imageTintList = ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(this, R.color.gold_bright))
                label.text = "Ad..."
            }
            state == AutomationState.RUNNING -> {
                icon.setImageResource(R.drawable.ic_pause)
                icon.imageTintList = ColorStateList.valueOf(Color.parseColor("#F59E0B"))
                label.text = getString(R.string.tb_pause)
            }
            else -> {
                icon.setImageResource(R.drawable.ic_play)
                icon.imageTintList = ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(this, R.color.gold_primary))
                label.text = getString(R.string.tb_play)
            }
        }
    }

    private fun updateSkipUi(enabled: Boolean, adActive: Boolean = false) {
        val icon = skipIcon ?: return
        val label = skipLabel ?: return
        val mode = RuntimeState.settings.value.runMode
        val guardOn = RuntimeState.adGuardWatching.value
        val engineRunning = com.adskipper.universal.Engine.state == com.adskipper.universal.EngineState.RUNNING
        val color = when {
            mode == AppRunMode.CLICKER_ONLY -> themeHex(R.color.text_muted)
            adActive -> themeHex(R.color.gold_bright)
            enabled || (mode == AppRunMode.SKIPPER_ONLY && engineRunning) -> "#22C55E"
            guardOn && engineRunning -> themeHex(R.color.gold_primary)
            else -> themeHex(R.color.text_secondary)
        }
        icon.imageTintList = ColorStateList.valueOf(Color.parseColor(color))
        label.setTextColor(
            if (enabled || guardOn || adActive) Color.parseColor(color)
            else androidx.core.content.ContextCompat.getColor(this, R.color.text_primary)
        )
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

    // ---- Movable numbered tap markers (with per-point × remove badge) ----

    private fun toggleTapMarkers() {
        if (tapMarkerViews.isNotEmpty()) {
            hideTapMarkers()
        } else {
            showTapMarkers()
        }
    }

    private fun showTapMarkers() {
        if (tapMarkers.isEmpty()) {
            addTapMarkerOnScreen()
        } else {
            tapMarkers.forEach { attachMarkerView(it) }
            RuntimeState.setTapMarkersVisible(tapMarkerViews.isNotEmpty())
        }
    }

    private fun hideTapMarkers() {
        removeAllTapMarkerViews()
        RuntimeState.setTapMarkersVisible(false)
    }

    private fun clearAllTapMarkers() {
        removeAllTapMarkerViews()
        tapMarkers = emptyList()
        AiAutoClickerApp.instance.repository.saveTapMarkers(emptyList())
        RuntimeState.setTapMarkersVisible(false)
    }

    private fun removeSingleTapMarker(markerId: String) {
        tapMarkerViews.remove(markerId)?.let { (view, _) ->
            runCatching { windowManager.removeView(view) }
        }
        RuntimeState.removeExclusionRect("marker_$markerId")
        val removed = tapMarkers.firstOrNull { it.id == markerId }
        tapMarkers = tapMarkers.filterNot { it.id == markerId }
        AiAutoClickerApp.instance.repository.saveTapMarkers(tapMarkers)
        RuntimeState.setTapMarkersVisible(tapMarkerViews.isNotEmpty())
        if (removed != null) {
            Toast.makeText(this, "Removed ${removed.label}", Toast.LENGTH_SHORT).show()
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
        Toast.makeText(this, "Point $nextNum added — drag to place, tap to add, × to remove", Toast.LENGTH_SHORT).show()
    }

    private fun attachMarkerView(marker: TapMarker) {
        if (tapMarkerViews.containsKey(marker.id)) return
        val circleSize = DisplayHelper.dpToPx(this, 34f)
        val delSize = DisplayHelper.dpToPx(this, 18f)
        val wrapSize = DisplayHelper.dpToPx(this, 44f)
        val m = DisplayHelper.getMetrics(this)

        val container = FrameLayout(this)

        val tv = TextView(this).apply {
            text = marker.number.toString()
            setTextColor(androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.text_on_teal))
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_collapsed_handle)
            elevation = DisplayHelper.dpToPx(context, 6f).toFloat()
            layoutParams = FrameLayout.LayoutParams(circleSize, circleSize, Gravity.BOTTOM or Gravity.START)
        }

        val delBadge = TextView(this).apply {
            text = "×"
            setTextColor(Color.WHITE)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            elevation = DisplayHelper.dpToPx(context, 8f).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#EF4444"))
                setStroke(
                    DisplayHelper.dpToPx(context, 1.2f),
                    androidx.core.content.ContextCompat.getColor(this@FloatingToolbarService, R.color.bg_charcoal)
                )
            }
            contentDescription = "Remove ${marker.label}"
            layoutParams = FrameLayout.LayoutParams(delSize, delSize, Gravity.TOP or Gravity.END)
            setOnClickListener {
                removeSingleTapMarker(marker.id)
            }
        }

        container.addView(tv)
        container.addView(delBadge)

        val circleOffsetX = circleSize / 2f
        val circleOffsetY = wrapSize - circleSize / 2f
        val lp = WindowManager.LayoutParams(
            wrapSize,
            wrapSize,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (marker.normX * m.width - circleOffsetX).roundToInt().coerceIn(0, (m.width - wrapSize).coerceAtLeast(0))
            y = (marker.normY * m.height - circleOffsetY).roundToInt().coerceIn(0, (m.height - wrapSize).coerceAtLeast(0))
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
                        lp.x = (startX + dx.roundToInt()).coerceIn(0, (dm.width - wrapSize).coerceAtLeast(0))
                        lp.y = (startY + dy.roundToInt()).coerceIn(0, (dm.height - wrapSize).coerceAtLeast(0))
                        runCatching { windowManager.updateViewLayout(container, lp) }
                        val nx = (lp.x + circleOffsetX) / dm.width.coerceAtLeast(1)
                        val ny = (lp.y + circleOffsetY) / dm.height.coerceAtLeast(1)
                        updateMarkerCoords(marker.id, nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
                        RuntimeState.setExclusionRect("marker_${marker.id}", PixelRect(lp.x, lp.y, lp.x + wrapSize, lp.y + wrapSize))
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
            windowManager.addView(container, lp)
            tapMarkerViews[marker.id] = container to lp
            RuntimeState.setExclusionRect("marker_${marker.id}", PixelRect(lp.x, lp.y, lp.x + wrapSize, lp.y + wrapSize))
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
            enabled = true,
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
        val circleSize = DisplayHelper.dpToPx(this, 34f)
        val wrapSize = DisplayHelper.dpToPx(this, 44f)
        val circleOffsetX = circleSize / 2f
        val circleOffsetY = wrapSize - circleSize / 2f
        val m = DisplayHelper.getMetrics(this)
        for (marker in tapMarkers) {
            val pair = tapMarkerViews[marker.id] ?: continue
            val (view, lp) = pair
            lp.x = (marker.normX * m.width - circleOffsetX).roundToInt().coerceIn(0, (m.width - wrapSize).coerceAtLeast(0))
            lp.y = (marker.normY * m.height - circleOffsetY).roundToInt().coerceIn(0, (m.height - wrapSize).coerceAtLeast(0))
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
        gridView = null
        buttonViews.clear()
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
        removeAdMonitorOverlay()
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
        const val ACTION_SHOW_MARKERS = "com.aiautoclicker.toolbar.SHOW_MARKERS"
        const val ACTION_HIDE_MARKERS = "com.aiautoclicker.toolbar.HIDE_MARKERS"
        const val ACTION_CLEAR_MARKERS = "com.aiautoclicker.toolbar.CLEAR_MARKERS"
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

        fun showMarkers(context: Context) {
            context.startService(Intent(context, FloatingToolbarService::class.java).apply {
                action = ACTION_SHOW_MARKERS
            })
        }

        fun hideMarkers(context: Context) {
            context.startService(Intent(context, FloatingToolbarService::class.java).apply {
                action = ACTION_HIDE_MARKERS
            })
        }

        fun clearMarkers(context: Context) {
            context.startService(Intent(context, FloatingToolbarService::class.java).apply {
                action = ACTION_CLEAR_MARKERS
            })
        }
    }
}
