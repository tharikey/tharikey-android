package com.tharikey.ime

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner

/**
 * A lifecycle/saved-state/view-model owner the `InputMethodService` drives for its `ComposeView`.
 *
 * An `InputMethodService` is a bare `Service` — it is NOT a `LifecycleOwner` / `SavedStateRegistryOwner` /
 * `ViewModelStoreOwner`, so a `ComposeView` hosted in it crashes at runtime unless these are provided via
 * the `ViewTree*Owner` on the view. This is the standard FlorisBoard/Compose-in-IME pattern: the service
 * relays its own callbacks into this owner's lifecycle. Verify on-device that the RESUMED window matches
 * when the keyboard view is actually shown.
 */
class ImeLifecycleOwner : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    private val registry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedState = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = registry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    /** Call from `InputMethodService.onCreate()`. */
    fun onCreate() {
        savedState.performRestore(null)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    /** Call when the keyboard view becomes visible (`onStartInputView`). */
    fun onResume() {
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    /** Call when the keyboard view hides (`onFinishInputView`). Guarded against a DESTROYED registry: on
     * service teardown the framework runs onDestroy → doFinishInput → onFinishInputView → onPause AFTER we've
     * already moved to DESTROYED, and a destroyed lifecycle can't be moved back to STARTED (it threw
     * IllegalStateException → "ThariKey keeps crashing"). */
    fun onPause() {
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
    }

    /** Call from `InputMethodService.onDestroy()`. Idempotent. */
    fun onDestroy() {
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
    }
}
