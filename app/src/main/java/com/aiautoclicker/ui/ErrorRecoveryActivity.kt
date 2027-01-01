package com.aiautoclicker.ui

import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.automation.EventStatus
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.util.DisplayHelper
import com.google.android.material.materialswitch.MaterialSwitch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated screen for Feature 5: AI Error Recovery Engine settings & live recovery log.
 */
class ErrorRecoveryActivity : AppCompatActivity() {

    private lateinit var ui: AutomationUi.ScreenScaffold
    private lateinit var logsContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = AiAutoClickerApp.instance.repository
        val s = repo.loadSettings()

        ui = AutomationUi.buildScaffold(
            activity = this,
            title = "Error Recovery",
            subtitle = "Safe retries, loading waits & auto-pause rules",
            toggleLabel = "Enable AI Error Recovery",
            initialEnabled = s.errorRecoveryEnabled
        ) { enabled ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(errorRecoveryEnabled = enabled) })
        }

        val accCard = AutomationUi.card(this)
        accCard.addView(AutomationUi.sectionTitle(this, getString(R.string.acc_protection_title).uppercase()))
        addToggleRow(accCard, getString(R.string.acc_protection_title), s.accessibilityProtectionEnabled) { v ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(accessibilityProtectionEnabled = v) })
        }
        accCard.addView(
            AutomationUi.bodyText(this, getString(R.string.acc_protection_desc), muted = true).apply {
                setPadding(0, DisplayHelper.dpToPx(this@ErrorRecoveryActivity, 4f), 0, 0)
            }
        )
        ui.content.addView(accCard)

        val cfgCard = AutomationUi.card(this)
        cfgCard.addView(AutomationUi.sectionTitle(this, "RECOVERY POLICY"))
        val etMaxRetries = AutomationUi.inputField(this, "Max retry count (0-10)", s.recoveryMaxRetries.toString())
        val etInterval = AutomationUi.inputField(this, "Retry interval (ms)", s.recoveryRetryIntervalMs.toString())
        val etMaxWait = AutomationUi.inputField(this, "Max waiting duration (ms)", s.recoveryMaxWaitMs.toString())

        cfgCard.addView(AutomationUi.bodyText(this, "Maximum retry count:", true))
        cfgCard.addView(etMaxRetries)
        cfgCard.addView(AutomationUi.bodyText(this, "Retry interval (ms):", true))
        cfgCard.addView(etInterval)
        cfgCard.addView(AutomationUi.bodyText(this, "Maximum waiting duration (ms):", true))
        cfgCard.addView(etMaxWait)

        val swAutoPause = addToggleRow(cfgCard, "Automatic pause on failure", s.recoveryAutoPause) { v ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(recoveryAutoPause = v) })
        }
        val swNotify = addToggleRow(cfgCard, getString(R.string.in_app_error_alerts_label), s.recoveryNotifyOnError) { v ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(recoveryNotifyOnError = v) })
        }
        val swLog = addToggleRow(cfgCard, "Log recovery attempts", s.recoveryLogAttempts) { v ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(recoveryLogAttempts = v) })
        }

        cfgCard.addView(AutomationUi.glassButton(this, "Save Recovery Settings", true) {
            val updated = repo.updateSettings {
                it.copy(
                    recoveryMaxRetries = (etMaxRetries.text.toString().toIntOrNull() ?: 3).coerceIn(0, 10),
                    recoveryRetryIntervalMs = (etInterval.text.toString().toLongOrNull() ?: 800L).coerceIn(250L, 10_000L),
                    recoveryMaxWaitMs = (etMaxWait.text.toString().toLongOrNull() ?: 15_000L).coerceIn(2_000L, 120_000L),
                    recoveryAutoPause = swAutoPause.isChecked,
                    recoveryNotifyOnError = swNotify.isChecked,
                    recoveryLogAttempts = swLog.isChecked
                )
            }
            RuntimeState.setSettings(updated)
            Toast.makeText(this, "Recovery settings saved", Toast.LENGTH_SHORT).show()
        })
        ui.content.addView(cfgCard)

        val logCard = AutomationUi.card(this)
        logCard.addView(AutomationUi.sectionTitle(this, "RECENT RECOVERY EVENTS"))
        logsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        logCard.addView(logsContainer)
        ui.content.addView(logCard)

        renderLogs()
    }

    override fun onResume() {
        super.onResume()
        renderLogs()
    }

    private fun addToggleRow(parent: LinearLayout, label: String, initial: Boolean, onChange: (Boolean) -> Unit): MaterialSwitch {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, DisplayHelper.dpToPx(this@ErrorRecoveryActivity, 4f), 0, DisplayHelper.dpToPx(this@ErrorRecoveryActivity, 4f))
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(ContextCompat.getColor(this@ErrorRecoveryActivity, R.color.text_primary))
            textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val sw = MaterialSwitch(this).apply {
            isChecked = initial
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }
        row.addView(sw)
        parent.addView(row)
        return sw
    }

    private fun renderLogs() {
        logsContainer.removeAllViews()
        val df = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val items = AiAutoClickerApp.instance.repository.loadHistory()
            .filter { it.status == EventStatus.RECOVERY || it.status == EventStatus.FAILED || it.status == EventStatus.WARNING }
            .take(25)

        if (items.isEmpty()) {
            logsContainer.addView(AutomationUi.bodyText(this, "No recovery or failure events recorded yet.", muted = true))
            return
        }
        for (ev in items) {
            logsContainer.addView(TextView(this).apply {
                text = "[${df.format(Date(ev.timestamp))}] ${ev.status.label} • ${ev.actionName}\n${ev.detectionResult} → ${ev.finalResult} (attempt ${ev.recoveryAttempt})"
                setTextColor(
                    ContextCompat.getColor(
                        this@ErrorRecoveryActivity,
                        if (ev.status == EventStatus.FAILED) R.color.status_error else R.color.teal_bright
                    )
                )
                textSize = 11.2f
                setBackgroundResource(R.drawable.bg_monitor_btn)
                val p = DisplayHelper.dpToPx(this@ErrorRecoveryActivity, 8f)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DisplayHelper.dpToPx(this@ErrorRecoveryActivity, 6f) }
            })
        }
    }
}
