package com.tharikey.data

import android.content.Context
import android.util.Log
import com.tharikey.engine.TharikeyEngine

/**
 * Registers the app's bundled scheme assets (the `.toml` files under `assets/schemes`) into the runtime custom
 * scheme registry — the Android analog of macOS's `rehydrateEngine()`. These are Android-only schemes
 * (e.g. the touch-tuned `phonetic-mobile`) that aren't compiled into the engine, so they don't ship to
 * the desktop/wasm bindings.
 *
 * Registration MUST run synchronously before the IME serves input and before the settings app lists
 * schemes (the registry is process-global + ephemeral; a scheme referenced by `Prefs` must exist first).
 * [TharikeyEngine.registerScheme] is idempotent (unregister-then-register), so calling this on every
 * entry-point launch is safe and always reflects the latest asset.
 */
object SchemeAssets {
    private const val DIR = "schemes"
    @Volatile private var done = false

    fun register(context: Context) {
        // Cheap re-entry guard for a single process; the underlying register is idempotent anyway.
        if (done) return
        val am = context.assets
        val files = runCatching { am.list(DIR)?.filter { it.endsWith(".toml") } ?: emptyList() }
            .getOrDefault(emptyList())
        for (f in files) {
            val id = f.removeSuffix(".toml")
            val toml = runCatching { am.open("$DIR/$f").bufferedReader().use { it.readText() } }.getOrNull()
            if (toml == null) { Log.w("ThariKey", "scheme asset unreadable: $f"); continue }
            val err = TharikeyEngine.registerScheme(id, toml)
            if (err != null) Log.w("ThariKey", "register scheme '$id' failed: $err")
        }
        done = true
    }
}
