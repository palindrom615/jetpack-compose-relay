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

rootProject.name = "relay-kotlin"

include(
    ":relay-runtime",
    ":relay-compose",
    ":relay-network-okhttp",
    ":relay-compiler-adapter",
    ":relay-gradle-plugin",
    ":sample-app",
    // JVM benchmark suite (parity item 27); plain Kotlin/JVM, not published.
    ":benchmarks",
)

// Android macro/microbenchmark module (parity item 27) is opt-in: it needs
// an Android SDK and a device/emulator, so it stays out of the default
// build. Enable with RELAY_ANDROID_BENCHMARK=1 (see android-benchmark/README.md).
if (System.getenv("RELAY_ANDROID_BENCHMARK") == "1") {
    include(":android-benchmark")
}
