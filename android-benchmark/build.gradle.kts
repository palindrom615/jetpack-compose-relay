// Android macro/microbenchmark module (parity item 27, wired loop2 L2-4).
//
// Opt-in: this module is only included when RELAY_ANDROID_BENCHMARK=1
// (see settings.gradle.kts), because it needs an Android SDK and a
// physical device/emulator to run. Current state (loop3 L3-2): the
// sample-app Android target exists (applicationId io.github.palindrom615.relay.sample,
// profileable manifest entry) and is wired below as targetProjectPath;
// sources live in src/main/kotlin (com.android.test layout) with
// self-instrumenting enabled. Sample-app install + launch were verified
// on a local emulator, and .github/workflows/android-emulator.yml runs
// :android-benchmark:connectedDebugAndroidTest on an API 34 emulator in
// CI. No benchmark numbers are recorded yet: local emulator runs hit
// adb/PropertyFetcher timeouts, and emulator timings are not meaningful
// anyway -- record numbers from a physical device. See
// android-benchmark/README.md.
plugins {
    id("com.android.test")
    kotlin("android")
}

android {
    namespace = "io.github.palindrom615.relay.benchmarks.android"
    compileSdk = 35

    defaultConfig {
        minSdk = 24
        targetSdk = 35
        testInstrumentationRunner = "androidx.benchmark.junit4.AndroidBenchmarkRunner"
    }

    // App under test (loop2 L2-4): sample-app Android target,
    // applicationId io.github.palindrom615.relay.sample (= StartupMacrobenchmark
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
