plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.library")
}

kotlin {
    explicitApi()
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    jvm {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    androidTarget {
        publishLibraryVariants("release")
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    // iOS (loop6 L6-3 phase 1, loop7 phase 2): commonMain is
    // platform-clean (only coroutines/serialization), so the runtime
    // compiles for iOS with Foundation actuals in src/iosMain,
    // including NSURLSession HTTP/WebSocket transport
    // (IosHttpTransport/IosWebSocketConnector/IosRelayNetwork) and
    // file persistence (FileRecordSourceStorage).
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
        }
        // No androidMain dependencies (loop7): the OkHttp transport /
        // connector / factory live in :relay-network-okhttp (JVM +
        // Android variants) so this module's public API exposes no
        // okhttp3 types and carries no OkHttp dependency. The
        // zero-dependency AndroidHttpTransport (HttpURLConnection)
        // stays in androidMain.
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
    }
}

android {
    namespace = "io.github.palindrom615.relay.runtime"
    compileSdk = 35
    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// iOS klibs can only be built on macOS. On other hosts, skip publishing
// the iOS publications to Maven Local (CI dry-run) instead of failing on
// missing artifacts; publishing to a remote repository from a non-mac
// host still fails loudly, because the metadata publication would
// reference iOS variants that were never uploaded. Releases therefore
// run on macOS (see .github/workflows/release.yml).
val isMacOsHost = System.getProperty("os.name").lowercase().contains("mac")
tasks.withType<org.gradle.api.publish.maven.tasks.PublishToMavenLocal>().configureEach {
    if (!isMacOsHost && name.contains("Ios")) {
        enabled = false
    }
}
