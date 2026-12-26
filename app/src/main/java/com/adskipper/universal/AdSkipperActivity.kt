package com.adskipper.universal

import com.aiautoclicker.R

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat

class AdSkipperActivity : AppCompatActivity() {

    private var updating = false
    private var autoStartAfterEnable = false

    private lateinit var swEnable: SwitchCompat
    private lateinit var tvEngine: TextView
    private lateinit var tvAccess: TextView
    private lateinit var tvOverlay: TextView
    private lateinit var tvCapture: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvAds: TextView
    private lateinit var tvTaps: TextView
    private lateinit var tvDismissed: TextView
    private lateinit var tvScans: TextView
    private lateinit var tvLog: TextView
    private lateinit var swTest: SwitchCompat
    private lateinit var swMenu: SwitchCompat

    private val refreshListener: () -> Unit = { refresh() }

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { continueEnable() }

    private val capturePermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val data = res.data
            if (res.resultCode == RESULT_OK && data != null) {
                MonitorService.start(this, res.resultCode, data, autoStartAfterEnable)
            } else {
                toast("Screen capture was not allowed. The app needs it to see ads.")
                setSwitch(false)
            }
            autoStartAfterEnable = false
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.uas_activity_main)

        swEnable = findViewById(R.id.swEnable)
        tvEngine = findViewById(R.id.tvEngine)
        tvAccess = findViewById(R.id.tvAccess)
        tvOverlay = findViewById(R.id.tvOverlay)
        tvCapture = findViewById(R.id.tvCapture)
        tvStatus = findViewById(R.id.tvStatus)
        tvAds = findViewById(R.id.tvAds)
        tvTaps = findViewById(R.id.tvTaps)
        tvDismissed = findViewById(R.id.tvDismissed)
        tvScans = findViewById(R.id.tvScans)
        tvLog = findViewById(R.id.tvLog)
        swTest = findViewById(R.id.swTest)
        swMenu = findViewById(R.id.swMenu)

        findViewById<android.view.View>(R.id.btnUasBack)?.setOnClickListener { finish() }

        swEnable.setOnCheckedChangeListener { _, checked ->
            if (updating) return@setOnCheckedChangeListener
            if (checked) {
                beginEnable(false)
            } else {
                Engine.stop()
                MonitorService.stop(this)
            }
        }

        findViewById<Button>(R.id.btnAccess).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }

        findViewById<Button>(R.id.btnStart).setOnClickListener {
            if (MonitorService.isRunning) {
                Engine.start()
            } else {
                setSwitch(true)
                beginEnable(true)
            }
        }
        findViewById<Button>(R.id.btnPause).setOnClickListener { Engine.pause() }
        findViewById<Button>(R.id.btnResume).setOnClickListener { Engine.resume() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { Engine.stop() }
        findViewById<Button>(R.id.btnResetStats).setOnClickListener { Engine.resetStats() }
        findViewById<Button>(R.id.btnClearLog).setOnClickListener { DebugLog.clear() }
        findViewById<Button>(R.id.btnCopyLog).setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Ad Skipper log", DebugLog.dump(150)))
            toast("Log copied")
        }

        swTest.isChecked = Prefs.testMode
        swTest.setOnCheckedChangeListener { _, c -> Prefs.testMode = c }
        swMenu.isChecked = Prefs.showMenu
        swMenu.setOnCheckedChangeListener { _, c ->
            Prefs.showMenu = c
            val m = MonitorService.menuOrNull()
            if (m != null) {
                if (c) m.show() else m.hide()
            }
        }

        bindSeek(
            findViewById(R.id.seekOpacity), findViewById(R.id.lblOpacity), 40,
            { Prefs.opacity }, { Prefs.opacity = it; MonitorService.menuOrNull()?.applyPrefs() },
            { "Menu opacity: $it%" }
        )
        bindSeek(
            findViewById(R.id.seekThr), findViewById(R.id.lblThr), 40,
            { Prefs.threshold }, { Prefs.threshold = it },
            { "Confidence needed to tap: $it%" }
        )
        bindSeek(
            findViewById(R.id.seekTimeout), findViewById(R.id.lblTimeout), 20,
            { Prefs.timeoutSec }, { Prefs.timeoutSec = it },
            { "Give up on one ad after: $it s" }
        )
        bindSeek(
            findViewById(R.id.seekTaps), findViewById(R.id.lblTaps), 1,
            { Prefs.maxTaps }, { Prefs.maxTaps = it },
            { "Max taps per ad: $it" }
        )
        bindSeek(
            findViewById(R.id.seekIdle), findViewById(R.id.lblIdle), 1,
            { Prefs.idleSec }, { Prefs.idleSec = it },
            { "Idle screen check every: $it s" }
        )
    }

    override fun onStart() {
        super.onStart()
        Engine.addListener(refreshListener)
        refresh()
    }

    override fun onStop() {
        Engine.removeListener(refreshListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun bindSeek(
        seek: SeekBar, label: TextView, min: Int,
        get: () -> Int, set: (Int) -> Unit, fmt: (Int) -> String
    ) {
        seek.progress = get() - min
        label.text = fmt(get())
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                val v = p + min
                label.text = fmt(v)
                if (fromUser) set(v)
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
    }

    // ---------- enable flow: notifications -> overlay (optional) -> accessibility -> screen capture ----------

    private fun beginEnable(autoStart: Boolean) {
        autoStartAfterEnable = autoStart
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        continueEnable()
    }

    private fun continueEnable() {
        if (!accessibilityEnabledInSettings()) {
            toast("Turn on Cliski in Accessibility, then come back and switch on again.")
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            setSwitch(false)
            return
        }
        if (Prefs.showMenu && !Settings.canDrawOverlays(this)) {
            toast("Floating menu needs 'Display over other apps' (Overlay > Open). Continuing without it.")
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        capturePermission.launch(mpm.createScreenCaptureIntent())
    }

    private fun accessibilityEnabledInSettings(): Boolean {
        if (AdAccessibilityService.instance != null) return true
        return com.aiautoclicker.service.AutoClickerAccessibilityService.isEnabledInSystemSettings(this)
    }

    private fun setSwitch(v: Boolean) {
        updating = true
        swEnable.isChecked = v
        updating = false
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private fun refresh() {
        val running = MonitorService.isRunning
        setSwitch(running)

        val connected = AdAccessibilityService.instance != null
        val inSettings = accessibilityEnabledInSettings()
        when {
            connected -> { tvAccess.text = "Accessibility: ON"; tvAccess.setTextColor(color(R.color.uas_accent)) }
            inSettings -> { tvAccess.text = "Accessibility: enabled, connecting..."; tvAccess.setTextColor(color(R.color.uas_warn)) }
            else -> { tvAccess.text = "Accessibility: OFF (required)"; tvAccess.setTextColor(color(R.color.uas_danger)) }
        }
        if (Settings.canDrawOverlays(this)) {
            tvOverlay.text = "Floating menu permission: ON"
            tvOverlay.setTextColor(color(R.color.uas_accent))
        } else {
            tvOverlay.text = "Floating menu permission: OFF"
            tvOverlay.setTextColor(color(R.color.uas_warn))
        }
        if (running) {
            tvCapture.text = "Screen capture: ON"
            tvCapture.setTextColor(color(R.color.uas_accent))
        } else {
            tvCapture.text = "Screen capture: not active (asked when you switch on)"
            tvCapture.setTextColor(color(R.color.uas_muted))
        }

        val st = Engine.state
        tvEngine.text = "Engine: ${st.name.lowercase()}" + if (Prefs.testMode) " (test mode)" else ""
        tvStatus.text = "Status: ${Engine.status}"
        tvAds.text = Engine.adsDetected.toString()
        tvTaps.text = Engine.taps.toString()
        tvDismissed.text = Engine.dismissed.toString()
        tvScans.text = "Scans: ${Engine.scans}"
        tvLog.text = DebugLog.dump(40)
    }

    private fun color(id: Int): Int = ContextCompat.getColor(this, id)
}
