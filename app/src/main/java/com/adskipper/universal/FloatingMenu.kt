package com.adskipper.universal

import com.aiautoclicker.R

import android.app.Service
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.max

/** Small draggable dark panel shown over other apps. It drives the same Engine as the app screen. */
class FloatingMenu(private val svc: Service) {

    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: View? = null
    private var lp: WindowManager.LayoutParams? = null
    private var tvStatus: TextView? = null
    private var tvDot: TextView? = null
    private var body: View? = null
    private var toggle: TextView? = null

    @Volatile private var area: Rect? = null

    private val listener: () -> Unit = { refresh() }

    fun bounds(): Rect? {
        val a = area ?: return null
        return Rect(a)
    }

    fun show() {
        if (root != null) return
        if (!Settings.canDrawOverlays(svc)) {
            DebugLog.add("Floating menu not shown: 'Display over other apps' permission is off")
            return
        }
        val themed = ContextThemeWrapper(svc, R.style.Theme_AdSkipper)
        val v = LayoutInflater.from(themed).inflate(R.layout.uas_view_floating_menu, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        params.x = Prefs.menuX
        params.y = Prefs.menuY
        params.alpha = Prefs.opacity / 100f
        lp = params

        tvStatus = v.findViewById(R.id.tvMenuStatus)
        tvDot = v.findViewById(R.id.tvDot)
        body = v.findViewById(R.id.menuBody)
        toggle = v.findViewById(R.id.btnToggle)

        v.findViewById<View>(R.id.btnMStart).setOnClickListener { Engine.start() }
        v.findViewById<View>(R.id.btnMPause).setOnClickListener { Engine.pause() }
        v.findViewById<View>(R.id.btnMResume).setOnClickListener { Engine.resume() }
        v.findViewById<View>(R.id.btnMStop).setOnClickListener { Engine.stop() }
        v.findViewById<View>(R.id.btnMClose).setOnClickListener { MonitorService.stop(svc) }
        toggle?.setOnClickListener {
            val expand = body?.visibility != View.VISIBLE
            Prefs.menuExpanded = expand
            applyExpanded(expand)
        }

        val header = v.findViewById<View>(R.id.menuHeader)
        header.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var downX = 0f
            private var downY = 0f

            override fun onTouch(view: View, e: MotionEvent): Boolean {
                val p = lp ?: return false
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = p.x
                        startY = p.y
                        downX = e.rawX
                        downY = e.rawY
                    }
                    MotionEvent.ACTION_MOVE -> {
                        p.x = max(0, startX + (e.rawX - downX).toInt())
                        p.y = max(0, startY + (e.rawY - downY).toInt())
                        pushLayout()
                    }
                    MotionEvent.ACTION_UP -> {
                        Prefs.menuX = p.x
                        Prefs.menuY = p.y
                    }
                }
                return true
            }
        })

        v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateBounds() }
        wm.addView(v, params)
        root = v
        Engine.addListener(listener)
        applyExpanded(Prefs.menuExpanded)
        refresh()
    }

    fun hide() {
        Engine.removeListener(listener)
        val v = root
        if (v != null) {
            try { wm.removeView(v) } catch (e: Exception) { }
        }
        root = null
        area = null
    }

    fun applyPrefs() {
        val p = lp ?: return
        p.alpha = Prefs.opacity / 100f
        pushLayout()
    }

    private fun applyExpanded(expand: Boolean) {
        body?.visibility = if (expand) View.VISIBLE else View.GONE
        toggle?.text = if (expand) "▾" else "▴"
    }

    private fun pushLayout() {
        val v = root ?: return
        val p = lp ?: return
        try { wm.updateViewLayout(v, p) } catch (e: Exception) { }
        updateBounds()
    }

    private fun updateBounds() {
        val v = root ?: return
        val p = lp ?: return
        area = Rect(p.x - 10, p.y - 10, p.x + v.width + 10, p.y + v.height + 10)
    }

    private fun refresh() {
        val st = Engine.state
        val color = when (st) {
            EngineState.RUNNING -> 0xFF00E5A8.toInt()
            EngineState.PAUSED -> 0xFFFFB020.toInt()
            EngineState.STOPPED -> 0xFF6B7683.toInt()
        }
        tvDot?.setTextColor(color)
        tvStatus?.text = Engine.status
    }
}
