package com.aiautoclicker

import android.app.Application
import com.aiautoclicker.ai.AiKeyStore
import com.aiautoclicker.ai.AiRateLimiter
import com.aiautoclicker.core.AppRepository
import com.aiautoclicker.core.AppRunMode
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.service.AutomationEngine

class AiAutoClickerApp : Application() {

    lateinit var repository: AppRepository
        private set

    lateinit var automationEngine: AutomationEngine
        private set

    lateinit var coordinator: com.aiautoclicker.automation.AutomationCoordinator
        private set

    lateinit var aiKeyStore: AiKeyStore
        private set

    val aiRateLimiter: AiRateLimiter = AiRateLimiter()

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.adskipper.universal.App.init(this)
        repository = AppRepository(this)
        aiKeyStore = AiKeyStore(this)

        // Hydrate shared RuntimeState from persisted local storage.
        // Note: toolbar visibility is NEVER automatically enabled on launch!
        val loadedSettings = repository.loadSettings()
        RuntimeState.setSettings(loadedSettings)
        com.adskipper.universal.Prefs.testMode = loadedSettings.autoSkipTestMode
        RuntimeState.setTargetAreas(repository.loadTargetAreas())
        RuntimeState.setMacros(repository.loadMacros())
        RuntimeState.setSkipReferences(repository.loadSkipReferences())
        RuntimeState.setTrackedTargets(repository.loadTrackedTargets())
        RuntimeState.setAutomationRules(repository.loadAutomationRules())
        RuntimeState.setAutomationHistory(repository.loadHistory())
        val savedGoals = repository.loadAiSmartGoals().let { list ->
            if (list.isEmpty() && loadedSettings.aiSmartClickPrompt.isNotBlank()) {
                val migrated = com.aiautoclicker.automation.AiSmartGoal(
                    name = loadedSettings.aiSmartClickPrompt.take(22).trim(),
                    prompt = loadedSettings.aiSmartClickPrompt
                )
                repository.upsertAiSmartGoal(migrated)
            } else list
        }
        RuntimeState.setAiSmartGoals(savedGoals)
        if (loadedSettings.languageCode.isNotBlank()) {
            androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.forLanguageTags(loadedSettings.languageCode)
            )
        }
        RuntimeState.setOverlayMenuVisible(false)
        aiKeyStore.getCallsToday()
        RuntimeState.setAiStatusSummary(
            when {
                !loadedSettings.aiEnabled -> "AI Off (local mode)"
                !aiKeyStore.hasApiKey() -> "AI Key missing (local mode)"
                else -> "AI Ready (${loadedSettings.aiModelId})"
            }
        )

        automationEngine = AutomationEngine(this, repository)
        coordinator = com.aiautoclicker.automation.AutomationCoordinator(this, repository, automationEngine.ocrEngine)
        if (loadedSettings.runMode == AppRunMode.SKIPPER_ONLY && loadedSettings.autoSkipEnabled) {
            automationEngine.startAutoSkipIfEnabled()
        }
    }

    companion object {
        @Volatile
        lateinit var instance: AiAutoClickerApp
            private set
    }
}
