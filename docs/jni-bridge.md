---
title: "The JNI bridge"
---

How the Kotlin app reaches the Rust engine, and how the native library is built. The bridge is a thin
`jni`-crate crate (`jni/`) that depends on `tharikey-core` **directly** — both are Rust, so the JVM is the
*only* FFI boundary. No intermediate C ABI and no manual string-free contract; strings handed back are
JVM-owned.

## The bridge (`jni/src/lib.rs`)

The engine's `Response` shape is mirrored as a Kotlin `TkResponse(action, deleteUnits, text)`. The native
functions are named `Java_com_tharikey_engine_TharikeyEngine_<method>` and cover the full surface: session
lifecycle (`nativeNew`/`nativeFree`), the per-key path (`nativeFeed`/`nativePeek`/`nativeResolve`/
`nativeBackspace`), one-shot text (`nativeTransliterate`/`nativeReverse`), `nativeKeyOutput` (the key
caps), scheme listing + metadata (`nativeSchemeKind`/`nativeSchemeName`/`nativeOptionCount`), and runtime
scheme registration (`nativeRegisterScheme`/`nativeUnregisterScheme`, used to load app-bundled schemes
like `phonetic-mobile` at startup).

Idioms:

- **Opaque handle.** A `Session` is boxed and handed to the JVM as a `jlong` (`Box::into_raw` on create,
  `Box::from_raw` on free). Kotlin holds it in an `AutoCloseable` and frees it in `close()`/`use {}` — not
  at GC time (JVM finalize is unreliable for native frees).
- **JVM-owned strings.** `env.new_string(s)` returns a `java.lang.String` the JVM garbage-collects; we
  never free it. Inbound, `env.get_string` copies the (Modified-UTF-8) arg into an owned Rust `String`.
- **Panic firewall.** Per-key entry points run in-process inside the IME; a `catch_unwind` degrades a
  panic to passthrough so a panic never unwinds into the JVM.
- **Cached reads.** Hot read paths (`nativeKeyOutput`, scheme kind/name, option enumeration) resolve the
  scheme through the engine's `load_arc` cache, so a cold keyboard show doesn't re-parse scheme TOML.

`TharikeyEngine.kt` (in `:engine`) wraps all of this ergonomically for Kotlin callers.

## Building the `.so` (from macOS or Linux)

The NDK ships a host toolchain, so the Android libraries cross-compile off a Mac. `cargo-ndk` owns all the
linker/sysroot config:

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
cargo install cargo-ndk
# NDK via Android Studio → SDK Tools → "NDK (Side by side)" (r28+ for 16 KB page-size compliance)
scripts/build-jni.sh          # cargo ndk … -o engine/src/main/jniLibs build --release
```

The script selects the newest **stable** NDK (skipping any `-rc`/`-beta`) and writes into the `:engine`
module's `jniLibs`.

### Triple → ABI map

| Rust triple | jniLibs dir | Notes |
|---|---|---|
| `aarch64-linux-android` | `arm64-v8a` | 64-bit ARM — essentially all real devices |
| `x86_64-linux-android` | `x86_64` | 64-bit emulator |
| `armv7-linux-androideabi` | `armeabi-v7a` | 32-bit ARM (older devices) |
| `i686-linux-android` | `x86` | 32-bit emulator (rarely needed) |

`arm64-v8a` + `x86_64` cover real 64-bit devices + the emulator (enough for the dev loop); add the 32-bit
pair for a wider release. The `.so` must be **16 KB page-aligned** for apps targeting Android 15+ (NDK
r28+ aligns by default). Files land at `engine/src/main/jniLibs/<abi>/libtharikey_android.so`;
`System.loadLibrary("tharikey_android")` picks the right one per device.

## Gradle integration

For a lean setup, `scripts/build-jni.sh` produces the `.so`s and Gradle auto-packages anything under
`jniLibs/` — no plugin needed. Graduate to a Gradle `Exec` task calling `cargo-ndk` (one `./gradlew`
builds Rust + APK) or the `rust-android-gradle` plugin when the project stabilizes. Pin the `jni` crate
version (JNI signatures shift across releases) and match the Gradle `ndkVersion` to the NDK used for the
`.so`.
