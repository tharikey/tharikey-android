package com.tharikey.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tharikey.R
import com.tharikey.data.Prefs
import com.tharikey.data.SchemeAssets
import com.tharikey.data.ThemeMode
import com.tharikey.engine.OptionInfo
import com.tharikey.engine.SchemeInfo
import com.tharikey.engine.TharikeyEngine
import com.tharikey.ui.theme.TharikeyTheme
import kotlinx.coroutines.delay

/**
 * The launcher / setup + settings screen — the onboarding front door and the config surface. Drives
 * [Prefs] (shared with the keyboard service): the active keyboard (layout), the theme, and — Phase B —
 * per-keyboard options. Compose + Material 3, dark-mode aware.
 *
 * One coherent scroll (no app-bar + separate-header split): a single header block, then evenly-spaced
 * sections that scroll together.
 */
class SettingsActivity : ComponentActivity() {
    // Setup progress — whether ThariKey is enabled in system settings and selected as the active IME.
    // Re-read on every resume so the Set-up checklist ticks off as the user returns from those screens.
    private val imeEnabled = mutableStateOf(false)
    private val imeSelected = mutableStateOf(false)

    private fun refreshSetupStatus() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imeEnabled.value = imm.enabledInputMethodList.any { it.packageName == packageName }
        imeSelected.value =
            (Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: "")
                .substringBefore("/") == packageName
    }

    override fun onResume() {
        super.onResume()
        refreshSetupStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SchemeAssets.register(this)   // register app scheme assets (e.g. phonetic-mobile) before listing
        refreshSetupStatus()
        // Explicit edge-to-edge + (manifest) adjustResize + imePadding is the one combination where the
        // inset math is exact: the window never half-resizes, Compose pads precisely to the keyboard top,
        // and consumed insets can't double-count into a dead gap above the keyboard.
        enableEdgeToEdge()
        setContent {
            var theme by remember { mutableStateOf(Prefs.themeMode(this)) }
            TharikeyTheme(theme) {
                SettingsScreen(
                    theme = theme,
                    onThemeChange = { theme = it; Prefs.setThemeMode(this, it) },
                    setupEnabled = imeEnabled.value,
                    setupSelected = imeSelected.value,
                )
            }
        }
    }
}

private val GAP = 20.dp   // the one vertical rhythm used between every block

// The keyboards worth showing an average phone user — the everyday layouts + the Malé Latin baseline.
// The scholarly / niche schemes the engine also ships (iso15919, aletinu, male-latin-corpus) stay hidden
// here; they remain reachable to power users via TOML, just not in this picker. Order is the display order.
// Curated for the picker. `phonetic-mobile` is the touch-tuned phonetic (registered from assets) — it
// stands in for desktop `phonetic`, which is hidden on mobile.
private val VISIBLE_SCHEMES = listOf("phonetic-mobile", "typewriter", "dives-akuru", "male-latin")

// Engine options that do nothing on the touch keyboard (keys-path transforms the symbol page bypasses) —
// hidden from the mobile Options screen. Only `rufiyaa` for now; bracket-flip/smart-quotes are kept.
private val HIDDEN_OPTIONS = setOf("rufiyaa")

// Mobile-friendly option descriptions. The engine's text illustrates with inline Thaana glyphs / curly
// quotes (e.g. "a a → ާ", "“ ” ‘ ’") which are tiny and hard to read on the settings screen — plain words
// read better here. Keyed by option name; falls back to the engine description when absent.
private val OPTION_DESCRIPTIONS = mapOf(
    "double-tap-shift" to
        "Tap a key twice to type its shift-layer letter — the long vowels and accented consonants — instead of reaching for Shift.",
    "smart_quotes" to "Turns straight quotes into curly ones as you type.",
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SettingsScreen(
    theme: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    setupEnabled: Boolean,
    setupSelected: Boolean,
) {
    val ctx = LocalContext.current
    val schemes = remember {
        TharikeyEngine.schemes()
            .filter { it.id in VISIBLE_SCHEMES }
            .sortedBy { VISIBLE_SCHEMES.indexOf(it.id) }
    }
    var active by remember { mutableStateOf(Prefs.activeScheme(ctx)) }
    val setActive = { s: SchemeInfo -> active = s.id; Prefs.setActiveScheme(ctx, s.id) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier
                .fillMaxSize()
                // Inset padding BEFORE verticalScroll: the scroll viewport itself shrinks above the
                // keyboard/system bars, so the try-it field can always scroll into view. (The other way
                // round, the padding lives inside the scrolled content and the viewport stays fullscreen
                // behind the keyboard — content gets stuck under it.)
                .systemBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(GAP),
        ) {
            // --- Header (the only one) — the brand logo (coral mark + wordmark), theme-aware. ---
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val dark = isSystemInDarkTheme() && theme != ThemeMode.LIGHT || theme == ThemeMode.DARK
                Image(
                    painter = painterResource(if (dark) R.drawable.logo_dark else R.drawable.logo_light),
                    contentDescription = "ThariKey",
                    modifier = Modifier.height(52.dp),
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart,
                )
                Text(
                    "Thaana keyboard · engine ${TharikeyEngine.version()}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Section("Set up") {
                StepRow(
                    step = 1,
                    title = "Enable ThariKey",
                    subtitle = if (setupEnabled) "Enabled" else "Turn it on in system keyboard settings",
                    done = setupEnabled,
                ) { ctx.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
                StepRow(
                    step = 2,
                    title = "Select ThariKey",
                    subtitle = if (setupSelected) "Your current keyboard" else "Pick it from the keyboard switcher",
                    done = setupSelected,
                ) {
                    (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                        .showInputMethodPicker()
                }
                if (setupEnabled && setupSelected) {
                    Text(
                        "You're all set — tap a text field and start typing Thaana.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            Section("Keyboard") {
                Text(
                    "The active layout. Key layouts type by key position; transliteration types Thaana " +
                        "from Latin spelling.",
                    style = MaterialTheme.typography.bodyLarge,   // regular body size…
                    color = MaterialTheme.colorScheme.onSurfaceVariant,   // …but the same muted tone as the rest
                )
                val (keys, text) = schemes.partition { it.kind == "keys" }
                if (keys.isNotEmpty()) GroupLabel("Key layouts")
                keys.forEach { SchemeRow(it, active, setActive) }
                if (text.isNotEmpty()) GroupLabel("Transliteration")
                text.forEach { SchemeRow(it, active, setActive) }
            }

            // --- Options (per active keyboard) — the engine's toggleable niceties (e.g. double-tap for
            // long vowels, smart quotes). Empty for a text scheme, so the whole section hides. ---
            // HIDDEN_OPTIONS are engine options that are inert on the touch keyboard, so we don't surface
            // them: `rufiyaa` (a Shift+4→⃂ keys-path remap — mobile has a dedicated rufiyaa key on the
            // symbol page, which emits directly, bypassing the transform). Applies to every scheme.
            val options = remember(active) { TharikeyEngine.options(active).filter { it.name !in HIDDEN_OPTIONS } }
            if (options.isNotEmpty()) {
                Section("Options") {
                    options.forEach { opt ->
                        var on by remember(active, opt.name) {
                            // effective default = app override (e.g. mobile double-tap ON) else engine default
                            val default = Prefs.optionDefault(active, opt.name, opt.default)
                            mutableStateOf(Prefs.option(ctx, active, opt.name, default))
                        }
                        OptionRow(opt, on) { on = it; Prefs.setOption(ctx, active, opt.name, it) }
                    }
                }
            }

            Section("Appearance") {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    val modes = ThemeMode.entries
                    modes.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = theme == m,
                            onClick = { onThemeChange(m) },
                            shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                        ) { Text(m.name.lowercase().replaceFirstChar { it.uppercase() }) }
                    }
                }
            }

            // "Try it" — no card wrapper; the input is its own container. Just the section title + the field,
            // with corners rounded to match the other cards' 16dp.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Try it",
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                var tryText by remember { mutableStateOf("") }
                // Auto-scroll above the keyboard: Compose's built-in bring-into-view fires at FOCUS time —
                // before the IME is up, while the field is still visible — so nothing re-scrolls once the
                // viewport shrinks. Re-request once the IME is actually visible.
                val bringIntoView = remember { BringIntoViewRequester() }
                var focused by remember { mutableStateOf(false) }
                val imeVisible = WindowInsets.isImeVisible
                LaunchedEffect(imeVisible, focused) {
                    if (imeVisible && focused) { delay(80); bringIntoView.bringIntoView() }
                }
                OutlinedTextField(
                    value = tryText,
                    onValueChange = { tryText = it },
                    // placeholder, not label — a plain hint that just disappears on input (no floating-label
                    // transition, which clutters a simple try-it box).
                    placeholder = { Text("Tap here, switch to ThariKey, and type…") },
                    shape = RoundedCornerShape(16.dp),   // match the section-card roundness
                    // Fill with the card colour (flat, like the section cards) — no border at rest; only a
                    // faint focus outline when active so it doesn't shout.
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedBorderColor = Color.Transparent,
                        focusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .bringIntoViewRequester(bringIntoView)
                        .onFocusChanged { focused = it.isFocused },
                    minLines = 3,
                    // Thaana is RTL: cursor starts at the right, paragraphs run right-to-left. ContentOrRtl
                    // keeps pasted/typed Latin readable while defaulting the empty field to RTL.
                    textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrRtl),
                )
            }
        }
    }
}

/** A titled block: a section label above a rounded container with consistent inner spacing. */
@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),   // one notch down from 22
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            // Solid fill (no border) — the old 0.4-alpha fill was near-invisible in light mode (near-white
            // on white); at full alpha the grey card reads clearly on its own, no ugly outline needed.
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
        }
    }
}

@Composable
private fun GroupLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** One option row: label + description on the left, a switch on the right. */
@Composable
private fun OptionRow(opt: OptionInfo, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(opt.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            val desc = OPTION_DESCRIPTIONS[opt.name] ?: opt.description
            if (desc.isNotEmpty()) {
                Text(
                    desc,
                    style = MaterialTheme.typography.bodyMedium,   // was bodySmall — too small to read
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** A guided setup step: a blue number badge (→ checkmark once done) + title/subtitle, whole row tappable.
 * The badge uses `primary` so it matches the switch accent elsewhere on the screen. */
@Composable
private fun StepRow(step: Int, title: String, subtitle: String, done: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (done) "✓" else step.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!done) {
            Spacer(Modifier.width(8.dp))
            Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One selectable keyboard row (radio). */
@Composable
private fun SchemeRow(scheme: SchemeInfo, active: String, onSelect: (SchemeInfo) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = scheme.id == active, onClick = { onSelect(scheme) }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = scheme.id == active, onClick = { onSelect(scheme) })
        Spacer(Modifier.width(8.dp))
        Text(scheme.name, style = MaterialTheme.typography.bodyLarge)
    }
}
