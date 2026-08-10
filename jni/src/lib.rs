//! ThariKey engine — Android JNI bridge (`libtharikey_android.so`).
//!
//! A thin `jni`-crate wrapper that depends on `tharikey-core` **directly** — both are Rust, so the JVM
//! is the *only* FFI boundary (no C ABI, no `tk_string_free` contract; strings we return are JVM-owned).
//! This is the Android analog of the macOS Swift wrapper / the Windows TIP's engine use — same surface
//! (`Session::feed/peek/resolve`, `transliterate`, scheme listing), reached without a second boundary.
//!
//! Kotlin side: `package com.tharikey.engine`, class `TharikeyEngine` → JNI names
//! `Java_com_tharikey_engine_TharikeyEngine_<method>`. The `InputMethodService` (app/) drives these,
//! mapping the `TkResponse` action to `InputConnection` calls (see docs/ime-engineering.md).
//!
//! Builds on the host (macOS) for `cargo test`/`check`; the Android `.so` is cross-compiled with
//! `cargo-ndk` (see scripts/build-jni.sh) — only the target needs the NDK.

use jni::objects::{JClass, JObject, JString, JValue};
use jni::sys::{jboolean, jint, jlong, jobject, jstring};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;

use tharikey_core::{
    all_scheme_ids, load, load_arc, reverse as core_reverse, transliterate as core_transliterate,
    version, KeyEvent, Layer, Response, Scheme, Session,
};

// --- small helpers ---------------------------------------------------------

/// Read a Kotlin `String` arg into an owned Rust `String` (JNI hands us Modified UTF-8; the crate
/// converts). Empty string on null/error.
fn jstr(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(Into::into).unwrap_or_default()
}

/// Rust `String` → a JVM-owned `jstring` (never freed by us). Null on error.
fn new_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s).map(|j| j.into_raw()).unwrap_or(ptr::null_mut())
}

/// `Option<String>` → nullable `jstring`.
fn opt_jstring(env: &mut JNIEnv, s: Option<String>) -> jstring {
    match s {
        Some(s) => new_jstring(env, &s),
        None => ptr::null_mut(),
    }
}

fn layer_from(s: &str) -> Layer {
    match s {
        "shift" => Layer::Shift,
        "opt" => Layer::Opt,
        "shift_opt" => Layer::ShiftOpt,
        "caps" => Layer::Caps,
        _ => Layer::Base,
    }
}

/// The flat (action, delete_units, text) form of a `Response` — mirrors the C ABI's `TkResponse`.
fn flatten(r: Response) -> (i8, i64, Option<String>) {
    match r {
        Response::Passthrough => (0, 0, None),
        Response::Insert(t) => (1, 0, Some(t)),
        Response::Replace { delete_units, text } => (2, delete_units as i64, Some(text)),
        Response::NeedsContext => (3, 0, None),
    }
}

/// Build a `com.tharikey.engine.TkResponse(byte action, long deleteUnits, String text)` object.
fn response_obj(env: &mut JNIEnv, r: Response) -> jobject {
    let (action, delete_units, text) = flatten(r);
    let jtext: JObject = match text {
        Some(s) => env.new_string(s).map(Into::into).unwrap_or(JObject::null()),
        None => JObject::null(),
    };
    env.new_object(
        "com/tharikey/engine/TkResponse",
        "(BJLjava/lang/String;)V",
        &[
            JValue::Byte(action),
            JValue::Long(delete_units),
            JValue::Object(&jtext),
        ],
    )
    .map(|o| o.into_raw())
    .unwrap_or(ptr::null_mut())
}

/// Turn a raw session handle back into a `&mut Session` (null handle → None).
unsafe fn session<'a>(handle: jlong) -> Option<&'a mut Session> {
    if handle == 0 {
        None
    } else {
        Some(&mut *(handle as *mut Session))
    }
}

/// Per-key entry points run inside the IME process across the JVM boundary — never let a panic unwind
/// into the JVM. Degrade to passthrough (matches the C ABI's `guard_response`).
fn guarded(env: &mut JNIEnv, f: impl FnOnce(&mut JNIEnv) -> jobject) -> jobject {
    match catch_unwind(AssertUnwindSafe(|| f(env))) {
        Ok(o) => o,
        Err(_) => response_obj(env, Response::Passthrough),
    }
}

// --- session lifecycle -----------------------------------------------------

/// Create a session for a scheme id → an opaque handle (a boxed `Session` as a `jlong`). 0 on unknown
/// scheme. Kotlin frees it via `nativeFree` (AutoCloseable) — do not rely on GC/finalize.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeNew(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
) -> jlong {
    let id = jstr(&mut env, &scheme_id);
    match load(&id) {
        Ok(scheme) => Box::into_raw(Box::new(Session::new(scheme))) as jlong,
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeFree(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        unsafe { drop(Box::from_raw(handle as *mut Session)) };
    }
}

// --- per-key: keys path (direct keyboard + reach-back) ---------------------

/// Stateful feed → the per-key edit (wasm/CLI style). Returns a `TkResponse`.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeFeed(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    key: JString,
    layer: JString,
) -> jobject {
    let (k, l) = (jstr(&mut env, &key), jstr(&mut env, &layer));
    guarded(&mut env, |env| match unsafe { session(handle) } {
        Some(s) => {
            let r = s.feed(KeyEvent::new(k, layer_from(&l)));
            response_obj(env, r)
        }
        None => response_obj(env, Response::Passthrough),
    })
}

/// Phase 1 of the bufferless reach-back: resolve without the document. `action == 3` (needs_context)
/// means the IME reads the text before the caret and calls `nativeResolve`.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativePeek(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    key: JString,
    layer: JString,
) -> jobject {
    let (k, l) = (jstr(&mut env, &key), jstr(&mut env, &layer));
    guarded(&mut env, |env| match unsafe { session(handle) } {
        Some(s) => {
            let r = s.peek(KeyEvent::new(k, layer_from(&l)));
            response_obj(env, r)
        }
        None => response_obj(env, Response::Passthrough),
    })
}

/// Phase 2: resolve against the Thaana `prefix` the IME read before the caret (the `aa → ާ` double-tap).
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeResolve(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    key: JString,
    layer: JString,
    prefix: JString,
) -> jobject {
    let (k, l, p) = (jstr(&mut env, &key), jstr(&mut env, &layer), jstr(&mut env, &prefix));
    guarded(&mut env, |env| match unsafe { session(handle) } {
        Some(s) => {
            let r = s.resolve(KeyEvent::new(k, layer_from(&l)), &p);
            response_obj(env, r)
        }
        None => response_obj(env, Response::Passthrough),
    })
}

#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeBackspace(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jobject {
    guarded(&mut env, |env| match unsafe { session(handle) } {
        Some(s) => {
            let r = s.backspace();
            response_obj(env, r)
        }
        None => response_obj(env, Response::Passthrough),
    })
}

#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeReset(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Some(s) = unsafe { session(handle) } {
        s.reset();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeOutput(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    let out = unsafe { session(handle) }.map(|s| s.output().to_string()).unwrap_or_default();
    new_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeSetOption(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    name: JString,
    on: jboolean,
) {
    let n = jstr(&mut env, &name);
    if let Some(s) = unsafe { session(handle) } {
        s.set_option(&n, on != 0);
    }
}

// --- static: one-shot text + metadata (for the app UI / text schemes) ------

#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeVersion(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    new_jstring(&mut env, version())
}

/// Latin → Thaana via a text scheme (the marked-composition preedit). Null on unknown scheme.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeTransliterate(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
    text: JString,
) -> jstring {
    let (id, t) = (jstr(&mut env, &scheme_id), jstr(&mut env, &text));
    let out = load(&id).ok().map(|s| core_transliterate(&s, &t));
    opt_jstring(&mut env, out)
}

/// Thaana → Latin for a reversible text scheme. Null if not reversible / unknown.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeReverse(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
    text: JString,
) -> jstring {
    let (id, t) = (jstr(&mut env, &scheme_id), jstr(&mut env, &text));
    let out = load(&id).ok().and_then(|s| core_reverse(&s, &t));
    opt_jstring(&mut env, out)
}

/// Register a host-supplied custom scheme (same TOML format as bundled). Returns null on success, or an
/// error string (id collision / already registered / bad TOML). Idempotent re-registration is the host's
/// job (unregister first) — mirrors the C ABI `tk_scheme_register`.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeRegisterScheme(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
    toml: JString,
) -> jstring {
    let (id, t) = (jstr(&mut env, &scheme_id), jstr(&mut env, &toml));
    let err = tharikey_core::register_scheme(&id, &t).err().map(|e| e.to_string());
    opt_jstring(&mut env, err) // null = success
}

/// Unregister a host-supplied scheme (no-op if absent / built-in).
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeUnregisterScheme(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
) {
    let id = jstr(&mut env, &scheme_id);
    tharikey_core::unregister_scheme(&id);
}

#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeSchemeCount(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    all_scheme_ids().len() as jint
}

#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeSchemeIdAt(
    mut env: JNIEnv,
    _class: JClass,
    index: jint,
) -> jstring {
    opt_jstring(&mut env, all_scheme_ids().into_iter().nth(index.max(0) as usize))
}

#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeSchemeName(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
) -> jstring {
    let id = jstr(&mut env, &scheme_id);
    opt_jstring(&mut env, load_arc(&id).ok().map(|s| s.meta().name.clone()))
}

/// `"keys"` or `"text"`; null if unknown.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeSchemeKind(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
) -> jstring {
    let id = jstr(&mut env, &scheme_id);
    let kind = match load_arc(&id).as_deref() {
        Ok(Scheme::Keys(_)) => Some("keys".to_string()),
        Ok(Scheme::Text(_)) => Some("text".to_string()),
        Err(_) => None,
    };
    opt_jstring(&mut env, kind)
}

/// The Thaana a key produces in a layer (`base`/`shift`/`opt`/`shift_opt`/`caps`) — for the on-screen
/// keyboard's key caps (the data-driven view: the scheme decides what's painted on each key). Empty if
/// the key is unmapped / this is a text scheme; null if the scheme id is unknown.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeKeyOutput(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
    layer: JString,
    key: JString,
) -> jstring {
    let (id, l, k) = (jstr(&mut env, &scheme_id), jstr(&mut env, &layer), jstr(&mut env, &key));
    let out = load_arc(&id).ok().map(|s| s.key_output(layer_from(&l), &k).unwrap_or("").to_string());
    opt_jstring(&mut env, out)
}

// --- user-toggleable options (`Scheme::options`) — the per-keyboard Options screen -----------------
// Stateless per-scheme metadata (name/label/description/default). Indexed accessors keep the JNI shape
// simple (no object marshalling); the counts are tiny, so re-deriving `options()` per call is cheap.
// Applying a chosen value is the existing `nativeSetOption` on a live session.

/// Number of options for a scheme (0 if unknown, or a text scheme — those expose none).
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeOptionCount(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
) -> jint {
    let id = jstr(&mut env, &scheme_id);
    load_arc(&id).map(|s| s.options().len() as jint).unwrap_or(0)
}

fn option_at<T>(env: &mut JNIEnv, scheme_id: &JString, index: jint, f: impl FnOnce(tharikey_core::OptionInfo) -> T) -> Option<T> {
    let id = jstr(env, scheme_id);
    load_arc(&id).ok().and_then(|s| s.options().into_iter().nth(index.max(0) as usize)).map(f)
}

/// The option's toggle key (pass to [`nativeSetOption`]). Null if index out of range.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeOptionNameAt(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
    index: jint,
) -> jstring {
    let out = option_at(&mut env, &scheme_id, index, |o| o.name);
    opt_jstring(&mut env, out)
}

/// The option's human label. Null if index out of range.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeOptionLabelAt(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
    index: jint,
) -> jstring {
    let out = option_at(&mut env, &scheme_id, index, |o| o.label);
    opt_jstring(&mut env, out)
}

/// The option's description ("what this does"). Null if index out of range.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeOptionDescAt(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
    index: jint,
) -> jstring {
    let out = option_at(&mut env, &scheme_id, index, |o| o.description);
    opt_jstring(&mut env, out)
}

/// The option's default on/off state. False if index out of range.
#[no_mangle]
pub extern "system" fn Java_com_tharikey_engine_TharikeyEngine_nativeOptionDefaultAt(
    mut env: JNIEnv,
    _class: JClass,
    scheme_id: JString,
    index: jint,
) -> jboolean {
    let on = option_at(&mut env, &scheme_id, index, |o| o.default).unwrap_or(false);
    if on { 1 } else { 0 }
}
