plugins {
    kotlin("jvm")
    `java-gradle-plugin`
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

gradlePlugin {
    plugins {
        create("relayKotlin") {
            id = "io.relaykotlin"
            implementationClass = "io.relaykotlin.gradle.RelayGradlePlugin"
            displayName = "Relay Kotlin Gradle Plugin"
            description = "Integrates Meta relay-compiler with Kotlin Multiplatform & Jetpack Compose."
        }
    }
}

dependencies {
    implementation(project(":relay-compiler-adapter"))
    testImplementation(kotlin("test"))
    testImplementation(gradleTestKit())
}

tasks.test {
    useJUnitPlatform()
}
