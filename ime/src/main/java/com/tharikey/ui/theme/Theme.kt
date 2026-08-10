package com.tharikey.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.tharikey.data.ThemeMode

// ThariKey brand palette — ported from the Figma design tokens (workspace/assets/tharikey-theme-
// variables.json), the same set the website uses. Asana-derived neutrals; policy: BLUE is the working
// UI accent (switches, selection, section titles), CORAL is brand-only (the logo / keyboard pop), never
// a pervasive UI colour. accent = the text-legible deep blue (feedback.info); the bright accent.blue is
// too light for text/controls.

private val LightColors = lightColorScheme(
    primary = Color(0xFF4573D2),            // deep blue — the UI accent
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEAF0FB),   // accent.blue-subtle
    onPrimaryContainer = Color(0xFF1C3A72),
    secondary = Color(0xFF4573D2),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEAF0FB), // tonal buttons (Enable/Select) read blue-tinted
    onSecondaryContainer = Color(0xFF1C3A72),
    background = Color(0xFFFFFFFF),          // surface.bg
    onBackground = Color(0xFF1E1F21),       // text.default
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1E1F21),
    surfaceVariant = Color(0xFFF1F0EF),     // surface.hover — card fills
    onSurfaceVariant = Color(0xFF6D6F70),   // text.secondary
    outline = Color(0xFFD4CFC9),            // border.strong
    outlineVariant = Color(0xFFE4E1DD),     // border.default
    error = Color(0xFFE8564E),
    onError = Color(0xFFFFFFFF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF5B93E8),
    onPrimary = Color(0xFF0A1B33),
    primaryContainer = Color(0xFF24304A),   // accent.blue-subtle (dark)
    onPrimaryContainer = Color(0xFFCFE2FB),
    secondary = Color(0xFF5B93E8),
    onSecondary = Color(0xFF0A1B33),
    secondaryContainer = Color(0xFF24304A),
    onSecondaryContainer = Color(0xFFCFE2FB),
    background = Color(0xFF1D1F20),          // surface.bg (dark)
    onBackground = Color(0xFFE9E9E7),       // text.default (dark)
    surface = Color(0xFF1D1F20),
    onSurface = Color(0xFFE9E9E7),
    surfaceVariant = Color(0xFF2F2E31),     // surface.hover (dark) — card fills
    onSurfaceVariant = Color(0xFFA8A8A6),   // text.secondary (dark)
    outline = Color(0xFF4A4B4D),            // border.strong (dark)
    outlineVariant = Color(0xFF3C3D3F),     // border.default (dark)
    error = Color(0xFFE8615A),
    onError = Color(0xFF1D1F20),
)

@Composable
fun TharikeyTheme(themeMode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)
}
