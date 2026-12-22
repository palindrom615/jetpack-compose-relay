// Loop9 note: a Gradle subproject of the same build cannot be applied
// via `plugins { id("io.github.palindrom615.relay") }`, and Gradle 9 rejects
// `buildscript { dependencies { classpath(project(":relay-gradle-plugin")) } }`
// ("Project dependencies cannot be declared here"). The plugin is therefore
// verified end-to-end by its TestKit test (`RelayGradlePluginTest`), which
// syncs the committed fork-generated artifacts in `relay/__generated__/`
// through `generateRelayKotlin` (runRelayCompiler=false) and compares the
// output byte-for-byte. Here the committed artifacts are wired into
// commonMain directly, mirroring the plugin's output-directory wiring.
// Regenerate them from sample-app/ with the Kotlin compiler fork:
//   npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.4 relay.config.json
// or a locally built fork binary:
//   "$RELAY_COMPILER_BINARY" relay.config.json
// (relay.config.json: language kotlin, kotlinPackage
// io.github.palindrom615.relay.sample.generated, customScalarTypes
// DateTime=kotlin.String, artifactDirectory ./relay/__generated__.)
plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
    id("com.android.application")
}

kotlin {
    jvm()
    androidTarget {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain {
            // Committed fork-generated .graphql.kt artifacts (see header).
            kotlin.srcDir("relay/__generated__")
        }
        commonMain.dependencies {
            implementation(project(":relay-compose"))
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            // @Preview for FeedAppPreview (parity item 21).
            implementation(compose.components.uiToolingPreview)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.10.1")
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(compose.desktop.currentOs)
            @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
            implementation(compose.uiTest)
        }
    }
}

android {
    namespace = "io.github.palindrom615.relay.sample"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.github.palindrom615.relay.sample"
        minSdk = 24
        targetSdk = 35
        versionCode = 2
        versionName = "0.3.0"
    }
    buildTypes {
        release {
            // Macrobenchmark targets a non-debuggable, profileable build.
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
