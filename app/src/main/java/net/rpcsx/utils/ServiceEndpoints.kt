package net.rpcsx.utils

object ServiceEndpoints {
    val apiBase: String
        get() = if (SystemLocale.isSimplifiedChinese()) {
            "https://mpgame.lxyong.com/api"
        } else {
            "https://retroapp.rwemulator.com/retroapp"
        }

    val cdnBase: String
        get() = if (SystemLocale.isSimplifiedChinese()) {
            "https://cdn.lxyong.com"
        } else {
            "https://cdn.rwemulator.com"
        }
}
