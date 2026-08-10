---
title: "ThariKey for Android"
---

A Thaana/Dhivehi **soft-keyboard input method** (`InputMethodService`) plus an **embeddable engine
library**, both over a shared Rust engine. Mobile is where Dhivehi typing actually happens, so the
keyboard is the product: we draw the visual keyboard and read its key caps from the active scheme.

> **Working.** Builds and runs on device/emulator (API 33–36). `InputConnection` / OEM-specific
> behavior is flagged *verify on-device* where it varies by app or device.

## Read next

- **[architecture.md](architecture.md)** — the product shape (the keyboard *is* the product), how the
  app consumes the engine (JNI, direct-to-core), the two-layer split (the IME app + an embeddable
  `:engine` AAR), and the keys=direct / text=marked composition model.
- **[ime-engineering.md](ime-engineering.md)** — the `InputMethodService`, the Compose soft-keyboard
  view (data-driven caps + app-side key layout), and the `InputConnection` mapping (commit / compose /
  reach-back), plus the manifest + Dhivehi subtypes and the enable flow.
- **[jni-bridge.md](jni-bridge.md)** — the Rust JNI bridge to the engine, cross-compiling the `.so` with
  `cargo-ndk`, the ABI layout, and Gradle integration.
- **[distribution.md](distribution.md)** — Google Play for a keyboard (the clean path), the Dhivehi
  locale / Thaana font / RTL story, and the embeddable AAR.

## The one-paragraph summary

The Rust engine is reused wholesale — a thin `jni`-crate bridge depends on `tharikey-core` **directly**
(the JVM is the only FFI boundary), packaged as `libtharikey_android.so`. The input method is an
`InputMethodService` that draws its **own Compose soft keyboard**; each scheme's key caps are read from
the engine (`keyOutput`), while the *arrangement* of keys (which keys, which rows) is an app-side
`KeyLayout` — data-driven, no hardcoded caps. Composition maps onto `InputConnection`: `commitText` for
direct keys, `setComposingText`/`finishComposingText` for marked text, `getTextBeforeCursor` +
`deleteSurroundingTextInCodePoints` for the reach-back double-tap. Distribution is **clean**: Google Play
accepts keyboards, and the engine is offline and lexicon-free, so the Data-safety story is "no data
collected." A second product ships from the same engine — an **embeddable `:engine` AAR** (Maven) other
apps use for Thaana input in their own fields (`EditText.attachTransliteration("male-latin")`), with the
visual keyboard staying ours.
