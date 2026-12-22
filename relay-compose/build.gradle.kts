plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
    id("com.android.library")
}

kotlin {
    explicitApi()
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
    // iOS phase 1 (loop6 L6-3): commonMain depends only on
    // compose.runtime (Compose Multiplatform supports iOS) and
    // relay-runtime, so the hooks compile for iOS. No expect/actual
    // declarations live in this module.
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(project(":relay-runtime"))
            // api: compose.runtime types (Composer,
            // ProvidableCompositionLocal, ...) appear in the public
            // hook signatures; consumers must not need to redeclare it.
            api(compose.runtime)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
        jvmTest.dependencies {
            implementation(compose.desktop.currentOs)
            @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
            implementation(compose.uiTest)
        }
    }
}

android {
    namespace = "io.github.palindrom615.relay.compose"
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

// See relay-runtime/build.gradle.kts: iOS klibs need a macOS host;
// skip iOS Maven-Local publishing elsewhere, fail loudly for remote
// publishing from a non-mac host.
val isMacOsHost = System.getProperty("os.name").lowercase().contains("mac")
tasks.withType<org.gradle.api.publish.maven.tasks.PublishToMavenLocal>().configureEach {
    if (!isMacOsHost && name.contains("Ios")) {
        enabled = false
    }
}
