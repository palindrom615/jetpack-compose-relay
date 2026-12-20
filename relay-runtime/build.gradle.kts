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
    // iOS phase 1 (loop6 L6-3): commonMain is platform-clean (only
    // coroutines/serialization), so the runtime compiles for iOS with
    // Foundation actuals in src/iosMain. Built-in HTTP/WebSocket
    // transport and file persistence are phase 2 — iOS consumers supply
    // their own HttpTransport/WebSocketConnector (see README).
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
        }
        androidMain.dependencies {
            // AndroidOkHttp* transport/connector/factory (loop5 L5-4);
            // JVM keeps JdkHttpTransport/JdkWebSocketConnector. api:
            // the public Android API exposes OkHttpClient parameters.
            api("com.squareup.okhttp3:okhttp:4.12.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
    }
}

android {
    namespace = "io.relaykotlin.runtime"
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
