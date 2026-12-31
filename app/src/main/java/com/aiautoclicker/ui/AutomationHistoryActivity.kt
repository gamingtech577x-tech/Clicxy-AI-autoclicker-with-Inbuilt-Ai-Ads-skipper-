package com.aiautoclicker.ui

import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.R
import com.aiautoclicker.automation.EventStatus
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.util.DisplayHelper
import com.google.gson.GsonBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated Automation History screen with logging On/Off switch, status filters,
 * JSON export via Storage Access Framework, and Clear History.
 */
class AutomationHistoryActivity : AppCompatActivity() {

    private lateinit var ui: AutomationUi.ScreenScaffold
    private lateinit var listContainer: LinearLayout
    private var filter: EventStatus? = null

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            val json = GsonBuilder().setPrettyPrinting().create()
                .toJson(AiAutoClickerApp.instance.repository.loadHistory())
            contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        }.onSuccess {
            Toast.makeText(this, "History exported", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "Export failed: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = AiAutoClickerApp.instance.repository
        val s = repo.loadSettings()

        ui = AutomationUi.buildScaffold(
            activity = this,
            title = "Automation History",
            subtitle = "Timestamps, detections, confidence & recovery log",
            toggleLabel = "Enable History Logging",
            initialEnabled = s.historyLoggingEnabled
        ) { enabled ->
            RuntimeState.setSettings(repo.updateSettings { it.copy(historyLoggingEnabled = enabled) })
        }

        val barCard = AutomationUi.card(this)
        val bAll = AutomationUi.glassButton(this, "All", true) { filter = null; renderHistory() }
        val bOk = AutomationUi.glassButton(this, "OK", false) { filter = EventStatus.SUCCESS; renderHistory() }
        val bRec = AutomationUi.glassButton(this, "Recovery", false) { filter = EventStatus.RECOVERY; renderHistory() }
        val bFail = AutomationUi.glassButton(this, "Failed", false) { filter = EventStatus.FAILED; renderHistory() }
        barCard.addView(AutomationUi.buttonRow(this, bAll, bOk, bRec, bFail))

        val bExport = AutomationUi.glassButton(this, "Export JSON", false) {
            exportLauncher.launch("clicxy_history.json")
        }
        val bClear = AutomationUi.glassButton(this, "Clear History", false) {
            repo.clearHistory()
            RuntimeState.setAutomationHistory(emptyList())
            renderHistory()
        }
        barCard.addView(AutomationUi.buttonRow(this, bExport, bClear))
        ui.content.addView(barCard)

        val listCard = AutomationUi.card(this)
        listCard.addView(AutomationUi.sectionTitle(this, "EVENT LOG"))
        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listCard.addView(listContainer)
        ui.content.addView(listCard)

        renderHistory()
    }

    private fun renderHistory() {
        listContainer.removeAllViews()
        val df = SimpleDateFormat("MMM dd HH:mm:ss", Locale.getDefault())
        val all = AiAutoClickerApp.instance.repository.loadHistory()
        val filtered = filter?.let { f -> all.filter { it.status == f } } ?: all

        if (filtered.isEmpty()) {
            listContainer.addView(AutomationUi.bodyText(this, "No history events match this filter yet.", muted = true))
            return
        }
        for (ev in filtered.take(150)) {
            val confStr = ev.confidence?.let { " • ${(it * 100).toInt()}%" } ?: ""
            listContainer.addView(TextView(this).apply {
                text = "[${df.format(Date(ev.timestamp))}] ${ev.source} • ${ev.status.label}$confStr\n${ev.actionName}\n${ev.detectionResult} → ${ev.finalResult}${if (ev.recoveryAttempt > 0) " (retry #${ev.recoveryAttempt})" else ""}"
                setTextColor(
                    ContextCompat.getColor(
                        this@AutomationHistoryActivity,
                        when (ev.status) {
                            EventStatus.FAILED -> R.color.status_error
                            EventStatus.WARNING, EventStatus.RECOVERY -> R.color.teal_bright
                            else -> R.color.text_primary
                        }
                    )
                )
                textSize = 11.2f
                setBackgroundResource(R.drawable.bg_monitor_btn)
                val p = DisplayHelper.dpToPx(this@AutomationHistoryActivity, 8f)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DisplayHelper.dpToPx(this@AutomationHistoryActivity, 6f) }
            })
        }
    }
}
