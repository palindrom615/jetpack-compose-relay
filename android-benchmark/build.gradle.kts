// Android macro/microbenchmark module skeleton (parity item 27).
//
// Opt-in: this module is only included when RELAY_ANDROID_BENCHMARK=1
// (see settings.gradle.kts), because it needs an Android SDK and a
// physical device/emulator to run. It has NOT been built or run in the
// environment where it was added (no Android SDK/device, Gradle daemon
// unavailable); the Kotlin sources were compile-checked with kotlinc
// against the real androidx.benchmark 1.4.1 AAR classes. See
// android-benchmark/README.md for the full plan and the remaining
// wiring steps (target app, profileable manifest, device runs).
plugins {
    id("com.android.test")
    kotlin("android")
}

android {
    namespace = "io.relaykotlin.benchmarks.android"
    compileSdk = 35

    defaultConfig {
        minSdk = 24
        targetSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // TODO(parity-27): point this at the Android app under test once
    // sample-app gains an Android target/applicationId (it is currently
    // Kotlin/JVM + Compose Desktop only). Macrobenchmarks measure that
    // app's process; microbenchmarks only need this module's own code
    // plus :relay-runtime. Until then this module will not configure
    // into a runnable benchmark APK.
    // targetProjectPath = ":sample-app"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":relay-runtime"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")

    implementation("androidx.benchmark:benchmark-macro-junit4:1.4.1")
    implementation("androidx.benchmark:benchmark-junit4:1.4.1")
    implementation("androidx.test.ext:junit:1.3.0")
    implementation("androidx.test:runner:1.7.0")
}
