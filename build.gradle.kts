plugins {
    kotlin("multiplatform") version "2.1.20" apply false
    kotlin("jvm") version "2.1.20" apply false
    kotlin("plugin.serialization") version "2.1.20" apply false
    kotlin("plugin.compose") version "2.1.20" apply false
    id("org.jetbrains.compose") version "1.8.0" apply false
}

allprojects {
    group = "io.relaykotlin"
    version = "0.1.0-SNAPSHOT"
    repositories {
        google()
        mavenCentral()
    }
}

subprojects {
    if (name != "sample-app") {
        apply(plugin = "maven-publish")
    }
}
