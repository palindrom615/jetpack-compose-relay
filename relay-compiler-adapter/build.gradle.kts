plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
}

application {
    mainClass.set("io.relaykotlin.compiler.RelayCompilerCliKt")
}

// JVM 17 target (loop8): the plugin/adapter run inside the Gradle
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
    }
}

dependencies {
    // api: relay-runtime types (e.g. PaginationMetadata) appear in
    // this module's public API signatures.
    api(project(":relay-runtime"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.1.20")
}

tasks.test {
    useJUnitPlatform()
}
