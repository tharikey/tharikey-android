// :engine — the embeddable Thaana engine (AAR → Maven). The whole public surface for other apps:
// TharikeyEngine + TkResponse + the convenience helpers + the JNI .so (from src/main/jniLibs, packaged
// into the AAR automatically). NO visual keyboard — that's :ime, and it's ours (see docs/architecture.md).
plugins {
    id("com.android.library")
    id("maven-publish")
}

android {
    namespace = "com.tharikey.engine"
    compileSdk = 36

    defaultConfig {
        minSdk = 24   // deleteSurroundingTextInCodePoints (API 24); languageTag subtypes (24)
        consumerProguardFiles("consumer-rules.pro")
        // The .so ships in src/main/jniLibs/<abi>/ (built by ../scripts/build-jni.sh); AGP packs it.
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    publishing { singleVariant("release") }
}

dependencies {
    // For the attachTransliteration convenience (EditText helper). Kept minimal — no Compose here; the
    // embeddable surface stays lean.
}

// Publish the AAR so embedders can `implementation("com.tharikey:engine:x.y.z")`.
// TODO: wire the Maven repo (Maven Central / GitHub Packages) + the version from the engine release.
publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = "com.tharikey"
            artifactId = "engine"
            version = "0.1.0"
            afterEvaluate { from(components["release"]) }
        }
    }
}

// AGP 9 ships built-in Kotlin support; jvmTarget now lives in the top-level kotlin block.
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
