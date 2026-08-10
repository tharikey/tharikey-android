---
title: "Android architecture"
---

A **soft-keyboard input method** over a shared Rust engine. The defining trait of an Android IME is that
it **draws its own on-screen keyboard** — the keyboard IS the product, and the visual keyboard is ours.

## The pieces

| | Android |
|---|---|
| Input method | **`InputMethodService`** |
| UI | **its own Compose soft-keyboard view** — the product |
| Language | **Kotlin** (app) + **Rust** (JNI bridge) |
| Engine reach | **`tharikey-core` direct, via JNI** |

Two Gradle modules ship from one engine:

- **`:ime`** — the `InputMethodService`, the Compose soft keyboard, and the setup/settings app.
- **`:engine`** — the embeddable AAR: the `TharikeyEngine` Kotlin wrapper + convenience helpers + the
  JNI `.so` under `jniLibs/`. No visual keyboard.

## Engine consumption — one FFI boundary, at the JVM

The app is Kotlin, so it *must* cross the FFI. But it crosses **once**: a thin Rust `jni`-crate bridge
(`jni/`) calls `tharikey-core` directly and returns JVM objects.

```
Kotlin (:ime / :engine)  ──JNI──▶  jni/ (Rust, libtharikey_android.so)  ──depends on──▶  tharikey-core
```

- **No intermediate C ABI, no manual free contract.** Strings the bridge returns come from
  `env.new_string(...)` — JVM-owned, GC'd, never freed by us. Both sides are ours, so a second boundary
  plus a free contract would buy nothing.
- **Opaque handle + panic firewall.** Kotlin holds the `Session` as an opaque `jlong` (`Box::into_raw`
  on create, `Box::from_raw` on `close()`), driven by `AutoCloseable`/`use {}` — not JVM finalize. Each
  per-key entry point runs a `catch_unwind` that degrades a panic to passthrough — a panic must never
  unwind into the JVM inside an IME process.

## Composition model — engine split → InputConnection

The engine's keys-vs-text split maps onto `InputConnection`:

### keys schemes (phonetic-mobile, typewriter, dives-akuru) → direct keyboard + reach-back
1. On key-down, map to `(key, layer)` and call `engine.peek(key, layer)`.
2. `passthrough` → let the key through. `insert(text)` → `ic.commitText(text, 1)`.
3. `needs_context` → `ic.getTextBeforeCursor(8, 0)` (the reach-back read), then
   `engine.resolve(key, layer, prefix)`. On `replace(delete_units, text)` →
   `ic.deleteSurroundingTextInCodePoints(delete_units, 0)` + `ic.commitText(text, 1)`.

`getTextBeforeCursor` is **best-effort** — null on inactive connections, length-capped, flaky in some
WebView/terminal/game fields. So the reach-back read is a *reconcile*, not the source of truth: **trust
the IME's own buffer**, use the host read to correct it (the direct / reconcile model).

### text schemes (Malé Latin) → marked composition
1. `ic.setComposingText(thaana, 1)` per key (the editor underlines it) — `thaana` = `nativeTransliterate`
   of the growing Latin buffer.
2. Word boundary / punctuation → `ic.finishComposingText()` (or `commitText`), let the boundary through.
3. Fallback: if a field doesn't honor composing text (some terminals/games — check `EditorInfo.inputType`
   at `onStartInput`), commit-only.

## Key layout — app-side arrangement over an engine resolver

The engine is a pure **resolver**: given `(scheme, layer, key)` it returns the Thaana that key produces.
It says nothing about *arrangement*. The arrangement — which keys appear, in which rows, at what widths —
is an app-side `KeyLayout` (rows of weighted slots) in the keyboard view. This keeps the engine's TOML
schemes clean (a keymap, not a UI) while letting the mobile keyboard relocate punctuation to friendlier
spots, widen rows, or add a fourth row when a script needs it (e.g. Dives Akuru's dense InScript set).
See [ime-engineering.md](ime-engineering.md).

## Shared config (app ↔ IME)

The IME *is* part of the app's process here (the `InputMethodService` lives in the same app), so there's
no cross-process config problem: the settings UI and the service share **`SharedPreferences`**, and the
service listens for changes to apply scheme/option switches live.

## Repo layout

```
jni/     src/lib.rs                     # the Rust JNI bridge (cdylib → libtharikey_android.so)
engine/  src/main/…                     # the :engine AAR — TharikeyEngine wrapper + jniLibs/<abi>/*.so
ime/     src/main/…                     # InputMethodService + Compose keyboard + setup/settings + method.xml
scripts/ build-jni.sh                   # cargo-ndk → engine/src/main/jniLibs/<abi>/
```

See [ime-engineering.md](ime-engineering.md) for the service + keyboard-view detail,
[jni-bridge.md](jni-bridge.md) for the toolchain, [distribution.md](distribution.md) for Play + Dhivehi.
