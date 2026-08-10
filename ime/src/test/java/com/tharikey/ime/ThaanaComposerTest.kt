package com.tharikey.ime

import com.tharikey.engine.TkResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Host-testable proof of the composition control flow — runs on the JVM (no device, no native lib), using
 * fakes for both the engine and the text sink. Verifies that keys=direct / text=marked routing calls the
 * sink correctly; the engine's own transliteration is tested in Rust.
 */
class ThaanaComposerTest {

    private fun resp(action: Int, del: Long = 0L, text: String? = null) = TkResponse(action.toByte(), del, text)

    /** Records every sink call, and can serve a canned reach-back prefix. */
    private class FakeSink(var before: String = "") : ThaanaTextSink {
        val ops = mutableListOf<String>()
        override fun commit(text: String) { ops += "commit:$text" }
        override fun replaceBefore(codepoints: Int, text: String) { ops += "replace:$codepoints:$text" }
        override fun textBeforeCursor(n: Int): String = before
        override fun setComposing(text: String) { ops += "compose:$text" }
        override fun finishComposing() { ops += "finish" }
    }

    /** keys engine: b → insert ބ; a → needsContext, then resolve → replace(1, ާ); anything else → passthrough. */
    private inner class FakeKeys : ComposerEngine {
        override val isKeys = true
        override fun peek(key: String, layer: String) = when (key) {
            "b" -> resp(1, text = "ބ")   // insert
            "a" -> resp(3)               // needsContext
            else -> resp(0)              // passthrough
        }
        override fun resolve(key: String, layer: String, prefix: String) =
            if (key == "a" && prefix.isNotEmpty()) resp(2, 1, "ާ") else resp(1, text = "ަ")
        override fun transliterate(latin: String) = latin
    }

    /** text engine: a tiny transliteration table for the buffer. */
    private inner class FakeText : ComposerEngine {
        override val isKeys = false
        override fun peek(key: String, layer: String) = resp(0)
        override fun resolve(key: String, layer: String, prefix: String) = resp(0)
        override fun transliterate(latin: String) = when (latin) {
            "b" -> "ބ"; "ba" -> "ބަ"; "bas" -> "ބަސް"; else -> latin
        }
    }

    @Test fun keys_directInsert() {
        val sink = FakeSink()
        ThaanaComposer(FakeKeys()).onKey(sink, 'b')
        assertEquals(listOf("commit:ބ"), sink.ops)
    }

    @Test fun keys_passthroughEmitsLiteral() {
        val sink = FakeSink()
        ThaanaComposer(FakeKeys()).onKey(sink, '1')
        assertEquals(listOf("commit:1"), sink.ops)
    }

    @Test fun keys_reachBackReplacesTrailing() {
        val sink = FakeSink(before = "ަ")   // a fili sits before the caret
        ThaanaComposer(FakeKeys()).onKey(sink, 'a')
        assertEquals(listOf("replace:1:ާ"), sink.ops)   // the aa → ާ double-tap
    }

    @Test fun text_composeThenCommitOnBoundary() {
        val sink = FakeSink()
        val c = ThaanaComposer(FakeText())
        c.onKey(sink, 'b'); c.onKey(sink, 'a'); c.onKey(sink, 's')
        c.onKey(sink, ' ')   // word boundary → finish the preedit, pass the space through
        assertEquals(listOf("compose:ބ", "compose:ބަ", "compose:ބަސް", "finish", "commit: "), sink.ops)
        assertFalse(c.hasPreedit())
    }

    @Test fun text_backspaceEditsBufferThenReleases() {
        val sink = FakeSink()
        val c = ThaanaComposer(FakeText())
        c.onKey(sink, 'b'); c.onKey(sink, 'a')
        assertTrue(c.onBackspace(sink))                  // "ba" → "b"
        assertEquals("compose:ބ", sink.ops.last())
        assertTrue(c.onBackspace(sink))                  // "b" → "" (empty preedit)
        assertFalse(c.onBackspace(sink))                 // nothing composing → the app handles Backspace
    }
}
