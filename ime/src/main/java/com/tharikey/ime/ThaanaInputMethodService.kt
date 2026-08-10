package com.tharikey.ime

import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.content.Context
import android.os.Build
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowManager
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodSubtype
import com.tharikey.data.SchemeAssets
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.tharikey.data.Prefs
import com.tharikey.engine.TharikeyEngine
import com.tharikey.engine.TkResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Breathing-room gap (dp) between the last key row and the system nav/IME-control strip — a design token
 * (consistent across APIs), added ON TOP of the API navigation-bar inset. Tune here if it sits too low/high. */
private const val KEY_BOTTOM_PAD_DP = 30f

/**
 * The Thaana input method — the Android analog of macOS `InputController.swift`. It owns the platform
 * glue (lifecycle, the Compose keyboard view, `InputConnection`); the composition logic lives in
 * [ThaanaComposer] (host-testable, engine- and sink-agnostic). This service supplies:
 *   • a [ComposerEngine] adapter over the real [TharikeyEngine] (session for keys, static transliterate for text),
 *   • an [InputConnection]-backed [ThaanaTextSink].
 */
class ThaanaInputMethodService : InputMethodService() {

    private var session: TharikeyEngine? = null   // keys path: the live engine session (null for text)
    private var composer: ThaanaComposer? = null
    // Compose state so switching the active keyboard repaints the caps live; read from Prefs (the store the
    // settings app writes) — no longer hardcoded.
    private val schemeIdState = mutableStateOf(Prefs.DEFAULT_SCHEME)
    private val schemeId: String get() = schemeIdState.value
    // Context-aware Enter glyph — Gboard swaps the return key's icon by the editor's IME action. Compose
    // state so the key repaints when focus moves to a field with a different action (search/send/go/done).
    private val enterIconState = mutableStateOf(KbIcons.Return)
    private val viewOwner = ImeLifecycleOwner()   // lets the ComposeView live inside this Service
    private var recomposer: Recomposer? = null    // our own, so Compose doesn't hunt the IMS window root

    // The settings app and this service share one in-process SharedPreferences, so a change there fires
    // this immediately — the keyboard picks up a new layout / option toggle live, without needing a fresh
    // input session (previously you had to switch keyboards away and back). Strong ref: the store keeps
    // only a weak one.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when {
            key == Prefs.KEY_ACTIVE_SCHEME -> Prefs.activeScheme(this).let { if (it != schemeId) configure(it) }
            key?.startsWith("opt:") == true -> applyOptions(schemeId)
        }
    }

    override fun onCreate() {
        super.onCreate()
        viewOwner.onCreate()
        // Register the app's bundled scheme assets (e.g. phonetic-mobile) BEFORE configuring — the active
        // scheme in Prefs may be one of them, and the registry must hold it first.
        SchemeAssets.register(this)
        configure(Prefs.activeScheme(this))
        Prefs.of(this).registerOnSharedPreferenceChangeListener(prefsListener)
    }

    /** (Re)build the engine + composer for a scheme id. */
    private fun configure(id: String) {
        session?.close()
        schemeIdState.value = id
        val isKeys = TharikeyEngine.schemeKind(id) == "keys"
        session = if (isKeys) TharikeyEngine.create(id) else null
        applyOptions(id)
        composer = ThaanaComposer(EngineAdapter(session, id, isKeys))
    }

    /** Push the user's saved option toggles (from the settings app) onto the current session. Uses the
     * app's effective default (an override like mobile's double-tap, else the engine's reported default). */
    private fun applyOptions(id: String) {
        val s = session ?: return
        TharikeyEngine.options(id).forEach { o ->
            val default = Prefs.optionDefault(id, o.name, o.default)
            s.setOption(o.name, Prefs.option(this, id, o.name, default))
        }
    }

    /** Adapts the concrete engine to the composer's small [ComposerEngine] surface. */
    private class EngineAdapter(
        private val session: TharikeyEngine?,
        private val schemeId: String,
        override val isKeys: Boolean,
    ) : ComposerEngine {
        override fun peek(key: String, layer: String): TkResponse =
            session?.peek(key, layer) ?: TkResponse(0, 0, null)
        override fun resolve(key: String, layer: String, prefix: String): TkResponse =
            session?.resolve(key, layer, prefix) ?: TkResponse(0, 0, null)
        override fun transliterate(latin: String): String =
            TharikeyEngine.transliterate(schemeId, latin) ?: latin
    }

    /** The composer's text sink over the current editor. */
    private inner class IcSink(private val ic: InputConnection) : ThaanaTextSink {
        override fun commit(text: String) { ic.commitText(text, 1) }
        override fun replaceBefore(codepoints: Int, text: String) {
            ic.deleteSurroundingTextInCodePoints(codepoints, 0); ic.commitText(text, 1)
        }
        override fun textBeforeCursor(n: Int): String? = ic.getTextBeforeCursor(n, 0)?.toString()
        override fun setComposing(text: String) { ic.setComposingText(text, 1) }
        override fun finishComposing() { ic.finishComposingText() }
    }

    private fun sink(): IcSink? = currentInputConnection?.let { IcSink(it) }

    // --- the keyboard view's callbacks ---
    private val keyboardActions = object : KeyboardActions {
        override fun onKey(ch: Char, shift: Boolean) { sink()?.let { composer?.onKey(it, ch, shift) } }
        override fun onText(text: String) {
            // Long-press alternate: flush any pending preedit, then commit the literal glyph (bypasses the
            // keys path — these Arabic-layer / punctuation variants are explicit inserts).
            sink()?.let { composer?.commitPreedit(it); it.commit(text) }
        }
        override fun onBackspace() {
            val ic = currentInputConnection ?: return
            // If there's a selection, backspace deletes the SELECTION (commitText replaces it) — not a
            // char before it. deleteSurroundingText would delete around the selection, leaving it intact.
            val selected = ic.getSelectedText(0)
            if (!selected.isNullOrEmpty()) { ic.commitText("", 1); return }
            if (composer?.onBackspace(IcSink(ic)) != true) ic.deleteSurroundingTextInCodePoints(1, 0)
        }
        override fun onEnter() {
            val ic = currentInputConnection ?: return
            sink()?.let { composer?.commitPreedit(it) }   // flush any pending preedit first
            val ei = currentInputEditorInfo
            // Multi-line text field → Enter is a literal newline.
            val multiline = ei != null &&
                (ei.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
                (ei.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
            if (multiline) { ic.commitText("\n", 1); return }
            // Otherwise honor the editor's IME action (Search / Go / Send / Next / Done / etc.), unless the
            // field opted out with IME_FLAG_NO_ENTER_ACTION.
            if (ei != null && (ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0) {
                val action = ei.imeOptions and EditorInfo.IME_MASK_ACTION
                if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                    ic.performEditorAction(action); return
                }
            }
            // Fallback (single-line, no action): a real Enter key event — some fields listen for the key,
            // not committed text.
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
        override fun onSwitchKeyboard() { switchToNextInputMethod(false) }
    }

    /** The Enter-key icon for an editor — mirrors [onEnter]'s action handling so the glyph matches what
     * the key will actually do (newline / search / send / go·next / done / plain return). */
    private fun enterIconFor(ei: EditorInfo?): String = when {
        ei == null -> KbIcons.Return
        (ei.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            (ei.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0 -> KbIcons.Newline
        (ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0 -> KbIcons.Return
        else -> when (ei.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEARCH -> KbIcons.Search
            EditorInfo.IME_ACTION_SEND -> KbIcons.Send
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT -> KbIcons.Go
            EditorInfo.IME_ACTION_DONE -> KbIcons.Done
            else -> KbIcons.Return
        }
    }

    override fun onCreateInputView(): View = ComposeView(this).apply {
        // An InputMethodService isn't a LifecycleOwner/SavedStateRegistryOwner/ViewModelStoreOwner, so
        // Compose needs ours provided via the ViewTree before setContent.
        setViewTreeLifecycleOwner(viewOwner)
        setViewTreeViewModelStoreOwner(viewOwner)
        setViewTreeSavedStateRegistryOwner(viewOwner)
        // ...but the ViewTree owners alone aren't enough here: Compose installs its window recomposer at
        // the IMS *window root* (which has no ViewTreeLifecycleOwner) and crashes. So we hand the view its
        // own lifecycle-driven Recomposer as the composition context — it never touches the window root.
        setParentCompositionContext(lifecycleRecomposer())
        // Fill behind the gesture pill with the keyboard surface colour, so the nav-bar strip matches —
        // both the ComposeView background AND the system navigation-bar colour, so the pill/IME controls
        // sit seamlessly on the keyboard surface (what Gboard does), especially in light mode.
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val surface = if (night) 0xFF141617.toInt() else 0xFFECEAE8.toInt()
        setBackgroundColor(surface)
        @Suppress("DEPRECATION")
        this@ThaanaInputMethodService.window?.window?.navigationBarColor = surface
        // Bottom clearance — handled entirely by the framework on pre-15, entirely by us on 15+:
        //   • API < 35: NOT edge-to-edge. The framework fits the IME window above the nav bar itself (the
        //     standard pre-15 keyboard position — dumpsys showed it reserving the nav band). We add NOTHING;
        //     stacking our pad on top of the framework's clearance was "too high on 33".
        //   • API >= 35 (Android 15+): edge-to-edge is enforced — the IME window runs to the screen bottom,
        //     so WE lift the keys above the nav bar / IME control strip by the system nav inset + our pad.
        // The nav inset comes from window metrics: an IME window never dispatches it to its content view (it
        // reads 0 in an OnApplyWindowInsetsListener — verified via dumpsys), so the metrics are the system
        // source. KEY_BOTTOM_PAD_DP is our one usability margin.
        val bottomInset =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {   // API 35 — edge-to-edge enforced
                val nav = (this@ThaanaInputMethodService.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                    .currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom
                nav + (KEY_BOTTOM_PAD_DP * resources.displayMetrics.density).toInt()
            } else 0
        updatePadding(bottom = bottomInset)
        setContent { ThaanaKeyboard(schemeId = schemeId, actions = keyboardActions, enterIcon = enterIconState.value) }
    }

    // Never switch to the fullscreen extract UI (landscape default) — the Compose keyboard handles all
    // widths; extract mode would swap our view for a framework text box.
    override fun onEvaluateFullscreenMode(): Boolean = false

    // Always show the on-screen keyboard, even when a hardware keyboard is present. The framework default
    // hides the soft keyboard whenever a physical keyboard is attached (unless the user flips the "Show
    // on-screen keyboard" setting) — which is why it didn't appear on an emulator with hw.keyboard=yes.
    // We're a soft-only IME (physical key events aren't routed through the engine), so the keys must show.
    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()   // let the framework do its settings-observer bookkeeping
        return true
    }

    /** A Recomposer that runs while [viewOwner] is alive and cancels on ON_DESTROY. */
    private var recomposerObserver: LifecycleEventObserver? = null
    private fun lifecycleRecomposer(): Recomposer {
        recomposer?.cancel()
        // The input view can be recreated (config changes) — detach the previous recomposer's observer
        // so they don't accumulate on the long-lived viewOwner lifecycle.
        recomposerObserver?.let { viewOwner.lifecycle.removeObserver(it) }
        val uiContext = AndroidUiDispatcher.CurrentThread   // supplies the MonotonicFrameClock Compose needs
        val rec = Recomposer(uiContext)
        val scope = CoroutineScope(uiContext)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                // addObserver replays up to the current state, so this fires even though ON_CREATE already passed.
                Lifecycle.Event.ON_CREATE -> scope.launch { rec.runRecomposeAndApplyChanges() }
                Lifecycle.Event.ON_DESTROY -> rec.cancel()
                else -> {}
            }
        }
        viewOwner.lifecycle.addObserver(observer)
        recomposerObserver = observer
        recomposer = rec
        return rec
    }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        // Pick up a scheme the settings app may have changed while we were idle (Prefs is the source of
        // truth); if the scheme is unchanged, still refresh option toggles the app may have flipped.
        Prefs.activeScheme(this).let { if (it != schemeId) configure(it) else applyOptions(schemeId) }
        enterIconState.value = enterIconFor(info)   // pick the Enter glyph for this editor's IME action
        // TODO(device-run): inspect info.inputType — commit-only fallback for raw-key fields (terminals/games).
        if (!restarting) sink()?.let { composer?.commitPreedit(it) }
    }

    // Keep the text-path preedit in sync with the cursor. Our composer holds a Latin buffer anchored to an
    // active composing region; if the user taps/selects OUTSIDE it (or makes any selection), that buffer is
    // now stale — leaving it live means Backspace edits the OLD word span instead of the selection (the Malé
    // Latin "deletes from the end of the whole span" bug). Finalize + drop the preedit in that case. When the
    // change is our own composing update the cursor sits inside the region, so we don't disturb typing.
    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        val c = composer ?: return
        if (!c.hasPreedit()) return
        val cursorInComposing =
            candidatesStart >= 0 && newSelStart >= candidatesStart && newSelEnd <= candidatesEnd
        val isSelection = newSelStart != newSelEnd
        if (isSelection || !cursorInComposing) sink()?.let { c.commitPreedit(it) }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        viewOwner.onResume()   // the keyboard view is now shown → drive the Compose lifecycle to RESUMED
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        viewOwner.onPause()
        super.onFinishInputView(finishingInput)
    }

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype?) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        newSubtype?.getExtraValueOf("scheme")?.let { scheme ->
            sink()?.let { composer?.commitPreedit(it) }
            configure(scheme)
            Prefs.setActiveScheme(this, scheme)   // keep Prefs (the source of truth) in step with the picker
        }
    }

    override fun onFinishInput() {
        sink()?.let { composer?.commitPreedit(it) }
        session?.reset()
        super.onFinishInput()
    }

    override fun onDestroy() {
        Prefs.of(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        session?.close(); session = null
        recomposer?.cancel(); recomposer = null
        viewOwner.onDestroy()
        super.onDestroy()
    }
}
