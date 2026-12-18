pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "relay-kotlin"

include(
    ":relay-runtime",
    ":relay-compose",
    ":relay-network-okhttp",
    ":relay-compiler-adapter",
    ":relay-gradle-plugin",
    ":sample-app",
)
