plugins {
    kotlin("multiplatform") version "2.1.20" apply false
    kotlin("jvm") version "2.1.20" apply false
    kotlin("plugin.serialization") version "2.1.20" apply false
    kotlin("plugin.compose") version "2.1.20" apply false
    id("org.jetbrains.compose") version "1.8.0" apply false
    id("com.android.library") version "8.10.0" apply false
    id("com.android.application") version "8.10.0" apply false
    // Opt-in Android benchmark module only (see settings.gradle.kts).
    id("com.android.test") version "8.10.0" apply false
    kotlin("android") version "2.1.20" apply false
    id("com.vanniktech.maven.publish") version "0.31.0" apply false
    id("org.jetbrains.kotlinx.binary-compatibility-validator") version "0.17.0"
}

apiValidation {
    ignoredProjects += listOf("sample-app", "benchmarks")
    if (System.getenv("RELAY_ANDROID_BENCHMARK") == "1") {
        ignoredProjects += "android-benchmark"
    }
}

allprojects {
    group = "io.github.palindrom615.relay"
    version = "0.3.0"
    repositories {
        google()
        mavenCentral()
    }
}

subprojects {
    if (name != "sample-app" && name != "benchmarks" && name != "android-benchmark") {
        apply(plugin = "com.vanniktech.maven.publish")
        extensions.configure<com.vanniktech.maven.publish.MavenPublishBaseExtension>("mavenPublishing") {
            publishToMavenCentral(com.vanniktech.maven.publish.SonatypeHost.CENTRAL_PORTAL)
            if (System.getenv("SIGNING_KEY") != null || findProperty("signingInMemoryKey") != null) {
                signAllPublications()
            }
            coordinates(group.toString(), project.name, version.toString())
            pom {
                name.set("jetpack-compose-relay (${project.name})")
                description.set("Relay-compatible GraphQL client for Kotlin Multiplatform & Jetpack Compose.")
                inceptionYear.set("2026")
                url.set("https://github.com/palindrom615/jetpack-compose-relay")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }
                developers {
                    developer {
                        id.set("palindrom615")
                        name.set("palindrom615")
                        url.set("https://github.com/palindrom615")
                    }
                }
                scm {
                    url.set("https://github.com/palindrom615/jetpack-compose-relay")
                    connection.set("scm:git:git://github.com/palindrom615/jetpack-compose-relay.git")
                    developerConnection.set("scm:git:ssh://git@github.com/palindrom615/jetpack-compose-relay.git")
                }
            }
        }
    }
}
