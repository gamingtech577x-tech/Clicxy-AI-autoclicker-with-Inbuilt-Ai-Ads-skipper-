package com.aiautoclicker.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.service.ScreenCaptureService

/**
 * Lightweight translucent trampoline activity so pressing Play or Auto Skip from the floating
 * toolbar can request fresh Android 14+ MediaProjection consent without reopening MainActivity.
 */
class ProjectionPermissionActivity : AppCompatActivity() {

    private var startAutomationOnGrant = false
    private var startAutoSkipOnGrant = false
    private var openCropAfterCapture = false

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val svcIntent = Intent(this, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_START
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(this, svcIntent)
            } else {
                startService(svcIntent)
            }

            if (startAutomationOnGrant) {
                AiAutoClickerApp.instance.automationEngine.startOrResume()
            }
            if (startAutoSkipOnGrant) {
                AiAutoClickerApp.instance.automationEngine.startAutoSkipIfEnabled()
            }
            if (openCropAfterCapture) {
                Toast.makeText(this, "Capture started! Return and tap Capture Screen again.", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, "Screen capture permission denied", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startAutomationOnGrant = intent.getBooleanExtra(EXTRA_START_AUTOMATION, false)
        startAutoSkipOnGrant = intent.getBooleanExtra(EXTRA_START_AUTOSKIP, false)
        openCropAfterCapture = intent.getBooleanExtra(EXTRA_NOTIFY_READY, false)

        // Never launch a second MediaProjection session when one is already active —
        // Android revokes the existing projection, which used to kill the other service!
        if (ScreenCaptureService.instance != null && com.aiautoclicker.core.RuntimeState.screenCaptureActive.value) {
            if (startAutomationOnGrant) {
                AiAutoClickerApp.instance.automationEngine.startOrResume()
            }
            if (startAutoSkipOnGrant) {
                AiAutoClickerApp.instance.automationEngine.startAutoSkipIfEnabled()
            }
            if (openCropAfterCapture) {
                Toast.makeText(this, "Capture already active!", Toast.LENGTH_SHORT).show()
            }
            finish()
            return
        }

        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    companion object {
        private const val EXTRA_START_AUTOMATION = "start_automation"
        private const val EXTRA_START_AUTOSKIP = "start_autoskip"
        private const val EXTRA_NOTIFY_READY = "notify_ready"

        fun launch(
            context: Context,
            startAutomationOnGrant: Boolean = false,
            startAutoSkipOnGrant: Boolean = false,
            notifyReady: Boolean = false
        ) {
            val intent = Intent(context, ProjectionPermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_START_AUTOMATION, startAutomationOnGrant)
                putExtra(EXTRA_START_AUTOSKIP, startAutoSkipOnGrant)
                putExtra(EXTRA_NOTIFY_READY, notifyReady)
            }
            context.startActivity(intent)
        }
    }
}
