plugins {
    kotlin("multiplatform")
    id("com.android.library")
}

kotlin {
    explicitApi()
    jvm {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    // Loop7: this module is the single home of the OkHttp transport /
    // connector / factory for BOTH JVM and Android. It used to be a
    // JVM-only artifact, which forced a duplicate Android copy
    // (AndroidOkHttp*) into relay-runtime's androidMain and made
    // OkHttp an `api` dependency of relay-runtime's Android variant.
    // Now relay-runtime has no OkHttp dependency or okhttp3 types in
    // its public API; Android consumers depend on this module and use
    // the same OkHttpRelayNetwork.create / OkHttpTransport /
    // OkHttpWebSocketConnector entry points as JVM consumers.
    androidTarget {
        publishLibraryVariants("release")
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        // Shared JVM+Android sources: OkHttp and the java.* APIs used
        // here exist on both targets, so one implementation serves
        // both variants (no expect/actual needed). The explicit
        // dependsOn edges below are the intended structure; the
        // default hierarchy template is disabled for this module in
        // gradle.properties so configure does not warn about it.
        val jvmAndroidMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                api(project(":relay-runtime"))
                // api: the public API exposes OkHttpClient parameters.
                api("com.squareup.okhttp3:okhttp:4.12.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            }
        }
        val jvmMain by getting {
            dependsOn(jvmAndroidMain)
        }
        val androidMain by getting {
            dependsOn(jvmAndroidMain)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
        // Socket-free cancellation tests run on both the JVM test task
        // and the Android host unit-test task (same shared sources,
        // loop7 item 6); the local-HTTP-server test stays JVM-only in
        // jvmTest (com.sun.net.httpserver does not exist on Android).
        val jvmAndroidTest by creating {
            dependsOn(commonTest.get())
        }
        val jvmTest by getting {
            dependsOn(jvmAndroidTest)
        }
        val androidUnitTest by getting {
            dependsOn(jvmAndroidTest)
        }
    }
}

android {
    namespace = "io.github.palindrom615.relay.network.okhttp"
    compileSdk = 35
    defaultConfig {
        minSdk = 24
        // No consumer-rules.pro: OkHttp ships its own consumer rules
        // and this module declares no reflection/serialization types.
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
