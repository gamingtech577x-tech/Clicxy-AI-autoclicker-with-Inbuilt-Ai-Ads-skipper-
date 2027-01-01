package com.aiautoclicker.util

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.core.RuntimeState

/**
 * Per-app language helper supporting 10 major languages via AppCompatDelegate.
 * Works cleanly on Android 8+ (API 26–35) using autoStoreLocales + localeConfig.
 */
object LanguageManager {

    data class LanguageOption(
        val code: String,
        val nativeName: String,
        val englishName: String,
        val badge: String
    )

    val supportedLanguages: List<LanguageOption> = listOf(
        LanguageOption("en", "English", "English", "EN"),
        LanguageOption("hi", "हिन्दी", "Hindi", "HI"),
        LanguageOption("es", "Español", "Spanish", "ES"),
        LanguageOption("pt", "Português", "Portuguese", "PT"),
        LanguageOption("ar", "العربية", "Arabic", "AR"),
        LanguageOption("id", "Bahasa Indonesia", "Indonesian", "ID"),
        LanguageOption("bn", "বাংলা", "Bengali", "BN"),
        LanguageOption("fr", "Français", "French", "FR"),
        LanguageOption("ru", "Русский", "Russian", "RU"),
        LanguageOption("tr", "Türkçe", "Turkish", "TR")
    )

    fun optionFor(code: String): LanguageOption {
        val clean = code.trim().lowercase().substringBefore('-')
        return supportedLanguages.firstOrNull { it.code == clean } ?: supportedLanguages.first()
    }

    fun currentCode(savedCode: String): String {
        val appLocales = AppCompatDelegate.getApplicationLocales()
        val tag = if (!appLocales.isEmpty) appLocales.get(0)?.language.orEmpty() else ""
        val resolved = savedCode.ifBlank { tag }.ifBlank { "en" }
        return optionFor(resolved).code
    }

    fun applyLanguage(code: String) {
        val normalized = optionFor(code).code
        val repo = AiAutoClickerApp.instance.repository
        val updated = repo.updateSettings { it.copy(languageCode = normalized) }
        RuntimeState.setSettings(updated)
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(normalized))
    }

    fun shortLabel(context: Context, savedCode: String): String {
        val opt = optionFor(currentCode(savedCode))
        return opt.badge
    }
}
