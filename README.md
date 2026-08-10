# ThariKey for Android

A Thaana/Dhivehi **soft-keyboard input method** (`InputMethodService`) that draws its own on-screen
keyboard, plus an **embeddable engine library** (`:engine` AAR) other apps can use for Thaana input in
their own fields. Both sit on a shared Rust engine (`tharikey-core`) reached over a thin JNI bridge.

Mobile is where Dhivehi typing actually happens, so the keyboard is the product: we draw the visual
keyboard, and its key caps are read from the active scheme via the engine — data-driven end to end.

> **Status: working.** Builds with Gradle and runs on device/emulator (API 33–36). The Compose soft
> keyboard, the setup/settings app, the JNI bridge, and the shipping layouts (phonetic-mobile,
> typewriter, dives-akuru, male-latin) are all in place. `InputConnection` / OEM-specific behavior is
> flagged *verify on-device* where it varies by app or device.

## Layout

```
jni/       # the Rust JNI bridge — a cdylib (libtharikey_android.so), depends on tharikey-core DIRECTLY
engine/    # the embeddable :engine AAR — TharikeyEngine (Kotlin wrapper) + the JNI .so under jniLibs/
ime/       # the IME app — InputMethodService + the Compose soft keyboard + the setup/settings screen
docs/      # architecture + IME engineering + JNI bridge + distribution
scripts/   # build-jni.sh (cargo-ndk cross-build → engine/src/main/jniLibs)
```

Two products from one engine: the **IME app** (`:ime`) and the **embeddable library** (`:engine`). The
visual keyboard lives in the app; the library ships only the engine + convenience helpers.

## Engine consumption — one FFI boundary, at the JVM

The app is Kotlin, so it must cross the FFI — but the bridge crosses it **once, at the JVM**, calling
`tharikey-core` directly via the `jni` crate (`jni/`). No intermediate C ABI and no manual string-free
contract: strings the bridge returns are `env.new_string(...)` — JVM-owned and garbage-collected. See
[docs/architecture.md](docs/architecture.md).

## The composition model — engine split → InputConnection

The engine's keys-vs-text split maps cleanly onto `InputConnection`:

- **keys** (direct keyboard — phonetic-mobile, typewriter, dives-akuru): `commitText` to insert;
  reach-back `aa→ާ` = `getTextBeforeCursor` (read) → `deleteSurroundingTextInCodePoints` + `commitText`
  (replace). Best-effort — fall back to the IME's own buffer when a field doesn't cooperate (terminals,
  some WebViews).
- **text** (Malé Latin): `setComposingText` (underlined preedit) → `finishComposingText`/`commitText` on
  a word boundary.

## Build

The **JNI `.so`** cross-builds from macOS (the NDK ships a darwin host toolchain):

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
cargo install cargo-ndk
# NDK via Android Studio → SDK Tools → "NDK (Side by side)" (r28+; installs under $ANDROID_HOME/ndk/)
scripts/build-jni.sh        # → engine/src/main/jniLibs/<abi>/libtharikey_android.so
```

The **app** builds with Gradle: `./gradlew :ime:assembleDebug`. Both the SDK/Gradle and the NDK
cross-toolchain run on macOS, so the whole project builds here.

## Distribution

**Play accepts keyboards cleanly** — an IME is just an app declaring an `InputMethodService`; the
sensitive capability is a system-held signature permission the *user* grants by enabling the keyboard.
The only real gates are an accurate Data-safety form + privacy policy and staying **offline /
minimal-permission** (no `INTERNET` → "no data collected"). See [docs/distribution.md](docs/distribution.md).

## License

MIT.
