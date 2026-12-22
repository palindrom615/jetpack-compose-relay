plugins {
    kotlin("jvm")
    `java-gradle-plugin`
}

// JVM 17 target (loop8): the plugin runs inside the Gradle
// daemon, and Gradle 9 requires a JDK 17+ daemon — a 21 target made
// the plugin unloadable (UnsupportedClassVersionError) on the
// still-common JDK 17 daemon. No Java 18+ APIs are used, and the
// other published modules already target 17.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

gradlePlugin {
    plugins {
        create("relayKotlin") {
            id = "io.github.palindrom615.relay"
            implementationClass = "io.github.palindrom615.relay.gradle.RelayGradlePlugin"
            displayName = "Relay Kotlin Gradle Plugin"
            description = "Integrates the Kotlin Relay compiler fork with Kotlin Multiplatform & Jetpack Compose."
        }
    }
}

dependencies {
    // No adapter/runtime dependency (loop9): the compiler fork emits
    // .graphql.kt directly; the plugin only invokes/syncs it.
    testImplementation(kotlin("test"))
    testImplementation(gradleTestKit())
}

tasks.test {
    useJUnitPlatform()
}
