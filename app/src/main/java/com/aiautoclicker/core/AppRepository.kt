package com.aiautoclicker.core

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID

class AppRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()
    val skipRefsDir: File = File(context.applicationContext.filesDir, "skip_refs").apply {
        if (!exists()) mkdirs()
    }

    @Synchronized
    fun loadSettings(): AppSettings {
        val json = prefs.getString(KEY_SETTINGS, null) ?: return AppSettings()
        val parsed = runCatching {
            gson.fromJson(json, AppSettings::class.java) ?: AppSettings()
        }.getOrDefault(AppSettings())
        val defaultOrder = AppSettings.DEFAULT_TOOLBAR_ORDER
        val rawOrder = parsed.toolbarOrder as List<String>?
        val cleanOrder = buildList {
            if (rawOrder != null) {
                for (k in rawOrder) {
                    if (k in defaultOrder && k !in this) add(k)
                }
            }
            for (k in defaultOrder) {
                if (k !in this) add(k)
            }
        }
        val rawLayout = parsed.toolbarLayout as ToolbarLayout?
        val base = parsed.copy(
            toolbarScale = if (parsed.toolbarScale <= 0f) 0.82f else parsed.toolbarScale.coerceIn(0.60f, 1.45f),
            toolbarLayout = rawLayout ?: ToolbarLayout.TWO_COLUMN,
            toolbarOrder = cleanOrder
        )
        val rawRunMode = parsed.runMode as AppRunMode?
        val rawActiveMode = parsed.activeMode as AutomationMode?
        val rawModel = (parsed.aiModelId as String?)?.trim().orEmpty().ifBlank { AppSettings.DEFAULT_AI_MODEL }
        val rawPrompt = (parsed.aiSmartClickPrompt as String?) ?: ""
        var migrated = base.copy(
            runMode = rawRunMode ?: AppRunMode.BOTH_AUTO,
            activeMode = rawActiveMode ?: AutomationMode.OCR_MATCH,
            aiModelId = rawModel,
            aiMinCooldownSec = parsed.aiMinCooldownSec.coerceIn(1, 60),
            aiDailyCallLimit = parsed.aiDailyCallLimit.coerceIn(20, 2000),
            aiSmartClickPrompt = rawPrompt
        )
        if (parsed.settingsSchemaVersion < 2) {
            migrated = migrated.copy(
                showAdMonitor = true,
                adMonitorExpanded = true,
                adMonitorX = -1,
                adMonitorY = -1
            )
        }
        if (parsed.settingsSchemaVersion < 3) {
            migrated = migrated.copy(
                autoSwitchOnAd = true
            )
        }
        if (parsed.settingsSchemaVersion < 4) {
            migrated = migrated.copy(
                runMode = rawRunMode ?: AppRunMode.BOTH_AUTO,
                autoSwitchOnAd = (rawRunMode ?: AppRunMode.BOTH_AUTO) == AppRunMode.BOTH_AUTO,
                settingsSchemaVersion = 4
            )
        }
        if (parsed.settingsSchemaVersion < 5) {
            migrated = migrated.copy(
                aiEnabled = false,
                aiVerifyAds = true,
                aiModelId = rawModel,
                aiMinCooldownSec = 2,
                aiDailyCallLimit = 250,
                settingsSchemaVersion = 5
            )
        }
        if (parsed.settingsSchemaVersion < 6) {
            migrated = migrated.copy(
                aiMinCooldownSec = migrated.aiMinCooldownSec.coerceAtMost(2).coerceAtLeast(1),
                settingsSchemaVersion = 6
            )
        }
        if (parsed.settingsSchemaVersion < 8) {
            migrated = migrated.copy(
                aiLiveWatchAds = true,
                aiMinCooldownSec = migrated.aiMinCooldownSec.coerceAtLeast(4),
                settingsSchemaVersion = 8
            )
        }
        val safeMonitorScale = if (parsed.adMonitorScale <= 0f) 1.0f else parsed.adMonitorScale.coerceIn(0.65f, 1.55f)
        migrated = migrated.copy(
            adMonitorScale = safeMonitorScale,
            settingsSchemaVersion = maxOf(migrated.settingsSchemaVersion, 8)
        )
        return migrated
    }

    @Synchronized
    fun saveSettings(settings: AppSettings) {
        prefs.edit().putString(KEY_SETTINGS, gson.toJson(settings)).apply()
    }

    @Synchronized
    fun updateSettings(transform: (AppSettings) -> AppSettings): AppSettings {
        val updated = transform(loadSettings())
        saveSettings(updated)
        return updated
    }

    @Synchronized
    fun loadTargetAreas(): List<TargetArea> {
        val json = prefs.getString(KEY_AREAS, null) ?: return emptyList()
        val type = object : TypeToken<List<TargetArea>>() {}.type
        return runCatching {
            gson.fromJson<List<TargetArea>>(json, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveTargetAreas(areas: List<TargetArea>) {
        prefs.edit().putString(KEY_AREAS, gson.toJson(areas)).apply()
    }

    @Synchronized
    fun upsertTargetArea(area: TargetArea): List<TargetArea> {
        val list = loadTargetAreas().toMutableList()
        val idx = list.indexOfFirst { it.id == area.id }
        val stamped = area.copy(updatedAt = System.currentTimeMillis())
        if (idx >= 0) {
            list[idx] = stamped
        } else {
            list.add(stamped)
        }
        saveTargetAreas(list)
        return list
    }

    @Synchronized
    fun deleteTargetArea(areaId: String): List<TargetArea> {
        val list = loadTargetAreas().filterNot { it.id == areaId }
        saveTargetAreas(list)
        return list
    }

    @Synchronized
    fun toggleTargetArea(areaId: String, enabled: Boolean): List<TargetArea> {
        val list = loadTargetAreas().map {
            if (it.id == areaId) it.copy(enabled = enabled, updatedAt = System.currentTimeMillis()) else it
        }
        saveTargetAreas(list)
        return list
    }

    @Synchronized
    fun loadMacros(): List<Macro> {
        val json = prefs.getString(KEY_MACROS, null) ?: return emptyList()
        val type = object : TypeToken<List<Macro>>() {}.type
        return runCatching {
            gson.fromJson<List<Macro>>(json, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveMacros(macros: List<Macro>) {
        prefs.edit().putString(KEY_MACROS, gson.toJson(macros)).apply()
    }

    @Synchronized
    fun upsertMacro(macro: Macro): List<Macro> {
        val list = loadMacros().toMutableList()
        val idx = list.indexOfFirst { it.id == macro.id }
        val stamped = macro.copy(updatedAt = System.currentTimeMillis())
        if (idx >= 0) {
            list[idx] = stamped
        } else {
            list.add(stamped)
        }
        saveMacros(list)
        return list
    }

    @Synchronized
    fun duplicateMacro(macroId: String): Macro? {
        val list = loadMacros().toMutableList()
        val original = list.firstOrNull { it.id == macroId } ?: return null
        val copiedActions = original.actions.map {
            it.copy(id = UUID.randomUUID().toString())
        }
        val copy = original.copy(
            id = UUID.randomUUID().toString(),
            name = "${original.name} (Copy)",
            actions = copiedActions,
            updatedAt = System.currentTimeMillis()
        )
        list.add(copy)
        saveMacros(list)
        return copy
    }

    @Synchronized
    fun deleteMacro(macroId: String): List<Macro> {
        val list = loadMacros().filterNot { it.id == macroId }
        saveMacros(list)
        val settings = loadSettings()
        if (settings.activeMacroId == macroId) {
            saveSettings(settings.copy(activeMacroId = list.firstOrNull()?.id))
        }
        return list
    }

    @Synchronized
    fun loadSkipReferences(): List<SkipReference> {
        val json = prefs.getString(KEY_SKIP_REFS, null) ?: return emptyList()
        val type = object : TypeToken<List<SkipReference>>() {}.type
        return runCatching {
            gson.fromJson<List<SkipReference>>(json, type) ?: emptyList()
        }.getOrDefault(emptyList()).filter { File(it.imagePath).exists() }
    }

    @Synchronized
    fun saveSkipReferences(refs: List<SkipReference>) {
        prefs.edit().putString(KEY_SKIP_REFS, gson.toJson(refs)).apply()
    }

    @Synchronized
    fun addSkipReference(ref: SkipReference): List<SkipReference> {
        val list = loadSkipReferences().toMutableList()
        list.add(ref)
        saveSkipReferences(list)
        return list
    }

    @Synchronized
    fun toggleSkipReference(refId: String, enabled: Boolean): List<SkipReference> {
        val list = loadSkipReferences().map {
            if (it.id == refId) it.copy(enabled = enabled) else it
        }
        saveSkipReferences(list)
        return list
    }

    @Synchronized
    fun deleteSkipReference(refId: String): List<SkipReference> {
        val existing = loadSkipReferences()
        existing.firstOrNull { it.id == refId }?.let { ref ->
            runCatching { File(ref.imagePath).delete() }
        }
        val list = existing.filterNot { it.id == refId }
        saveSkipReferences(list)
        return list
    }

    @Synchronized
    fun loadTapMarkers(): List<TapMarker> {
        val json = prefs.getString(KEY_TAP_MARKERS, null) ?: return emptyList()
        val type = object : TypeToken<List<TapMarker>>() {}.type
        return runCatching {
            gson.fromJson<List<TapMarker>>(json, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveTapMarkers(markers: List<TapMarker>) {
        prefs.edit().putString(KEY_TAP_MARKERS, gson.toJson(markers)).apply()
    }

    companion object {
        private const val PREFS_NAME = "ai_auto_clicker_prefs"
        private const val KEY_SETTINGS = "settings_json"
        private const val KEY_AREAS = "target_areas_json"
        private const val KEY_MACROS = "macros_json"
        private const val KEY_SKIP_REFS = "skip_refs_json"
        private const val KEY_TAP_MARKERS = "tap_markers_json"
    }
}
