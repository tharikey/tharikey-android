// :ime — the input-method app (Play/APK). The visual Compose keyboard + the InputMethodService + the
// setup/settings launcher. Depends on :engine for the transform (no C ABI).
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing — credentials live in a gitignored keystore.properties (never committed); the keystore
// itself is keystore.jks (a gitignored symlink to the real .jks outside the repo). If the properties file
// is absent (CI, a fresh clone, local R8 checks) we fall back to debug signing so the build still works.
val keystorePropsFile = rootProject.file("keystore.properties")
val hasReleaseKeystore = keystorePropsFile.exists()
val keystoreProps = Properties()
if (hasReleaseKeystore) {
    keystorePropsFile.inputStream().use { stream -> keystoreProps.load(stream) }
}

android {
    namespace = "com.tharikey"   // the manifest uses com.tharikey.ime.* and com.tharikey.ui.*
    compileSdk = 36

    defaultConfig {
        applicationId = "com.tharikey.keyboard"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildFeatures { compose = true }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file("keystore.jks")
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Real keystore when keystore.properties is present; debug fallback otherwise (CI / fresh clone).
            signingConfig =
                if (hasReleaseKeystore) signingConfigs.getByName("release")
                else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    //tharikey
}

dependencies {
    implementation(project(":engine"))

    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    // ComposeView inside an InputMethodService needs its own lifecycle/saved-state/view-model owner
    // (ImeLifecycleOwner) set via the ViewTree*Owner setters — these three provide them:
    // 2.9.x keeps us on compileSdk 36 — lifecycle 2.11.0 requires compileSdk 37 (Android 17 preview),
    // which we don't want to compile a shipping keyboard against. Pinned so nothing pulls 2.11 transitively.
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.3")
    implementation("androidx.savedstate:savedstate-ktx:1.5.0")
    implementation("androidx.activity:activity-compose:1.13.0")   // SettingsActivity (Compose onboarding)

    // JVM unit tests for ThaanaComposer (fakes for the engine + sink — no device / native lib needed).
    testImplementation("junit:junit:4.13.2")
}

// AGP 9 ships built-in Kotlin support; jvmTarget now lives in the top-level kotlin block.
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
