package com.tharikey.engine

import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText

/**
 * The embeddable "star" convenience — the reason the :engine AAR exists for other apps: live
 * Latin → Thaana on an existing field, driven by *whatever* keyboard the user has (no ThariKey keyboard
 * needed, no widget, no shaper — Android renders the Thaana). For a Maldivian form that accepts romanized
 * input and stores clean Thaana.
 *
 *   myEditText.attachTransliteration("male-latin")
 *
 * Only meaningful for **text** schemes (Malé Latin etc.) — keys schemes need key events, which is what
 * the ThariKey *keyboard* is for.
 *
 * TODO(device-run): this whole-field re-transliterate is the simplest correct-ish approach; refine cursor
 * preservation + word-boundary/partial-word handling (don't re-transliterate committed words), and expose
 * a Compose `TextFieldState` variant. Kept deliberately small — a convenience, not a widget.
 */
fun EditText.attachTransliteration(schemeId: String): TextWatcher {
    val watcher = object : TextWatcher {
        private var guard = false
        override fun afterTextChanged(s: Editable?) {
            if (guard || s == null) return
            val thaana = TharikeyEngine.transliterate(schemeId, s.toString()) ?: return
            if (thaana == s.toString()) return
            guard = true
            val caret = selectionEnd
            setText(thaana)
            setSelection(minOf(caret, text.length))   // best-effort caret restore
            guard = false
        }
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    }
    addTextChangedListener(watcher)
    return watcher   // caller can removeTextChangedListener(...) to detach
}
