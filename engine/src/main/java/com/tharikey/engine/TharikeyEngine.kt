package com.tharikey.engine

/**
 * The per-key edit the engine wants applied — the Kotlin mirror of the Rust `Response` / C-ABI
 * `TkResponse`. Constructed by the native layer (`response_obj` in jni/src/lib.rs); the constructor
 * signature `(BJLjava/lang/String;)V` is contractual — keep it in sync with that native code.
 *
 *  action: 0 passthrough · 1 insert · 2 replace · 3 needsContext
 */
data class TkResponse(val action: Byte, val deleteUnits: Long, val text: String?) {
    val isPassthrough get() = action.toInt() == 0
    val isInsert get() = action.toInt() == 1
    val isReplace get() = action.toInt() == 2
    val needsContext get() = action.toInt() == 3
}

/**
 * Ergonomic Kotlin surface over the JNI bridge (`libtharikey_android.so`) — the Android analog of the
 * macOS `Tharikey.swift`. Drives `tharikey-core` directly (no C ABI). A session is an opaque native
 * handle; use it via `use { }` (AutoCloseable) so the native `Session` is freed deterministically, not
 * at GC time.
 *
 *   TharikeyEngine.create("phonetic")?.use { e ->
 *       val r = e.peek("b", "base")          // keys path
 *       ...
 *   }
 */
class TharikeyEngine private constructor(private var handle: Long) : AutoCloseable {

    /** keys path — phase 1: resolve a key without the document. action 3 → read prefix, call [resolve]. */
    fun peek(key: String, layer: String): TkResponse = nativePeek(handle, key, layer)

    /** keys path — phase 2: resolve against the Thaana before the caret (the `aa → ާ` double-tap). */
    fun resolve(key: String, layer: String, prefix: String): TkResponse =
        nativeResolve(handle, key, layer, prefix)

    /** stateful feed (wasm/CLI-style buffer) — for non-reach-back consumers. */
    fun feed(key: String, layer: String): TkResponse = nativeFeed(handle, key, layer)

    fun backspace(): TkResponse = nativeBackspace(handle)
    fun reset() = nativeReset(handle)
    fun output(): String = nativeOutput(handle)
    fun setOption(name: String, on: Boolean) = nativeSetOption(handle, name, on)

    override fun close() {
        if (handle != 0L) { nativeFree(handle); handle = 0L }
    }

    companion object {
        init { System.loadLibrary("tharikey_android") }

        /** Build a session for a scheme id; null on unknown scheme. */
        fun create(schemeId: String): TharikeyEngine? {
            val h = nativeNew(schemeId)
            return if (h != 0L) TharikeyEngine(h) else null
        }

        // --- stateless engine queries (no session) ---
        fun version(): String = nativeVersion()

        /** Latin → Thaana via a text scheme (the marked-composition preedit). null on unknown scheme. */
        fun transliterate(schemeId: String, text: String): String? = nativeTransliterate(schemeId, text)

        /** Thaana → Latin for a reversible text scheme. null if not reversible. */
        fun reverse(schemeId: String, text: String): String? = nativeReverse(schemeId, text)

        /** Register a host-supplied custom scheme (same TOML format as bundled; `base` may reference a
         * bundled scheme). Returns null on success, else an error message. Re-registration is idempotent
         * here: we unregister first so a re-run (app restart) always reflects the latest asset. */
        fun registerScheme(id: String, toml: String): String? {
            nativeUnregisterScheme(id)
            return nativeRegisterScheme(id, toml)
        }

        fun unregisterScheme(id: String) = nativeUnregisterScheme(id)

        /** The usable schemes (bundled + custom), as (id, name, kind). */
        fun schemes(): List<SchemeInfo> = (0 until nativeSchemeCount()).mapNotNull { i ->
            val id = nativeSchemeIdAt(i) ?: return@mapNotNull null
            SchemeInfo(id, nativeSchemeName(id) ?: id, nativeSchemeKind(id) ?: "keys")
        }

        /** The Thaana a key produces in a layer — for painting the on-screen key caps (data-driven view). */
        fun keyOutput(schemeId: String, layer: String, key: String): String =
            nativeKeyOutput(schemeId, layer, key) ?: ""

        /** `"keys"` or `"text"` for a scheme (defaults to `"keys"`) — lets the keyboard pick Thaana caps
         * vs a Latin QWERTY (a transliteration scheme types Latin, so it shows the Latin keys). */
        fun schemeKind(schemeId: String): String = nativeSchemeKind(schemeId) ?: "keys"

        /** The user-toggleable options for a scheme (its Options screen), in engine order. Empty for a
         * text scheme. Apply a chosen value on a live session via [TharikeyEngine.setOption]. */
        fun options(schemeId: String): List<OptionInfo> =
            (0 until nativeOptionCount(schemeId)).map { i ->
                OptionInfo(
                    name = nativeOptionNameAt(schemeId, i) ?: "",
                    label = nativeOptionLabelAt(schemeId, i) ?: "",
                    description = nativeOptionDescAt(schemeId, i) ?: "",
                    default = nativeOptionDefaultAt(schemeId, i),
                )
            }

        // --- native (Java_com_tharikey_engine_TharikeyEngine_*) ---
        @JvmStatic private external fun nativeNew(schemeId: String): Long
        @JvmStatic private external fun nativeFree(handle: Long)
        @JvmStatic private external fun nativeFeed(handle: Long, key: String, layer: String): TkResponse
        @JvmStatic private external fun nativePeek(handle: Long, key: String, layer: String): TkResponse
        @JvmStatic private external fun nativeResolve(handle: Long, key: String, layer: String, prefix: String): TkResponse
        @JvmStatic private external fun nativeBackspace(handle: Long): TkResponse
        @JvmStatic private external fun nativeReset(handle: Long)
        @JvmStatic private external fun nativeOutput(handle: Long): String
        @JvmStatic private external fun nativeSetOption(handle: Long, name: String, on: Boolean)
        @JvmStatic private external fun nativeVersion(): String
        @JvmStatic private external fun nativeRegisterScheme(schemeId: String, toml: String): String?
        @JvmStatic private external fun nativeUnregisterScheme(schemeId: String)
        @JvmStatic private external fun nativeTransliterate(schemeId: String, text: String): String?
        @JvmStatic private external fun nativeReverse(schemeId: String, text: String): String?
        @JvmStatic private external fun nativeSchemeCount(): Int
        @JvmStatic private external fun nativeSchemeIdAt(index: Int): String?
        @JvmStatic private external fun nativeSchemeName(schemeId: String): String?
        @JvmStatic private external fun nativeSchemeKind(schemeId: String): String?
        @JvmStatic private external fun nativeKeyOutput(schemeId: String, layer: String, key: String): String?
        @JvmStatic private external fun nativeOptionCount(schemeId: String): Int
        @JvmStatic private external fun nativeOptionNameAt(schemeId: String, index: Int): String?
        @JvmStatic private external fun nativeOptionLabelAt(schemeId: String, index: Int): String?
        @JvmStatic private external fun nativeOptionDescAt(schemeId: String, index: Int): String?
        @JvmStatic private external fun nativeOptionDefaultAt(schemeId: String, index: Int): Boolean
    }
}

/** One user-toggleable keyboard option (the engine's `OptionInfo`) — a switch on the Options screen. */
data class OptionInfo(val name: String, val label: String, val description: String, val default: Boolean)

/** One usable scheme, for the app's keyboard list. */
data class SchemeInfo(val id: String, val name: String, val kind: String)
