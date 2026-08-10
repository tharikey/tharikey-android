// Root build — plugin versions only (modules apply them). Pin versions; bump deliberately.
plugins {
    id("com.android.application") version "9.3.1" apply false
    id("com.android.library") version "9.3.1" apply false
    // Kotlin 2.0+'s Compose compiler is a Kotlin plugin (no separate composeCompiler version).
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10" apply false
}
