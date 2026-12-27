package com.aiautoclicker.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.core.PixelRect
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.TargetArea
import com.aiautoclicker.engine.GeometryUtils
import com.aiautoclicker.util.DisplayHelper
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-screen interactive area selection overlay.
 *
 * Features:
 * - Visible preset rectangle over the screen immediately when opened.
 * - Four draggable corner handles for resizing (generous touch radius).
 * - Dragging inside the rectangle moves the whole rectangle.
 * - Explicit Save and Cancel buttons (never auto-saves on finger lift!).
 * - Optional Delete button when editing an existing saved target area.
 * - Enforces minimum size and keeps the rectangle inside usable screen bounds.
 * - Handles rotation and display size changes properly.
 * - Hidden automatically during OCR frame capture via RuntimeState visibility callback.
 */
class SelectionOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var rootContainer: FrameLayout? = null
    private var selectionView: ResizableRectView? = null
    private var controlsBar: LinearLayout? = null

    private var mode: String = MODE_NEW_TARGET
    private var editingAreaId: String? = null
    private var editingAreaName: String = ""

    private val overlayVisibilityCallback: (Boolean) -> Unit = { visible ->
        rootContainer?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        RuntimeState.registerOverlayVisibilityCallback(overlayVisibilityCallback)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            closeOverlay()
            return START_NOT_STICKY
        }

        mode = intent?.getStringExtra(EXTRA_MODE) ?: MODE_NEW_TARGET
        editingAreaId = intent?.getStringExtra(EXTRA_AREA_ID)
        editingAreaName = intent?.getStringExtra(EXTRA_AREA_NAME).orEmpty()

        showOverlay()
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        selectionView?.updateDisplayBoundsAndPreserveRatio()
        positionControlsBar()
    }

    override fun onDestroy() {
        RuntimeState.unregisterOverlayVisibilityCallback(overlayVisibilityCallback)
        removeOverlayView()
        RuntimeState.setSelectionActive(false)
        instance = null
        super.onDestroy()
    }

    private fun showOverlay() {
        removeOverlayView()

        val metrics = DisplayHelper.getMetrics(this)
        val minW = DisplayHelper.dpToPx(this, 68f)
        val minH = DisplayHelper.dpToPx(this, 44f)

        val initialRect = when (mode) {
            MODE_EDIT_TARGET -> {
                val existing = RuntimeState.targetAreas.value.firstOrNull { it.id == editingAreaId }
                if (existing != null) {
                    editingAreaName = existing.name
                    GeometryUtils.toPixelRect(existing.rect, metrics.width, metrics.height, minW, minH)
                } else {
                    GeometryUtils.defaultSelectionRect(
                        metrics.usableBounds.left,
                        metrics.usableBounds.top,
                        metrics.usableBounds.right,
                        metrics.usableBounds.bottom,
                        minW,
                        minH
                    )
                }
            }

            MODE_AUTO_SKIP_REGION -> {
                val existingRegion = RuntimeState.settings.value.autoSkipRegion
                if (existingRegion != null) {
                    GeometryUtils.toPixelRect(existingRegion, metrics.width, metrics.height, minW, minH)
                } else {
                    GeometryUtils.defaultSelectionRect(
                        metrics.usableBounds.left,
                        metrics.usableBounds.top,
                        metrics.usableBounds.right,
                        metrics.usableBounds.bottom,
                        minW,
                        minH
                    )
                }
            }

            else -> {
                GeometryUtils.defaultSelectionRect(
                    metrics.usableBounds.left,
                    metrics.usableBounds.top,
                    metrics.usableBounds.right,
                    metrics.usableBounds.bottom,
                    minW,
                    minH
                )
            }
        }

        val container = FrameLayout(this)

        val rectView = ResizableRectView(
            context = this,
            initialRect = initialRect,
            usableBounds = metrics.usableBounds,
            screenWidth = metrics.width,
            screenHeight = metrics.height,
            minWidthPx = minW,
            minHeightPx = minH
        ) { updatedRect ->
            RuntimeState.setExclusionRect("selection", updatedRect)
            positionControlsBar()
        }

        val bar = buildControlsBar()
        container.addView(
            rectView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        container.addView(
            bar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        windowManager.addView(container, params)
        rootContainer = container
        selectionView = rectView
        controlsBar = bar
        RuntimeState.setSelectionActive(true)
        RuntimeState.setExclusionRect("selection", initialRect)
        container.post { positionControlsBar() }
    }

    private fun buildControlsBar(): LinearLayout {
        val padH = DisplayHelper.dpToPx(this, 14f)
        val padV = DisplayHelper.dpToPx(this, 8f)
        val margin = DisplayHelper.dpToPx(this, 6f)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_toolbar)
            setPadding(DisplayHelper.dpToPx(context, 8f), DisplayHelper.dpToPx(context, 6f), DisplayHelper.dpToPx(context, 8f), DisplayHelper.dpToPx(context, 6f))
            elevation = DisplayHelper.dpToPx(context, 8f).toFloat()
        }

        val titleLabel = TextView(this).apply {
            text = when (mode) {
                MODE_AUTO_SKIP_REGION -> "Skip Area"
                MODE_EDIT_TARGET -> "Edit"
                else -> "Area"
            }
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(DisplayHelper.dpToPx(context, 4f), 0, DisplayHelper.dpToPx(context, 8f), 0)
        }
        bar.addView(titleLabel)

        val saveBtn = TextView(this).apply {
            text = getString(R.string.save)
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_on_teal))
            textSize = 13f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setBackgroundColor(androidx.core.content.ContextCompat.getColor(context, R.color.gold_primary))
            setPadding(padH, padV, padH, padV)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = margin }
            layoutParams = lp
            setOnClickListener { handleSave() }
        }
        bar.addView(saveBtn)

        if (mode == MODE_EDIT_TARGET && editingAreaId != null) {
            val delBtn = TextView(this).apply {
                text = getString(R.string.delete)
                setTextColor(Color.WHITE)
                textSize = 13f
                setBackgroundColor(Color.parseColor("#B91C1C"))
                setPadding(padH, padV, padH, padV)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = margin }
                layoutParams = lp
                setOnClickListener { handleDelete() }
            }
            bar.addView(delBtn)
        }

        val cancelBtn = TextView(this).apply {
            text = getString(R.string.cancel)
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 13f
            setBackgroundColor(Color.parseColor("#334155"))
            setPadding(padH, padV, padH, padV)
            setOnClickListener { closeOverlay() }
        }
        bar.addView(cancelBtn)

        return bar
    }

    private fun positionControlsBar() {
        val bar = controlsBar ?: return
        val rect = selectionView?.currentRect ?: return
        val metrics = DisplayHelper.getMetrics(this)
        val lp = bar.layoutParams as? FrameLayout.LayoutParams ?: return
        val barW = if (bar.width > 0) bar.width else DisplayHelper.dpToPx(this, 240f)
        val barH = if (bar.height > 0) bar.height else DisplayHelper.dpToPx(this, 48f)
        val gap = DisplayHelper.dpToPx(this, 14f)

        val targetLeft = (rect.centerX() - barW / 2)
            .coerceIn(metrics.usableBounds.left + 8, (metrics.usableBounds.right - barW - 8).coerceAtLeast(8))
        val belowY = rect.bottom + gap
        val aboveY = rect.top - barH - gap
        val targetTop = when {
            belowY + barH <= metrics.usableBounds.bottom - 8 -> belowY
            aboveY >= metrics.usableBounds.top + 8 -> aboveY
            else -> (metrics.usableBounds.bottom - barH - 16).coerceAtLeast(metrics.usableBounds.top + 8)
        }

        lp.leftMargin = targetLeft
        lp.topMargin = targetTop
        bar.layoutParams = lp
    }

    private fun handleSave() {
        val rect = selectionView?.currentRect ?: return
        val metrics = DisplayHelper.getMetrics(this)
        val norm = GeometryUtils.toNormalizedRect(rect, metrics.width, metrics.height)
        val repo = AiAutoClickerApp.instance.repository

        if (mode == MODE_AUTO_SKIP_REGION) {
            val updated = repo.updateSettings { it.copy(autoSkipRegion = norm) }
            RuntimeState.setSettings(updated)
            Toast.makeText(this, "Auto Skip region saved", Toast.LENGTH_SHORT).show()
        } else {
            val existing = if (mode == MODE_EDIT_TARGET && editingAreaId != null) {
                repo.loadTargetAreas().firstOrNull { it.id == editingAreaId }
            } else {
                null
            }
            val areaCount = repo.loadTargetAreas().size
            val area = if (existing != null) {
                existing.copy(
                    rect = norm,
                    savedDisplayWidth = metrics.width,
                    savedDisplayHeight = metrics.height,
                    savedRotation = metrics.rotation
                )
            } else {
                TargetArea(
                    name = if (editingAreaName.isNotBlank()) editingAreaName else "Area ${areaCount + 1}",
                    rect = norm,
                    enabled = true,
                    savedDisplayWidth = metrics.width,
                    savedDisplayHeight = metrics.height,
                    savedRotation = metrics.rotation
                )
            }
            val list = repo.upsertTargetArea(area)
            RuntimeState.setTargetAreas(list)
            Toast.makeText(this, "Saved '${area.name}'", Toast.LENGTH_SHORT).show()
        }
        closeOverlay()
    }

    private fun handleDelete() {
        val id = editingAreaId ?: return
        val repo = AiAutoClickerApp.instance.repository
        val list = repo.deleteTargetArea(id)
        RuntimeState.setTargetAreas(list)
        Toast.makeText(this, "Area deleted", Toast.LENGTH_SHORT).show()
        closeOverlay()
    }

    private fun closeOverlay() {
        removeOverlayView()
        RuntimeState.setSelectionActive(false)
        stopSelf()
    }

    private fun removeOverlayView() {
        rootContainer?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        rootContainer = null
        selectionView = null
        controlsBar = null
    }

    private enum class DragMode {
        NONE,
        MOVE,
        TOP_LEFT,
        TOP_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_RIGHT
    }

    private class ResizableRectView(
        context: Context,
        initialRect: PixelRect,
        private var usableBounds: Rect,
        private var screenWidth: Int,
        private var screenHeight: Int,
        private val minWidthPx: Int,
        private val minHeightPx: Int,
        private val onRectChanged: (PixelRect) -> Unit
    ) : View(context) {

        var currentRect: PixelRect = initialRect
            private set

        private var dragMode: DragMode = DragMode.NONE
        private var lastTouchX: Float = 0f
        private var lastTouchY: Float = 0f

        private val density = context.resources.displayMetrics.density
        private val handleRadius = 11f * density
        private val handleHitRadius = 30f * density

        private val scrimPaint = Paint().apply {
            color = Color.argb(95, 0, 0, 0)
            style = Paint.Style.FILL
        }

        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(45, 212, 191)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * density
        }

        private val innerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(30, 20, 184, 166)
            style = Paint.Style.FILL
        }

        private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(20, 184, 166)
            style = Paint.Style.FILL
        }

        private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
        }

        private val dimTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 11.5f * density
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        private val drawRectF = RectF()

        fun updateDisplayBoundsAndPreserveRatio() {
            val norm = GeometryUtils.toNormalizedRect(currentRect, screenWidth, screenHeight)
            val metrics = DisplayHelper.getMetrics(context)
            usableBounds = metrics.usableBounds
            screenWidth = metrics.width
            screenHeight = metrics.height
            val raw = GeometryUtils.toPixelRect(norm, screenWidth, screenHeight, minWidthPx, minHeightPx)
            currentRect = GeometryUtils.clampRectWithinBounds(
                raw.left,
                raw.top,
                raw.right,
                raw.bottom,
                usableBounds.left,
                usableBounds.top,
                usableBounds.right,
                usableBounds.bottom,
                minWidthPx,
                minHeightPx
            )
            invalidate()
            onRectChanged(currentRect)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val r = currentRect
            val w = width.toFloat()
            val h = height.toFloat()

            // Four translucent scrim rectangles around the selected box
            canvas.drawRect(0f, 0f, w, r.top.toFloat(), scrimPaint)
            canvas.drawRect(0f, r.bottom.toFloat(), w, h, scrimPaint)
            canvas.drawRect(0f, r.top.toFloat(), r.left.toFloat(), r.bottom.toFloat(), scrimPaint)
            canvas.drawRect(r.right.toFloat(), r.top.toFloat(), w, r.bottom.toFloat(), scrimPaint)

            drawRectF.set(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
            canvas.drawRect(drawRectF, innerFillPaint)
            canvas.drawRect(drawRectF, borderPaint)

            val label = "${r.width()} × ${r.height()} px"
            canvas.drawText(
                label,
                drawRectF.centerX(),
                drawRectF.centerY() + (dimTextPaint.textSize * 0.35f),
                dimTextPaint
            )

            drawCornerHandle(canvas, r.left.toFloat(), r.top.toFloat())
            drawCornerHandle(canvas, r.right.toFloat(), r.top.toFloat())
            drawCornerHandle(canvas, r.left.toFloat(), r.bottom.toFloat())
            drawCornerHandle(canvas, r.right.toFloat(), r.bottom.toFloat())
        }

        private fun drawCornerHandle(canvas: Canvas, cx: Float, cy: Float) {
            canvas.drawCircle(cx, cy, handleRadius, handleFillPaint)
            canvas.drawCircle(cx, cy, handleRadius, handleStrokePaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x
            val y = event.y

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragMode = hitTest(x, y)
                    lastTouchX = x
                    lastTouchY = y
                    return dragMode != DragMode.NONE
                }

                MotionEvent.ACTION_MOVE -> {
                    if (dragMode == DragMode.NONE) return false
                    val dx = (x - lastTouchX).roundToInt()
                    val dy = (y - lastTouchY).roundToInt()
                    if (dx == 0 && dy == 0) return true

                    var newLeft = currentRect.left
                    var newTop = currentRect.top
                    var newRight = currentRect.right
                    var newBottom = currentRect.bottom

                    when (dragMode) {
                        DragMode.MOVE -> {
                            newLeft += dx
                            newRight += dx
                            newTop += dy
                            newBottom += dy
                        }

                        DragMode.TOP_LEFT -> {
                            newLeft = (newLeft + dx).coerceAtMost(newRight - minWidthPx)
                            newTop = (newTop + dy).coerceAtMost(newBottom - minHeightPx)
                        }

                        DragMode.TOP_RIGHT -> {
                            newRight = (newRight + dx).coerceAtLeast(newLeft + minWidthPx)
                            newTop = (newTop + dy).coerceAtMost(newBottom - minHeightPx)
                        }

                        DragMode.BOTTOM_LEFT -> {
                            newLeft = (newLeft + dx).coerceAtMost(newRight - minWidthPx)
                            newBottom = (newBottom + dy).coerceAtLeast(newTop + minHeightPx)
                        }

                        DragMode.BOTTOM_RIGHT -> {
                            newRight = (newRight + dx).coerceAtLeast(newLeft + minWidthPx)
                            newBottom = (newBottom + dy).coerceAtLeast(newTop + minHeightPx)
                        }

                        DragMode.NONE -> Unit
                    }

                    currentRect = GeometryUtils.clampRectWithinBounds(
                        leftInput = newLeft,
                        topInput = newTop,
                        rightInput = newRight,
                        bottomInput = newBottom,
                        boundLeft = usableBounds.left,
                        boundTop = usableBounds.top,
                        boundRight = usableBounds.right,
                        boundBottom = usableBounds.bottom,
                        minWidthPx = minWidthPx,
                        minHeightPx = minHeightPx
                    )
                    lastTouchX = x
                    lastTouchY = y
                    invalidate()
                    onRectChanged(currentRect)
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragMode = DragMode.NONE
                    // Explicitly DO NOT auto-save when finger lifts!
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun hitTest(x: Float, y: Float): DragMode {
            val r = currentRect
            if (isNear(x, y, r.left.toFloat(), r.top.toFloat())) return DragMode.TOP_LEFT
            if (isNear(x, y, r.right.toFloat(), r.top.toFloat())) return DragMode.TOP_RIGHT
            if (isNear(x, y, r.left.toFloat(), r.bottom.toFloat())) return DragMode.BOTTOM_LEFT
            if (isNear(x, y, r.right.toFloat(), r.bottom.toFloat())) return DragMode.BOTTOM_RIGHT
            if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) return DragMode.MOVE
            return DragMode.NONE
        }

        private fun isNear(x: Float, y: Float, tx: Float, ty: Float): Boolean {
            return abs(x - tx) <= handleHitRadius && abs(y - ty) <= handleHitRadius
        }
    }

    companion object {
        const val ACTION_START = "com.aiautoclicker.selection.START"
        const val ACTION_CANCEL = "com.aiautoclicker.selection.CANCEL"
        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_AREA_ID = "extra_area_id"
        const val EXTRA_AREA_NAME = "extra_area_name"

        const val MODE_NEW_TARGET = "new_target"
        const val MODE_EDIT_TARGET = "edit_target"
        const val MODE_AUTO_SKIP_REGION = "auto_skip_region"

        @Volatile
        var instance: SelectionOverlayService? = null
            private set

        fun startNewArea(context: Context) {
            val intent = Intent(context, SelectionOverlayService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_MODE, MODE_NEW_TARGET)
            }
            context.startService(intent)
        }

        fun startEditArea(context: Context, areaId: String, areaName: String) {
            val intent = Intent(context, SelectionOverlayService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_MODE, MODE_EDIT_TARGET)
                putExtra(EXTRA_AREA_ID, areaId)
                putExtra(EXTRA_AREA_NAME, areaName)
            }
            context.startService(intent)
        }

        fun startAutoSkipRegion(context: Context) {
            val intent = Intent(context, SelectionOverlayService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_MODE, MODE_AUTO_SKIP_REGION)
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SelectionOverlayService::class.java))
        }
    }
}
