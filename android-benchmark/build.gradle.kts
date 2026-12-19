// Android macro/microbenchmark module (parity item 27, wired loop2 L2-4).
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

    // App under test (loop2 L2-4): sample-app Android target,
    // applicationId io.relaykotlin.sample (= StartupMacrobenchmark
    // TARGET_PACKAGE). Macrobenchmarks measure that app's process;
    // microbenchmarks only need this module's own code + :relay-runtime.
    targetProjectPath = ":sample-app"
    experimentalProperties["android.experimental.self-instrumenting"] = true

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
