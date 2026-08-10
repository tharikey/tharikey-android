---
title: "IME engineering"
---

The Android input-method layer — the `InputMethodService`, the Compose soft keyboard (which the IME
draws itself), and the `InputConnection` mapping. Target API 33+; OEM/app-specific behavior is flagged
*verify on-device*.

## `InputMethodService` lifecycle

- **`onCreate`** — register the app's scheme assets (e.g. `phonetic-mobile` from `assets/schemes/`), then
  configure the active scheme from `Prefs`. Also register a `SharedPreferences` listener so a
  scheme/option change in the settings app applies live.
- **`onCreateInputView`** — build and return the keyboard `View`. Re-runs after config changes (rotation,
  theme), so keep construction cheap and state in the service.
- **`onStartInput(info, restarting)`** — an editor gained focus. Read `EditorInfo` (multiline vs single,
  the IME action for the Enter key, raw-key fields for a commit-only fallback), reset composing state.
- **`onStartInputView`** — the view is now shown for this editor.
- **`onEvaluateInputViewShown`** — return **true** so the soft keyboard shows even when a hardware
  keyboard is attached (needed on newer emulators/devices; otherwise the keyboard refuses to appear).
- **`onEvaluateFullscreenMode`** — **false**; never take over the whole screen in landscape.
- **`onFinishInput`** — editor lost focus; finish composing, release per-editor state.

## The keyboard view (Jetpack Compose)

The platform `KeyboardView` is deprecated with no drop-in replacement — the keyboard view is ours to
build. `onCreateInputView` returns a `ComposeView`. An `InputMethodService` is **not** a `LifecycleOwner`
/ `SavedStateRegistryOwner` / `ViewModelStoreOwner`, so those are set via `ViewTree*Owner` on the
`ComposeView` (with an own `Recomposer`) before `setContent`, or Compose crashes — the standard
IMS-Compose setup.

- **Data-driven key caps.** Each key's label is the Thaana the active scheme produces for that key, read
  from the engine via `TharikeyEngine.keyOutput(scheme, layer, key)` — not hardcoded. Caps are memoised
  per `(scheme, layer, key)` so a cold show reads each cap once. A new TOML scheme repaints for free.
- **App-side layout (`KeyLayout`).** The *arrangement* — which keys, in which rows, at what widths — is
  app-side, not from the engine: rows of weighted `Slot`s (`Chr` engine-resolved key, `Lit` fixed
  literal, `Sp` special like shift/space/enter, `Gap` indent). This is what lets each scheme relocate
  punctuation to friendlier positions, widen a row, or add a fourth row — e.g. `TYPEWRITER_LAYOUT` moves
  the six punctuation-key letters to their physical spots; `DIVES_LAYOUT` mirrors the dense InScript
  keymap across four rows. The engine stays a pure resolver; the TOML never encodes UI.
- **Geometry (Gboard-matched).** 47dp key fill + 12dp vertical / 5dp horizontal gutter = 59dp row pitch;
  the inter-key gap lives *inside* each key cell (so columns line up across rows of different key counts);
  bottom reserve = nav-bar inset + a fixed cushion. Hit cells are **full-bleed** (cell = visual key +
  gutter) so gutter taps still register.
- **Interaction.** `combinedClickable` — commit on finger-**up**, long-press opens the alternates (an
  inline strip in the top row, not a popup window); backspace repeats via a `pointerInput` timer.
- **Theme.** Brand palette, light/dark aware — blue is the working UI accent elsewhere; on the keyboard,
  control keys carry a subtle coral tint and the *active* shift a deeper coral. A candidates strip is
  reserved (stubbed) above the keys for future suggestions.

## Composition → `InputConnection`

`InputConnection` (from `getCurrentInputConnection()`, always null-checked) is the channel into the
editor. The engine's keys-vs-text split maps directly:

| Operation | `InputConnection` call |
|---|---|
| Direct insert (keys path) | `commitText(text, 1)` |
| Live marked/underlined preedit (text path) | `setComposingText(text, 1)` |
| Commit the preedit | `finishComposingText()` (or `commitText`) |
| Reach-back read (the `aa → ާ` double-tap) | `getTextBeforeCursor(8, 0)` |
| Reach-back replace | `deleteSurroundingTextInCodePoints(n, 0)` + `commitText(text, 1)` |
| Backspace | edit the composing buffer, else `deleteSurroundingTextInCodePoints(1, 0)` |
| Enter | editor action (`performEditorAction`) if the field asks for one, else `\n` / key event |

**keys schemes** — direct keyboard: `peek` the key; `passthrough` lets it through, `insert` commits,
`needsContext` triggers a reach-back read → `resolve`. **text schemes** (Malé Latin) — marked
composition: a Latin buffer, re-transliterated per key into `setComposingText`, committed on a word
boundary.

**Reliability (verify on-device):** `getTextBeforeCursor` is **best-effort** — it returns null on an
inactive connection, may return *fewer* chars than requested, and is flaky in some WebView / terminal /
game fields. So the reach-back read is a *reconcile*, not the source of truth — trust the IME's own
buffer and use the read to correct it. Have a **commit-only fallback** for fields that don't honor
composing text (check `EditorInfo.inputType` at `onStartInput`).

## Manifest + subtypes

The `<service>` declares `BIND_INPUT_METHOD` + the `android.view.InputMethod` intent-filter + a
`android.view.im` meta-data pointing at `res/xml/method.xml`. `method.xml` declares the Dhivehi subtype
(`android:languageTag="dv"`, `imeSubtypeMode="keyboard"`, scheme in `imeSubtypeExtraValue`). The **active
scheme** itself is driven by `Prefs` from the settings app's picker (applied live via the
`SharedPreferences` listener), not by cycling subtypes — there is no in-keyboard globe key. Long-pressing
the space bar opens the system keyboard switcher (`showInputMethodPicker()`) to change *keyboard apps*.

## Enable flow

Third-party IMEs are off by default and require two explicit steps: **enable** (Settings → System →
Languages & input → On-screen keyboard → Manage keyboards → toggle on — which shows Android's mandatory
"this keyboard can see everything you type" warning), then **select** (the keyboard switcher, or
`InputMethodManager.showInputMethodPicker()`). The setup screen pre-explains the warning and deep-links
both steps (`Settings.ACTION_INPUT_METHOD_SETTINGS`). OEM settings paths vary — *verify on-device*.
