# Consumer ProGuard rules for :engine — applied to apps that depend on the AAR.
# The JNI entry points are reached from native code, so R8 can't see the references.

# Native methods (bound by name from the .so as Java_com_tharikey_engine_TharikeyEngine_*) — keep the
# class names + native method names so JNI resolution still matches after shrinking.
-keepclasseswithmembernames class com.tharikey.engine.** {
    native <methods>;
}

# TkResponse is CONSTRUCTED by name from the native bridge
# (env.new_object("com/tharikey/engine/TkResponse", "(BJLjava/lang/String;)V", …)), so R8 can't see the
# reference. Keep the class (no rename) and its constructor + fields.
-keep class com.tharikey.engine.TkResponse { *; }
