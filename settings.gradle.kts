pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "tharikey-android"

// :engine — the embeddable AAR (engine wrapper + convenience + the JNI .so), published to Maven.
// :ime    — the input-method app (visual keyboard + IME + setup), shipped to Play. Depends on :engine.
include(":engine", ":ime")
