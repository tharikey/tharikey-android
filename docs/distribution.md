---
title: "Distribution & the embeddable library"
---

Google Play, the Dhivehi/Thaana platform specifics, and the second product shipped from the same engine —
an embeddable library. *Verify on-device* where noted.

## Google Play — the clean path

**Play accepts keyboards cleanly.** An IME is just an app declaring an `InputMethodService`; the
sensitive capability is the system-held `BIND_INPUT_METHOD` signature permission, which the **user** grants
by enabling the keyboard — not a runtime dangerous permission and no special submission gate.

The real requirements are policy, not technical:

- **Data-safety form + privacy policy (mandatory).** Scrutinized for a keyboard, because an IME sees
  everything typed. ThariKey's engine is **offline and lexicon-free** — declare **no `INTERNET` permission**
  and the Data-safety story is **"no data collected,"** the smoothest review path. Never log or transmit
  keystrokes beyond what a feature genuinely needs.
- **Play App Signing** — upload an AAB signed with your upload key; Google holds the app signing key.

Expect closer manual attention to the Data-safety declaration precisely because keyboards are high-trust,
but there's no keyboard-specific technical block.

## Dhivehi / Thaana specifics

- **Committed text — no font bundling needed.** AOSP ships **Noto Sans Thaana** (`und-Thaa` fallback), so
  Thaana committed into a normal text field renders correctly on stock builds via the bidi algorithm —
  logical order in, correct visual RTL out, even in an LTR-default field. Don't pre-reorder. (Spot-check
  trimmed OEM ROMs — *verify on-device*.)
- **Our keyboard's key caps — bundle a face.** For the keyboard view's own caps we bundle a Thaana font so
  they look consistent regardless of device (a font, not a shaper). The bundled keyboard font is in
  progress (Latin/Thaana glyphs + Material-style symbols + the rufiyaa sign).
- **Dives Akuru needs its own font.** Dives Akuru is Unicode SMP (U+11900+) and renders only with a Dives
  Akuru face (e.g. Noto Serif Dives Akuru), which neither AOSP nor the emulator ships — so the Dives
  keyboard shows tofu until that font is bundled. Tracked with the keyboard-font work.
- **Locale.** `dv` / `dv-MV` (Divehi, Maldives) is valid BCP-47; use `android:languageTag="dv"` on the
  subtype. Whether `dv` appears as a full *system* display language depends on the device build, but that's
  not a prerequisite for the keyboard to work.

## The embeddable library (`:engine` AAR)

A second product ships from the same engine: an **AAR published to Maven** other apps depend on for Thaana
input in their **own** fields — without installing the system keyboard.

- **The star convenience:** `EditText.attachTransliteration("male-latin")` — live Latin→Thaana on an
  existing field, driven by whatever keyboard the user already has, Android renders. For a Maldivian form
  that accepts romanized input and stores clean Thaana. No on-screen keyboard, no widget, no shaper.
- **What's in it:** `TharikeyEngine` + `TkResponse` + the convenience helpers + the JNI `.so`. **Not** the
  visual keyboard — that stays in the IME app (it's the brand-defining work, and not a support surface we
  hand out). Embedders that want on-screen Thaana input should recommend the ThariKey keyboard.

There is deliberately **no `ThaanaEditText` widget**: a widget's only advantage over "your `EditText` + the
engine" is rendering, and owning rendering means taking on a text shaper (HarfBuzz) for marginal gain over
what AOSP already renders. Convenience methods, not a widget.

## Updates

The management app can check for updates via a version manifest, or simply rely on the Play update channel.
