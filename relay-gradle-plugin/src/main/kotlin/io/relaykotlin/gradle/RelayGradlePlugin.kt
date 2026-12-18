package io.relaykotlin.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project

class RelayGradlePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val extension = project.extensions.create("relay", RelayExtension::class.java)
        extension.artifactDirectory.convention(project.layout.projectDirectory.dir("__generated__"))
        extension.outputDirectory.convention(project.layout.buildDirectory.dir("generated/source/relay/kotlin"))

        val generateTask = project.tasks.register("generateRelayKotlin", GenerateRelayKotlinTask::class.java) { task ->
            task.group = "relay"
            task.description = "Generates type-safe Kotlin Relay operations and fragments from relay-compiler artifacts."
            task.packageName.set(extension.packageName)
            task.artifactDirectory.set(extension.artifactDirectory)
            task.outputDirectory.set(extension.outputDirectory)
            task.runRelayCompiler.set(extension.runRelayCompiler)
            task.compilerCommand.set(extension.compilerCommand)
        }

        // Wire generated task before Kotlin compilation tasks if Kotlin plugin is applied
        project.tasks.configureEach { task ->
            if (task.name.startsWith("compileKotlin") || task.name == "compileCommonMainKotlinMetadata") {
                task.dependsOn(generateTask)
            }
        }
    }
}
