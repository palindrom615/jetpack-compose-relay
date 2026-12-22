// JVM benchmark suite (parity item 27). Plain Kotlin/JVM module with no
// benchmark-framework dependency: the harness in BenchHarness.kt is
// self-contained (see its KDoc for why JMH/kotlinx-benchmark are not used)
// and the same main class runs from benchmarks/run-jvm.sh without Gradle.
//
//   ./gradlew :benchmarks:runBenchmarks
//   ./gradlew :benchmarks:runBenchmarks -PbenchArgs="--quick --filter=flat"
plugins {
    kotlin("jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":relay-runtime"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
}

application {
    mainClass.set("io.github.palindrom615.relay.benchmarks.JvmBenchmarksKt")
}

tasks.register<JavaExec>("runBenchmarks") {
    group = "benchmark"
    description = "Runs the JVM benchmark suite (see docs/benchmarks.md)."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.github.palindrom615.relay.benchmarks.JvmBenchmarksKt")
    // Fixed heap so runs are comparable; override with -PbenchJvmArgs.
    jvmArgs("-Xms512m", "-Xmx1g")
    val benchArgs = (project.findProperty("benchArgs") as String?)
        ?.split(" ")?.filter { it.isNotBlank() }
        ?: emptyList()
    args(benchArgs)
}
