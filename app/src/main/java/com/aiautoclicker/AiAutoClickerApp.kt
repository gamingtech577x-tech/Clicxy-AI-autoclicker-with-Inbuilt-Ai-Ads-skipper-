package com.aiautoclicker

import android.app.Application
import com.aiautoclicker.core.AppRepository
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.service.AutomationEngine

class AiAutoClickerApp : Application() {

    lateinit var repository: AppRepository
        private set

    lateinit var automationEngine: AutomationEngine
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.adskipper.universal.App.init(this)
        repository = AppRepository(this)

        // Hydrate shared RuntimeState from persisted local storage.
        // Note: toolbar visibility is NEVER automatically enabled on launch!
        val loadedSettings = repository.loadSettings()
        RuntimeState.setSettings(loadedSettings)
        com.adskipper.universal.Prefs.testMode = loadedSettings.autoSkipTestMode
        RuntimeState.setTargetAreas(repository.loadTargetAreas())
        RuntimeState.setMacros(repository.loadMacros())
        RuntimeState.setSkipReferences(repository.loadSkipReferences())
        RuntimeState.setOverlayMenuVisible(false)

        automationEngine = AutomationEngine(this, repository)
        if (loadedSettings.autoSkipEnabled) {
            automationEngine.startAutoSkipIfEnabled()
        }
    }

    companion object {
        @Volatile
        lateinit var instance: AiAutoClickerApp
            private set
    }
}
