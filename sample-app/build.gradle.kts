// Dogfooding the relay Gradle plugin from this same build (loop5 L5-9):
// it is a subproject, not an included build, so it cannot be applied via
// the plugins block; the buildscript classpath + apply() form is the
// in-repo equivalent. External users apply `id("io.relaykotlin")` from
// the plugin portal / Maven Central instead.
buildscript {
    dependencies {
        classpath(project(":relay-gradle-plugin"))
    }
}

plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
    id("com.android.application")
}

apply(plugin = "io.relaykotlin")

// Generated Kotlin (SampleViewerQuery / SampleViewer_user, used by
// SampleGeneratedDemo.kt) is produced by the generateRelayKotlin task
// from the committed official relay-compiler artifacts in
// relay/__generated__/ (documents: relay/SampleViewer.js, schema:
// relay/schema.graphql, config: relay.config.json). The compiler itself
// is not run during the sample build (no Node/npx dependency in CI);
// regenerate artifacts manually with:
//   npx --yes relay-compiler@21.0.1 relay.config.json
// and set runRelayCompiler = true to have Gradle run it instead.
extensions.configure<io.relaykotlin.gradle.RelayExtension>("relay") {
    packageName.set("io.relaykotlin.sample.generated")
    schemaFile.set(layout.projectDirectory.file("relay/schema.graphql"))
    artifactDirectory.set(layout.projectDirectory.dir("relay/__generated__"))
    runRelayCompiler.set(false)
    // DateTime wire values stay ISO strings in the sample (java.time
    // would need API 26+ / core library desugaring on Android).
    scalarTypes.put("DateTime", "kotlin.String")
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
