package com.tharikey.ime

import com.tharikey.engine.TkResponse

/**
 * The composition loop — the keys=direct / text=marked logic — decoupled from *where the text goes*
 * (`ThaanaTextSink`) and from the concrete engine (`ComposerEngine`). This is the reusable, **host-testable**
 * core (JVM unit tests use fakes for both, no device / no native lib). The IME wires an InputConnection sink
 * + a real-engine adapter around it.
 *
 *   keys: peek → passthrough / insert / (needsContext → read prefix → resolve → replace)
 *   text: a Latin buffer, re-transliterated per key into a marked preedit, committed on a word boundary.
 */
class ThaanaComposer(
    private val engine: ComposerEngine,
    private val reachbackScalars: Int = 8,   // Thaana scalars read before the caret (matches macOS maxUnits=8)
) {
    private val buffer = StringBuilder()   // text path: the uncommitted Latin preedit

    fun onKey(sink: ThaanaTextSink, ch: Char, shift: Boolean = false, opt: Boolean = false) {
        if (engine.isKeys) handleKeys(sink, ch, layerOf(shift, opt)) else handleText(sink, ch)
    }

    /** Returns true if the composer handled it (edited its buffer); false → let the app's Backspace act. */
    fun onBackspace(sink: ThaanaTextSink): Boolean {
        if (!engine.isKeys && buffer.isNotEmpty()) {
            buffer.deleteCharAt(buffer.length - 1)
            sink.setComposing(if (buffer.isEmpty()) "" else engine.transliterate(buffer.toString()))
            return true
        }
        return false
    }

    /** Finalize any in-flight preedit (focus loss / scheme switch). */
    fun commitPreedit(sink: ThaanaTextSink) {
        if (buffer.isEmpty()) return
        sink.finishComposing()
        buffer.setLength(0)
    }

    fun hasPreedit(): Boolean = buffer.isNotEmpty()

    // --- keys path (direct keyboard + reach-back) ---
    private fun handleKeys(sink: ThaanaTextSink, ch: Char, layer: String) {
        val key = ch.lowercaseChar().toString()
        val r = engine.peek(key, layer)
        when {
            r.isPassthrough -> sink.commit(ch.toString())   // not ours → literal
            r.isInsert -> sink.commit(r.text ?: "")
            r.needsContext -> {
                val prefix = sink.textBeforeCursor(reachbackScalars) ?: ""   // best-effort; "" = degrade
                val rr = engine.resolve(key, layer, prefix)
                when {
                    rr.isReplace -> sink.replaceBefore(rr.deleteUnits.toInt(), rr.text ?: "")
                    rr.isInsert -> sink.commit(rr.text ?: "")
                }
            }
        }
    }

    // --- text path (marked composition) ---
    private fun handleText(sink: ThaanaTextSink, ch: Char) {
        if (ch == ' ' || ch == '\n' || ch == '\t') { commitPreedit(sink); sink.commit(ch.toString()); return }
        if (ch.isLetter() || ch == '\'') {
            buffer.append(ch.lowercaseChar())
            sink.setComposing(engine.transliterate(buffer.toString()))
            return
        }
        commitPreedit(sink); sink.commit(ch.toString())   // punctuation/digit: commit word, pass through
    }

    private fun layerOf(shift: Boolean, opt: Boolean) = when {
        shift && opt -> "shift_opt"
        shift -> "shift"
        opt -> "opt"
        else -> "base"
    }
}

/** Where composed text goes. `InputConnection` in the IME; a fake in tests; a field for embedders. */
interface ThaanaTextSink {
    fun commit(text: String)                          // insert at the caret
    fun replaceBefore(codepoints: Int, text: String)  // delete N scalars before caret, then insert
    fun textBeforeCursor(n: Int): String?             // reach-back read (null = unavailable → degrade)
    fun setComposing(text: String)                    // marked/underlined preedit
    fun finishComposing()                             // finalize the preedit
}

/** The engine ops the composer needs — abstracted so the composer is testable without the native lib. */
interface ComposerEngine {
    val isKeys: Boolean
    fun peek(key: String, layer: String): TkResponse
    fun resolve(key: String, layer: String, prefix: String): TkResponse
    fun transliterate(latin: String): String   // scheme-bound (the composer's active scheme)
}
