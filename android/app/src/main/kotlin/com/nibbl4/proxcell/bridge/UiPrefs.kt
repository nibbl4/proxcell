package com.nibbl4.proxcell.bridge

import android.content.Context

/**
 * Yalnız arayüz tercihleri — şimdilik tek anahtar: tema modu.
 *
 * Motorla ilgisi yok, bu yüzden `GroupController` zincirine girmiyor; köprü doğrudan
 * okuyup yazıyor. Flutter tarafı `shared_preferences` bağımlılığı almasın diye (§8)
 * kalıcılık native tarafta.
 */
class UiPrefs(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)

    /** `system` | `light` | `dark`. Bilinmeyen değer `system`'e düşüyor. */
    var themeMode: String
        get() = prefs.getString(KEY_THEME, SYSTEM)?.takeIf { it in MODES } ?: SYSTEM
        set(value) {
            if (value in MODES) prefs.edit().putString(KEY_THEME, value).apply()
        }

    private companion object {
        const val KEY_THEME = "theme_mode"
        const val SYSTEM = "system"
        val MODES = setOf(SYSTEM, "light", "dark")
    }
}
