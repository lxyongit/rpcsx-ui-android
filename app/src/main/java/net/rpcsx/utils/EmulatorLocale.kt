package net.rpcsx.utils

import android.content.Context
import android.util.Log
import net.rpcsx.RPCSX
import net.rpcsx.StoragePermission
import org.json.JSONObject
import java.util.Locale

object EmulatorLocale {
    private const val COMPLETED = "emulator_system_locale_initialized"

    fun initializeIfNeeded(context: Context) {
        if (!StoragePermission.isGranted(context) || !RPCSX.initialized ||
            RPCSX.activeLibrary.value == null || GeneralSettings[COMPLETED] == true) return

        try {
            val locale = SystemLocale.current
            val system = JSONObject(RPCSX.instance.settingsGet("")).getJSONObject("System")
            val language = system.getJSONObject("Language")
            val variants = language.getJSONArray("variants")
            val supported = (0 until variants.length()).map { variants.getString(it) }
            val selected = languageFor(locale).takeIf { it in supported }
                ?: "English (US)".takeIf { it in supported }
                ?: error("No supported emulator system language")
            check(RPCSX.instance.settingsSet("@@System@@Language", JSONObject.quote(selected))) {
                "Failed to set emulator system language"
            }

            system.optJSONObject("License Area")?.let { area ->
                val region = regionFor(locale)
                val areas = area.getJSONArray("variants")
                if ((0 until areas.length()).any { areas.getString(it) == region }) {
                    check(RPCSX.instance.settingsSet("@@System@@License Area", JSONObject.quote(region))) {
                        "Failed to set emulator license area"
                    }
                }
            }
            GeneralSettings[COMPLETED] = true
            GeneralSettings.sync()
        } catch (e: Exception) {
            // Leave the marker unset so a later launch can retry.
            Log.w("EmulatorLocale", "Failed to initialize emulator system locale", e)
        }
    }

    private fun languageFor(locale: Locale): String = when (locale.language) {
        "zh" -> if (SystemLocale.isSimplifiedChinese(locale)) "Chinese (Simplified)" else "Chinese (Traditional)"
        "ja" -> "Japanese"
        "en" -> if (locale.country == "GB") "English (UK)" else "English (US)"
        "fr" -> "French"
        "es" -> "Spanish"
        "de" -> "German"
        "it" -> "Italian"
        "nl" -> "Dutch"
        "pt" -> if (locale.country == "BR") "Portuguese (Brazil)" else "Portuguese (Portugal)"
        "ru" -> "Russian"
        "ko" -> "Korean"
        "fi" -> "Finnish"
        "sv" -> "Swedish"
        "da" -> "Danish"
        "no", "nb", "nn" -> "Norwegian"
        "pl" -> "Polish"
        "tr" -> "Turkish"
        else -> "English (US)"
    }

    private fun regionFor(locale: Locale): String = when (locale.country) {
        "JP" -> "SCEJ"
        "KR" -> "SCEK"
        "CN" -> "SCH"
        "TW", "HK", "MO", "SG", "MY", "TH", "ID", "PH", "VN" -> "SCEH"
        "US", "CA", "MX", "BR", "AR", "CL", "CO", "PE", "VE" -> "SCEA"
        "" -> when (locale.language) {
            "ja" -> "SCEJ"
            "ko" -> "SCEK"
            "zh" -> if (SystemLocale.isSimplifiedChinese(locale)) "SCH" else "SCEH"
            "en" -> "SCEA"
            else -> "SCEE"
        }
        else -> "SCEE"
    }
}
