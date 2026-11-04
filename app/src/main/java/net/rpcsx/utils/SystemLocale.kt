package net.rpcsx.utils

import android.content.res.Resources
import java.util.Locale

/** Read the device locale, independently of any app-specific language override. */
object SystemLocale {
    val current: Locale
        get() = Resources.getSystem().configuration.locales[0]

    fun isSimplifiedChinese(locale: Locale = current): Boolean {
        if (locale.language != "zh") return false
        return when (locale.script) {
            "Hans" -> true
            "Hant" -> false
            else -> locale.country !in setOf("TW", "HK", "MO")
        }
    }
}
