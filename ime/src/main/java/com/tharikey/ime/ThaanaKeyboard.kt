package com.tharikey.ime

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tharikey.R
import com.tharikey.engine.TharikeyEngine

/** Keyboard palette — follows the system light/dark setting (keyboards conventionally track night mode).
 * Control keys (shift, backspace, layer toggles) sit on [mod], a subtle brand-coral tint that groups them
 * apart from content keys (Gboard-style). [accent] is the coral brand pop — the Enter key + active shift —
 * used sparingly (matches the app/website accent policy: coral is brand, not a pervasive UI colour). */
private data class KbColors(
    val surface: Color, val key: Color, val keyText: Color,
    val mod: Color, val modActive: Color, val modText: Color, val onAccent: Color,
)
private val LightKb = KbColors(
    surface = Color(0xFFECEAE8), key = Color.White, keyText = Color(0xFF1E1F21),
    // modActive = deeper muted coral (active shift only); other control keys use the subtle [mod] tint.
    mod = Color(0xFFE7D8D5), modActive = Color(0xFFC24A3E), modText = Color(0xFF1E1F21), onAccent = Color.White,
)
private val DarkKb = KbColors(
    surface = Color(0xFF141617), key = Color(0xFF2C2E30), keyText = Color(0xFFE9E9E7),
    mod = Color(0xFF322826), modActive = Color(0xFFB1544A), modText = Color(0xFFE9E9E7), onAccent = Color(0xFFF7ECEA),
)
private val LocalKb = staticCompositionLocalOf { LightKb }
// Letter-cap font size. Per-scheme: Dives Akuru glyphs are drawn much larger within the em than the other
// scripts (Noto Serif Dives Akuru is oversized by design), so its caps render smaller to sit like the rest.
private val LocalCapSize = staticCompositionLocalOf { 22.sp }

// Key geometry — matched to Gboard, MEASURED from a same-device screenshot (Pixel, 420dpi): Gboard's row
// pitch is ~164px ≈ 62.5dp → 56dp key + 6dp gap; its suggestion strip is 44dp and always present. Matching
// these (plus the bottom reserve in the service) puts our rows within a few px of Gboard's absolute key
// positions, so muscle memory carries. dp scales with density, so this holds across normal phones; a user
// height setting is the planned follow-up.
private val LocalKeyHeight = staticCompositionLocalOf { 47.dp }   // visual key fill height
private val KEY_VGUTTER = 12.dp   // gutter between rows; lives INSIDE each cell (6dp top + 6dp bottom)
private val KEY_HGUTTER = 5.dp    // gutter between columns (2.5dp each side, inside the cell)
// Each key's touch CELL is full-bleed — keyHeight+KEY_VGUTTER tall, full weight wide — so every pixel
// (gutters included) belongs to the nearest key; the visual is inset by half the gutter. Kills the dead
// gaps that used to swallow near-miss taps. (Vertical touch-bias + normalized tap stream for suggest =
// the Phase-2 hit-grid; see workspace/docs/android-touch-model.md.)

// Key caps render in our BUNDLED composite (res/font/tharikey_keyboard.ttf — see workspace/fonts/
// build_composite.py): AK Rasmee (Thaana + rufiyaa + ﷲ) + Noto Sans (Latin/digits/symbols/punct) +
// Noto Naskh Arabic + Noto Serif Dives Akuru (+ borrowed fill) + Material Symbols icons, all one face —
// so every cap and control-icon draws consistently regardless of device fonts. Thaana vowel keys map to
// STANDALONE fili twins in the PUA (F8A6+) — bare, centred copies with no dotted circle (see displayCap).
private val KbFont = FontFamily(Font(R.font.tharikey_keyboard))

/** Material Symbols glyphs (PUA) baked into the composite — the control-key + context-Enter icons. */
internal object KbIcons {
    const val Shift = ""
    const val Backspace = ""
    const val Return = ""        // default Enter (keyboard_return)
    const val Search = ""        // IME_ACTION_SEARCH
    const val Send = ""          // IME_ACTION_SEND
    const val Go = ""            // IME_ACTION_GO / NEXT (arrow_forward)
    const val Done = ""          // IME_ACTION_DONE
    const val Newline = ""       // multiline (subdirectory_arrow_left)
}

/**
 * The on-screen soft keyboard (Jetpack Compose, FlorisBoard-style). **Data-driven**: each key cap is the
 * Thaana the active scheme produces for that physical (US-QWERTY-positioned) key — read from the engine
 * via [TharikeyEngine.keyOutput], not hardcoded. So a new TOML scheme repaints the whole keyboard for free.
 *
 * The grid is QWERTY-positioned (LTR) because the phonetic/transliteration schemes are keyed by US-QWERTY
 * position; the *caps* are Thaana glyphs. The committed text is logical-order Thaana — the editor's bidi
 * makes it visually RTL (see docs/ime-engineering.md).
 *
 * Latency note (verify on-device): keep this composition shallow; key-down feedback must be immediate.
 */

/** One symbol/number key: [label] is shown and committed (via [out] if it differs), plus optional
 * long-press [alts]. Symbols are literal inserts — no engine round-trip — except the Dhivehi punctuation
 * (، ؛ ؟) which we emit directly in their Arabic forms (matching the desktop phonetic output). */
private data class Sym(val label: String, val out: String = label, val alts: List<String> = emptyList())

/** Two symbol pages, matched to Gboard's arrangement for muscle memory (page 2 = its "=\<" shift page).
 * Each page: two 10-key rows + a 7-key row (which the renderer flanks with the page-toggle + backspace,
 * mirroring the letter layer's shift/backspace row so key columns line up). */
// RTL note: paired delimiters are flipped — the key labelled "(" emits ")" (U+0029) etc., so bidi
// mirrors it to a visual opening bracket in the right-to-left Thaana run (same as the desktop
// `bracket_flip`). Label = what the user expects to see; `out` = the logically-correct codepoint.
private val SYM_PAGE1: List<List<Sym>> = listOf(
    "1234567890".map { Sym(it.toString()) },
    listOf(
        // Rufiyaa (U+20C2) is a first-class key on mobile — it's the local currency, so it takes the
        // prime page-1 slot; $ moves to the currency row on page 2. No long-press toggle needed.
        Sym("@"), Sym("#"), Sym("⃂"), Sym("_"), Sym("&"),
        Sym("-", alts = listOf("–", "—", "•")), Sym("+"), Sym("(", ")"), Sym(")", "("),
        Sym("/", alts = listOf("\\", "|")),
    ),
    listOf(
        Sym("*"), Sym("\"", alts = listOf("“", "”", "«", "»")), Sym("'", alts = listOf("‘", "’")),
        Sym(":"), Sym("؛"), Sym("!"), Sym("؟"),
    ),
)
private val SYM_PAGE2: List<List<Sym>> = listOf(
    listOf(Sym("~"), Sym("`"), Sym("|"), Sym("•"), Sym("±"), Sym("π"), Sym("÷"), Sym("×"), Sym("§"), Sym("Δ")),
    listOf(Sym("$"), Sym("£"), Sym("€"), Sym("¥"), Sym("^"), Sym("°"), Sym("="), Sym("{", "}"), Sym("}", "{"), Sym("\\")),
    listOf(Sym("%"), Sym("©"), Sym("®"), Sym("™"), Sym("✓"), Sym("[", "]"), Sym("]", "[")),
)

/** Long-press alternates for the bottom-row period. */
private val PERIOD_ALTS = listOf("…", "·", "!", "?")

/** Dives Akuru numerals (U+11950–11959) — replace the Latin number row on the symbol page for the Dives
 * scheme (like an Arabic keyboard showing Arabic-Indic digits), so they never crowd the main layout. */
private val DIVES_DIGITS: List<Sym> = (0x11950..0x11959).map { Sym(String(Character.toChars(it))) }

// --- Data-driven key layouts -------------------------------------------------------------------------
// The physical arrangement (which keys, which rows, how wide) is a VIEW concern — the engine only maps
// position→output. Each scheme picks a KeyLayout; the renderer sizes every key by its row's weight sum,
// so a row can hold ANY number of keys and rows needn't match each other. This is what lets typewriter
// / dives-akuru use their own arrangements instead of being crammed onto the qwerty positions.
private enum class Special { Shift, Backspace, Space, Enter, Symbols }
private sealed interface Slot { val weight: Float }
/** An engine-mapped key at US-QWERTY [pos]; cap + output come from the active scheme. [alts] overrides
 *  the default long-press set (letters default to their opt/shift_opt Arabic-layer glyphs). */
private data class Chr(val pos: Char, override val weight: Float = 1f, val alts: List<String>? = null) : Slot
/** A literal key — fixed [out] regardless of scheme (e.g. real punctuation on a layout whose `,`/`.`
 *  positions are letters). Bypasses the engine. */
private data class Lit(val label: String, val out: String, override val weight: Float = 1f, val alts: List<String>? = null) : Slot
private data class Sp(val kind: Special, override val weight: Float) : Slot
private data class Gap(override val weight: Float) : Slot   // indent
private class KeyLayout(val rows: List<List<Slot>>)         // letter-mode rows, incl. the bottom row

/** Standard qwerty arrangement (phonetic, transliteration). Last row is the bottom control row. */
private val QWERTY_LAYOUT = KeyLayout(listOf(
    "qwertyuiop".map { Chr(it) },
    listOf<Slot>(Gap(0.5f)) + "asdfghjkl".map { Chr(it) } + Gap(0.5f),
    listOf<Slot>(Sp(Special.Shift, 1.5f)) + "zxcvbnm".map { Chr(it) } + Sp(Special.Backspace, 1.5f),
    // Comma is the RTL comma (، U+060C) as a literal — the engine keys-path was passing the Latin comma
    // through on the primary plane. Period stays ASCII "." (the Dhivehi full stop).
    listOf(Sp(Special.Symbols, 1.5f), Lit("،", "،"), Sp(Special.Space, 5f), Chr('.', alts = PERIOD_ALTS), Sp(Special.Enter, 1.5f)),
))

/** Thaana Typewriter — the SIL physical-typewriter keymap, mirrored to mobile. a–z stay put; the six
 * letters SIL parks on punctuation keys are relocated to their physical spots (so muscle memory carries):
 * `[`→ ލ at row-1 end, `;`/`'`→ ފ/ﷲ at the home-row end, `,`/`.`/`/`→ ށ/ޓ/ޯ at row-3 end. Real
 * punctuation (، .) goes back on the bottom row as literals (its `,`/`.` positions are letters here). */
private val TYPEWRITER_LAYOUT = KeyLayout(listOf(
    "qwertyuiop".map { Chr(it) } + Chr('['),
    "asdfghjkl".map { Chr(it) } + Chr(';') + Chr('\''),
    listOf<Slot>(Sp(Special.Shift, 1.5f)) + "zxcvbnm".map { Chr(it) } + Chr(',') + Chr('.') + Chr('/') + Sp(Special.Backspace, 1.5f),
    listOf(Sp(Special.Symbols, 1.5f), Lit("،", "،"), Sp(Special.Space, 5f), Lit(".", ".", alts = PERIOD_ALTS), Sp(Special.Enter, 1.5f)),
))

/** Dives Akuru — SIL's `dives_akuru_inscript` keymap, mirrored key-for-key from the physical qwerty
 * hardware layout (its only muscle memory; the script is InScript-positional, not phonetic). All 34 base
 * glyphs are placed at their physical positions: row 1 = QWERTYUIOP + `[`/`]` (DDA/NUKTA); row 2 = the
 * home row + `;`/`'` (CA/TTA); row 3 = ZXCVBNM + `,`/`.`/`/` (GAP FILLER / DOUBLE DANDA / YA); the
 * number-row PREFIXED NASAL (`` ` ``) rides on the bottom row. Shift reaches the 28 independent-vowel /
 * aspirate glyphs (partial — several positions have no shift form, matching the source). NOTE: renders
 * as tofu until a Dives Akuru font (e.g. Noto Serif Dives Akuru) is installed; Dives numerals (base 0–9)
 * are not yet exposed on the grid — both are fonts-pass follow-ups. */
private val DIVES_LAYOUT = KeyLayout(listOf(
    "qwertyuiop".map { Chr(it) } + Chr('[') + Chr(']'),
    "asdfghjkl".map { Chr(it) } + Chr(';') + Chr('\''),
    listOf<Slot>(Sp(Special.Shift, 1.5f)) + "zxcvbnm".map { Chr(it) } + Chr(',') + Chr('.') + Chr('/') + Sp(Special.Backspace, 1.5f),
    listOf(Sp(Special.Symbols, 1.5f), Chr('`'), Sp(Special.Space, 5f), Sp(Special.Enter, 1.5f)),
))

/** The layout for a scheme (defaults to qwerty). */
private fun layoutFor(schemeId: String): KeyLayout = when (schemeId) {
    "typewriter" -> TYPEWRITER_LAYOUT
    "dives-akuru" -> DIVES_LAYOUT
    else -> QWERTY_LAYOUT
}

@Composable
fun ThaanaKeyboard(
    schemeId: String,
    actions: KeyboardActions,
    enterIcon: String = KbIcons.Return,   // context-aware: the service picks it from the editor's IME action
    modifier: Modifier = Modifier,
) {
    var shift by remember { mutableStateOf(false) }
    var symbols by remember { mutableStateOf(false) }
    var symPage by remember { mutableIntStateOf(0) }   // 0 = symbols page 1, 1 = page 2 (Gboard's =\< page)
    val layer = if (shift) "shift" else "base"
    val kb = if (isSystemInDarkTheme()) DarkKb else LightKb
    // A transliteration (text) scheme is typed in Latin and live-transformed, so its keys ARE Latin —
    // show a standard QWERTY, not Thaana caps. Only keys schemes paint engine-produced Thaana.
    val isText = remember(schemeId) { TharikeyEngine.schemeKind(schemeId) == "text" }
    // Long-press alternates render INLINE in the top strip — never a Popup window: a focusable popup
    // inside an IME steals input focus and tears the keyboard down. `null` = no pending alternates.
    var alts by remember { mutableStateOf<List<String>?>(null) }
    // Any key press dismisses a pending alternates strip.
    val dismiss = { alts = null }
    // Dives caps are oversized (see LocalCapSize) — shrink them in letter mode. The symbol page (Latin
    // digits/symbols) renders a touch larger; everything else is the normal cap size.
    val capSize = when {
        !symbols && schemeId == "dives-akuru" -> 15.sp
        symbols -> 24.sp
        else -> 22.sp
    }

    CompositionLocalProvider(LocalKb provides kb, LocalCapSize provides capSize) {
    // Bottom clearance for the gesture pill + the system's IME-mode buttons is handled OUTSIDE Compose:
    // the service pads the ComposeView by the live max(navigationBars, mandatorySystemGestures) inset
    // (see ThaanaInputMethodService.onCreateInputView). This composable only draws the keys.
    Surface(modifier = modifier.fillMaxWidth(), color = kb.surface) {
        Column(
            // No row spacing here — the 12dp row gutter now lives inside each full-bleed key cell (so
            // gutter taps register). The top padding adds the other half-gutter so the gap above row 1
            // equals the full inter-row gutter (each row only carries its own half at the top).
            Modifier.fillMaxWidth().padding(horizontal = 4.dp).padding(top = KEY_VGUTTER / 2),
        ) {
            // Top strip — rendered only when in use (long-press alternates now; tharikey-suggest will
            // make it persistent). Hiding it costs nothing positionally: the IME window is BOTTOM-
            // anchored, so the key rows keep their Gboard-matched absolute positions — the strip grows
            // the window upward above the keys without moving them.
            alts?.let { pending ->
                Box(Modifier.fillMaxWidth().height(LocalKeyHeight.current + KEY_VGUTTER)) {
                    AltStrip(pending) { g -> actions.onText(g); dismiss() }
                }
            }

            if (!symbols) {
                // Letter mode — render the active scheme's data-driven layout. Rows size themselves by
                // weight sum, so any arrangement (qwerty, typewriter, dives) works. Columns line up
                // because the gutter lives inside each full-bleed cell (see Key).
                layoutFor(schemeId).rows.forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { slot ->
                            when (slot) {
                                is Gap -> Spacer(Modifier.weight(slot.weight))
                                is Lit -> LetterKey(
                                    cap = slot.label,
                                    hasAlts = slot.alts != null,
                                    weight = slot.weight,
                                    onTap = { dismiss(); actions.onText(slot.out) },
                                    onLongPress = { slot.alts?.let { alts = it } },
                                )
                                is Sp -> when (slot.kind) {
                                    Special.Shift -> ModifierKey(KbIcons.Shift, slot.weight, active = shift, icon = true) { dismiss(); shift = !shift }
                                    Special.Backspace -> RepeatKey(KbIcons.Backspace, slot.weight, icon = true) { dismiss(); actions.onBackspace() }
                                    Special.Space -> SpaceKey(Modifier.weight(slot.weight),
                                        onTap = { dismiss(); actions.onKey(' ', false) },
                                        onLongPress = { dismiss(); actions.onSwitchKeyboard() })
                                    Special.Enter -> ModifierKey(enterIcon, slot.weight, icon = true) { dismiss(); actions.onEnter() }
                                    Special.Symbols -> ModifierKey("?123", slot.weight) {
                                        dismiss(); symbols = true; symPage = 0
                                    }
                                }
                                is Chr -> {
                                    val key = slot.pos.toString()
                                    // Both computed unconditionally (Compose remember must be stable);
                                    // text schemes ignore the engine values and render Latin.
                                    val engineCap = remember(schemeId, layer, key) {
                                        TharikeyEngine.keyOutput(schemeId, layer, key)
                                    }
                                    val engineAlts = remember(schemeId, key) {
                                        listOf("opt", "shift_opt")
                                            .map { TharikeyEngine.keyOutput(schemeId, it, key) }
                                            .filter { it.isNotEmpty() }.distinct()
                                    }
                                    val cap = if (isText) (if (shift) key.uppercase() else key)
                                              else engineCap.ifEmpty { key }
                                    val keyAlts = slot.alts ?: if (isText) emptyList() else engineAlts
                                    val emitCh = if (isText && shift) slot.pos.uppercaseChar() else slot.pos
                                    val emitShift = if (isText) false else shift
                                    LetterKey(
                                        cap = cap,
                                        hasAlts = keyAlts.isNotEmpty(),
                                        onTap = { dismiss(); actions.onKey(emitCh, emitShift); shift = false },
                                        onLongPress = { alts = keyAlts },
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // Dives shows its own numerals on the page-1 number row (rest of the symbols stay Latin).
                val page1 = if (schemeId == "dives-akuru") listOf(DIVES_DIGITS) + SYM_PAGE1.drop(1) else SYM_PAGE1
                val pageRows = if (symPage == 0) page1 else SYM_PAGE2
                pageRows.forEachIndexed { i, row ->
                    Row(Modifier.fillMaxWidth()) {
                        // Last grid row: page-toggle (replaces shift) + the 7 keys + backspace, columns
                        // aligned with the letter layer's shift/⌫ row.
                        if (i == pageRows.lastIndex) {
                            ModifierKey(if (symPage == 0) "=\\<" else "?123", weight = 1.5f) {
                                dismiss(); symPage = if (symPage == 0) 1 else 0
                            }
                        }
                        row.forEach { sym ->
                            LetterKey(
                                cap = sym.label,
                                hasAlts = sym.alts.isNotEmpty(),
                                onTap = { dismiss(); actions.onText(sym.out) },   // symbols = literal inserts
                                onLongPress = { alts = sym.alts },
                            )
                        }
                        if (i == pageRows.lastIndex) {
                            RepeatKey(KbIcons.Backspace, weight = 1.5f, icon = true) { dismiss(); actions.onBackspace() }
                        }
                    }
                }
                // Symbol-mode bottom row (universal — symbols are the same for every scheme).
                Row(Modifier.fillMaxWidth()) {
                    val lettersLabel = if (isText) "ABC" else "ހށނ"
                    ModifierKey(lettersLabel, weight = 1.5f) { dismiss(); symbols = false }
                    LetterKey(cap = "،", onTap = { dismiss(); actions.onText("،") })
                    SpaceKey(Modifier.weight(5f), onTap = { dismiss(); actions.onKey(' ', false) },
                        onLongPress = { dismiss(); actions.onSwitchKeyboard() })
                    LetterKey(cap = ".", hasAlts = true,
                        onTap = { dismiss(); actions.onText(".") }, onLongPress = { alts = PERIOD_ALTS })
                    ModifierKey(enterIcon, weight = 1.5f, icon = true) { dismiss(); actions.onEnter() }
                }
            }
        }
    }
    }
}

/** Callbacks the keyboard raises to the service. */
interface KeyboardActions {
    fun onKey(ch: Char, shift: Boolean)
    fun onText(text: String)   // commit a literal string (long-press alternates — bypasses the keys path)
    fun onBackspace()
    fun onEnter()
    fun onSwitchKeyboard()
}

/**
 * A key cap that is a lone Thaana fili (vowel diacritic, U+07A6–U+07B0) is a combining mark — it renders
 * as nothing on its own. Our bundled font carries a bare, centred STANDALONE twin of each fili in the PUA
 * (F8A6 + offset — see build_composite.py add_standalone_fili); map the fili cap to its twin so vowel keys
 * show the mark cleanly with no dotted-circle carrier. Any other lone combining mark falls back to the
 * dotted-circle convention (U+25CC ◌); base letters pass through unchanged.
 */
private fun displayCap(cap: String): String {
    if (cap.isEmpty()) return cap
    val cp = cap.codePointAt(0)
    if (cap.length == Character.charCount(cp)) {   // a single codepoint (may be an SMP surrogate pair)
        // Thaana fili → standalone twin; Dives Akuru combining marks (vowel signs, virama, anusvara, …) →
        // their twins. Both are baked bare + centred into the PUA so the vowel keys aren't blank.
        if (cp in 0x07A6..0x07B0) return (0xF8A6 + (cp - 0x07A6)).toChar().toString()
        if (cp in 0x11900..0x1195F && isMark(cp)) return (0xF700 + (cp - 0x11900)).toChar().toString()
    }
    return if (Character.getType(cap[0]) == Character.NON_SPACING_MARK.toInt()) "◌$cap" else cap
}

private fun isMark(cp: Int): Boolean = when (Character.getType(cp)) {
    Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
    Character.ENCLOSING_MARK.toInt() -> true
    else -> false
}

@Composable
private fun RowScope.LetterKey(
    cap: String,
    hasAlts: Boolean = false,
    weight: Float = 1f,
    onTap: () -> Unit,
    onLongPress: () -> Unit = {},
) {
    Key(Modifier.weight(weight), onTap = onTap, onLongTap = if (hasAlts) onLongPress else null) {
        Text(displayCap(cap), fontFamily = KbFont, fontSize = LocalCapSize.current, color = LocalKb.current.keyText, textAlign = TextAlign.Center)
    }
}

/** Long-press alternates, rendered inline in the top strip (no Popup window — see [ThaanaKeyboard]). Each
 * alternate is styled to match a normal key: a full-bleed cell with the same gutter-inset rounded visual
 * and height, so it doesn't read as an oversized borderless tile. */
@Composable
private fun AltStrip(alts: List<String>, onPick: (String) -> Unit) {
    val kb = LocalKb.current
    Row(
        Modifier.fillMaxWidth().height(LocalKeyHeight.current + KEY_VGUTTER).horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        alts.forEach { g ->
            Box(
                Modifier.width(LocalKeyHeight.current + KEY_HGUTTER).fillMaxHeight().clickable { onPick(g) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.fillMaxSize().padding(horizontal = KEY_HGUTTER / 2, vertical = KEY_VGUTTER / 2)
                        .clip(RoundedCornerShape(6.dp)).background(kb.key),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(displayCap(g), fontFamily = KbFont, fontSize = 22.sp, color = kb.keyText)
                }
            }
        }
    }
}

@Composable
private fun RowScope.ModifierKey(label: String, weight: Float, active: Boolean = false, icon: Boolean = false, onTap: () -> Unit) {
    val kb = LocalKb.current
    // Control keys share the subtle coral-tinted [mod] background (Gboard groups them the same way —
    // Enter included). The coral pop is reserved for the ACTIVE shift state only. Icon labels (Material
    // Symbols glyphs) render a touch larger than text labels (?123) to match Gboard's icon sizing.
    Key(Modifier.weight(weight), bg = if (active) kb.modActive else kb.mod, onTap = onTap) {
        Text(label, fontFamily = KbFont, fontSize = if (icon) 24.sp else 16.sp,
            color = if (active) kb.onAccent else kb.modText, textAlign = TextAlign.Center)
    }
}

/** A modifier-styled key that fires once on tap, then auto-repeats while held (backspace). */
@Composable
private fun RowScope.RepeatKey(label: String, weight: Float, icon: Boolean = false, onRepeat: () -> Unit) {
    val kb = LocalKb.current
    val scope = rememberCoroutineScope()
    // Raw pointerInput (needed for hold-to-repeat) has no built-in press feedback, so unlike the other
    // keys backspace showed no reaction. Drive an interaction source manually to get the same ripple.
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier.weight(weight).height(LocalKeyHeight.current + KEY_VGUTTER)   // full-bleed cell
            .indication(interaction, LocalIndication.current)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val press = PressInteraction.Press(down.position)
                    scope.launch { interaction.emit(press) }
                    val job = scope.launch {
                        onRepeat()            // fire immediately
                        delay(350)            // hold threshold before repeating
                        while (isActive) { onRepeat(); delay(45) }
                    }
                    val up = waitForUpOrCancellation()
                    job.cancel()
                    scope.launch {
                        interaction.emit(if (up != null) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize().padding(horizontal = KEY_HGUTTER / 2, vertical = KEY_VGUTTER / 2)
                .clip(RoundedCornerShape(6.dp)).background(kb.mod),
            contentAlignment = Alignment.Center,
        ) { Text(label, fontFamily = KbFont, fontSize = if (icon) 24.sp else 16.sp, color = kb.modText, textAlign = TextAlign.Center) }
    }
}

@Composable
private fun RowScope.SpaceKey(modifier: Modifier, onTap: () -> Unit, onLongPress: (() -> Unit)? = null) {
    // Plain space bar. Long-press switches keyboards (the globe key is gone — system switcher + this).
    Key(modifier, onTap = onTap, onLongTap = onLongPress) { Spacer(Modifier.height(1.dp)) }
}

/** One key cell — a FULL-BLEED tap target (cell = key + gutter) with an inset rounded visual, so gutter
 * taps hit the nearest key. `onLongTap` (when non-null) opens alternates. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Key(
    modifier: Modifier,
    bg: Color = LocalKb.current.key,
    onTap: () -> Unit,
    onLongTap: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .height(LocalKeyHeight.current + KEY_VGUTTER)   // full-bleed cell (visual + gutter)
            // TODO(Phase 2): `combinedClickable` waits for a full tap; a key-down `pointerInput` hit-grid
            // with vertical bias + haptics is the next accuracy pass.
            .combinedClickable(onClick = onTap, onLongClick = onLongTap),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize()
                .padding(horizontal = KEY_HGUTTER / 2, vertical = KEY_VGUTTER / 2)   // inset visual
                .clip(RoundedCornerShape(6.dp))
                .background(bg),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

