plugins {
    kotlin("multiplatform") version "2.1.20" apply false
    kotlin("jvm") version "2.1.20" apply false
    kotlin("plugin.serialization") version "2.1.20" apply false
    kotlin("plugin.compose") version "2.1.20" apply false
    id("org.jetbrains.compose") version "1.8.0" apply false
}

allprojects {
    group = "io.relaykotlin"
    version = "0.1.0"
    repositories {
        google()
        mavenCentral()
    }
}

subprojects {
    if (name != "sample-app") {
        apply(plugin = "maven-publish")
        extensions.configure<PublishingExtension>("publishing") {
            publications.withType(MavenPublication::class.java).configureEach {
                pom {
                    name.set("jetpack-compose-relay (${project.name})")
                    description.set("Relay-compatible GraphQL client for Kotlin Multiplatform & Jetpack Compose.")
                    url.set("https://github.com/palindrom615/jetpack-compose-relay")
                    licenses {
                        license {
                            name.set("MIT License")
                            url.set("https://opensource.org/licenses/MIT")
                        }
                    }
                    scm {
                        url.set("https://github.com/palindrom615/jetpack-compose-relay")
                        connection.set("scm:git:git://github.com/palindrom615/jetpack-compose-relay.git")
                    }
                }
            }
        }
    }
}
