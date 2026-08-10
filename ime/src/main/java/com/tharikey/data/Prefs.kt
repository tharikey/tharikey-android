package com.tharikey.data

import android.content.Context
import android.content.SharedPreferences

/**
 * The single config store shared by the keyboard [com.tharikey.ime.ThaanaInputMethodService] and the
 * settings app [com.tharikey.ui.SettingsActivity]. Because the IME and the settings UI ship in the same
 * app (same process), a plain private `SharedPreferences` is shared directly — no `ContentProvider`
 * needed. This is the Android analog of the macOS CFPreferences shared domain.
 *
 * Source of truth for: the active keyboard (scheme id), the app theme, and — Phase B — the per-keyboard
 * option toggles (the engine's `Scheme.options()`, e.g. the double-tap rules), keyed per scheme.
 */
object Prefs {
    private const val FILE = "tharikey_prefs"
    const val KEY_ACTIVE_SCHEME = "active_scheme"
    const val KEY_THEME = "theme_mode"
    const val DEFAULT_SCHEME = "phonetic-mobile"   // the touch-tuned phonetic variant (registered from assets)

    // Per-scheme option-default overrides — an escape hatch to force an option's default for a scheme
    // regardless of what the engine reports. Currently empty: the mobile scheme bakes its own defaults
    // (double-tap ON) into its TOML, so no override is needed. Kept for future per-scheme tuning.
    private val OPTION_DEFAULT_OVERRIDES: Map<String, Map<String, Boolean>> = emptyMap()

    /** The effective default for an option: an app override if present, else the engine's reported default. */
    fun optionDefault(scheme: String, name: String, engineDefault: Boolean): Boolean =
        OPTION_DEFAULT_OVERRIDES[scheme]?.get(name) ?: engineDefault

    fun of(context: Context): SharedPreferences =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // Legacy scheme ids remapped to their mobile equivalent (installs from before phonetic-mobile stored
    // the desktop "phonetic"). Applied on read so old prefs don't leave an orphaned/hidden active scheme.
    private val SCHEME_ALIASES = mapOf("phonetic" to "phonetic-mobile")

    // --- active keyboard ---
    fun activeScheme(context: Context): String {
        val stored = of(context).getString(KEY_ACTIVE_SCHEME, DEFAULT_SCHEME) ?: DEFAULT_SCHEME
        return SCHEME_ALIASES[stored] ?: stored
    }

    fun setActiveScheme(context: Context, id: String) =
        of(context).edit().putString(KEY_ACTIVE_SCHEME, id).apply()

    // --- theme ---
    fun themeMode(context: Context): ThemeMode =
        runCatching { ThemeMode.valueOf(of(context).getString(KEY_THEME, ThemeMode.SYSTEM.name)!!) }
            .getOrDefault(ThemeMode.SYSTEM)

    fun setThemeMode(context: Context, mode: ThemeMode) =
        of(context).edit().putString(KEY_THEME, mode.name).apply()

    // --- per-keyboard options (Phase B) — key = "opt:<scheme>:<name>" ---
    fun optionKey(scheme: String, name: String) = "opt:$scheme:$name"
    fun option(context: Context, scheme: String, name: String, default: Boolean): Boolean =
        of(context).getBoolean(optionKey(scheme, name), default)
    fun setOption(context: Context, scheme: String, name: String, on: Boolean) =
        of(context).edit().putBoolean(optionKey(scheme, name), on).apply()
}

enum class ThemeMode { SYSTEM, LIGHT, DARK }
