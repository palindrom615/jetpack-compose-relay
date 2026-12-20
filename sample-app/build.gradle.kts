// Loop5 L5-9 note: a Gradle subproject of the same build cannot be applied
// via `plugins { id("io.relaykotlin") }`, and Gradle 9 rejects
// `buildscript { dependencies { classpath(project(":relay-gradle-plugin")) } }`
// ("Project dependencies cannot be declared here"). The plugin is therefore
// verified end-to-end by its TestKit test (`RelayGradlePluginTest`), which
// regenerates the committed official relay-compiler artifacts in
// `relay/__generated__/` with `scalarTypes DateTime -> kotlin.String` and
// compares the output to the committed generated sources under
// `src/commonMain/kotlin/io/relaykotlin/sample/generated/` used by
// `SampleGeneratedDemo.kt`. Regenerate them from the repo root with:
//   (cd sample-app && npx --yes relay-compiler@21.0.1 relay.config.json)
//   ./gradlew :relay-compiler-adapter:run --args="\
//     --artifacts <repo>/sample-app/relay/__generated__ \
//     --output <repo>/sample-app/src/commonMain/kotlin \
//     --package io.relaykotlin.sample.generated \
//     --schema <repo>/sample-app/relay/schema.graphql \
//     --scalar-type DateTime=kotlin.String"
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
    namespace = "io.relaykotlin.sample"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.relaykotlin.sample"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "0.2.0"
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
