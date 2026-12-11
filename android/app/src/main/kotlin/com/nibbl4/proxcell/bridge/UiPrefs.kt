package com.nibbl4.proxcell.bridge

import android.content.Context

/**
 * UI preferences only - for now a single key: the theme mode.
 *
 * Unrelated to the engine, so it does not enter the `GroupController` chain; the bridge
 * reads and writes it directly. Persistence is on the native side so that the Flutter
 * side takes no `shared_preferences` dependency (section 8).
 */
class UiPrefs(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)

    /** `system` | `light` | `dark`. An unknown value falls back to `system`. */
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
