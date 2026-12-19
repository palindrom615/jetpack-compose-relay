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
            task.schemaFile.set(extension.schemaFile)
            task.runRelayCompiler.set(extension.runRelayCompiler)
            task.compilerCommand.set(extension.compilerCommand)
            task.compilerConfigFile.set(extension.compilerConfigFile)
            task.compilerWorkingDirectory.set(extension.compilerWorkingDirectory)
            task.compilerTimeoutSeconds.set(extension.compilerTimeoutSeconds)
        }

        // Wire generated directory into Kotlin source sets (commonMain for KMP, main for Kotlin JVM)
        project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            wireKotlinSourceSet(project, "commonMain", generateTask)
        }
        project.pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
            wireKotlinSourceSet(project, "main", generateTask)
        }

        // Wire generated task before Kotlin compilation tasks if Kotlin plugin is applied
        project.tasks.configureEach { task ->
            if (task.name.startsWith("compileKotlin") || task.name == "compileCommonMainKotlinMetadata") {
                task.dependsOn(generateTask)
            }
        }
    }

    private fun wireKotlinSourceSet(
        project: Project,
        sourceSetName: String,
        generateTask: org.gradle.api.tasks.TaskProvider<GenerateRelayKotlinTask>,
    ) {
        val kotlinExt = project.extensions.findByName("kotlin") ?: return
        runCatching {
            val sourceSets = kotlinExt.javaClass.getMethod("getSourceSets").invoke(kotlinExt) as org.gradle.api.NamedDomainObjectContainer<*>
            val ss = sourceSets.findByName(sourceSetName) ?: return
            val kotlinSrcDirSet = ss.javaClass.getMethod("getKotlin").invoke(ss) as org.gradle.api.file.SourceDirectorySet
            kotlinSrcDirSet.srcDir(generateTask.flatMap { it.outputDirectory })
        }
    }
}
