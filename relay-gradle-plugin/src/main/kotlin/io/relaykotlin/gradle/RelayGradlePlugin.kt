package io.relaykotlin.gradle

import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.NamedDomainObjectProvider
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.SourceDirectorySet
import org.gradle.api.tasks.TaskProvider
import java.io.File
import java.lang.reflect.Proxy

public class RelayGradlePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val extension = project.extensions.create("relay", RelayExtension::class.java)
        extension.artifactDirectory.convention(project.layout.projectDirectory.dir("__generated__"))
        extension.outputDirectory.convention(project.layout.buildDirectory.dir("generated/source/relay/kotlin"))
        extension.compilerInputs.convention(defaultCompilerInputs(project, extension))

        val runCompilerTask = project.tasks.register(
            "runRelayCompiler",
            RunRelayCompilerTask::class.java,
        ) { task ->
            task.group = "relay"
            task.description =
                "Runs the official Meta relay-compiler to produce GraphQL artifacts."
            task.onlyIf { it is RunRelayCompilerTask && it.runRelayCompiler.get() }
            task.runRelayCompiler.set(extension.runRelayCompiler)
            task.compilerCommand.set(extension.compilerCommand)
            task.compilerConfigFile.set(extension.compilerConfigFile)
            task.schemaFile.set(extension.schemaFile)
            task.compilerInputs.from(extension.compilerInputs)
            task.compilerWorkingDirectory.set(extension.compilerWorkingDirectory)
            task.compilerTimeoutSeconds.set(extension.compilerTimeoutSeconds)
            task.artifactDirectory.set(extension.artifactDirectory)
        }

        val generateTask = project.tasks.register(
            "generateRelayKotlin",
            GenerateRelayKotlinTask::class.java,
        ) { task ->
            task.group = "relay"
            task.description =
                "Generates type-safe Kotlin Relay operations and fragments from relay-compiler artifacts."
            task.dependsOn(runCompilerTask)
            task.packageName.set(extension.packageName)
            task.artifactDirectory.set(extension.artifactDirectory)
            task.outputDirectory.set(extension.outputDirectory)
            task.schemaFile.set(extension.schemaFile)
            task.clientSchemaFiles.from(extension.clientSchemaFiles)
            task.resolverSourceFiles.from(extension.resolverSourceFiles)
        }

        // Wire the generated directory into Kotlin source sets:
        // - Kotlin Multiplatform: commonMain (covers Android/iOS/JVM targets)
        // - Kotlin JVM: main
        // - Kotlin Android (AGP + kotlin-android): main. AGP variant source
        //   registration is not used because the plugin has no AGP compile
        //   dependency; the kotlin-android `main` source set feeds every
        //   variant compilation, and the compile-task dependency below
        //   orders generation before compilation.
        project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            wireKotlinSourceSet(project, "commonMain", generateTask)
        }
        project.pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
            wireKotlinSourceSet(project, "main", generateTask)
        }
        project.pluginManager.withPlugin("org.jetbrains.kotlin.android") {
            wireKotlinSourceSet(project, "main", generateTask)
        }

        // Generation must precede every Kotlin compilation, including
        // Android variant tasks (compileDebugKotlin, compileReleaseKotlin)
        // and KMP metadata compilations, whose names do not start with
        // "compileKotlin".
        project.tasks.configureEach { task ->
            if (task.name.startsWith("compile") && task.name.contains("Kotlin")) {
                task.dependsOn(generateTask)
            }
        }
    }

    /**
     * Convention for `relay.compilerInputs`: relay config, package
     * manifest/lockfile (compiler version pin), and document sources under
     * `src/` of the compiler working directory. Evaluated lazily at input
     * snapshot time so user configuration of the working/artifact
     * directories is honored; the artifact directory is excluded so the
     * compiler's own output never invalidates its inputs.
     */
    private fun defaultCompilerInputs(
        project: Project,
        extension: RelayExtension,
    ): org.gradle.api.file.FileCollection = project.files(
        project.provider {
            val base = extension.compilerWorkingDirectory.orNull?.asFile ?: project.projectDir
            val artifactDir = extension.artifactDirectory.orNull?.asFile
            val inputs = mutableListOf<Any>()
            for (name in listOf("relay.config.json", "package.json", "package-lock.json")) {
                val file = File(base, name)
                if (file.isFile) inputs.add(file)
            }
            val srcDir = File(base, "src")
            if (srcDir.isDirectory) {
                inputs.add(
                    project.fileTree(srcDir) { tree ->
                        tree.include("**/*.js", "**/*.ts", "**/*.tsx", "**/*.graphql")
                        tree.exclude("**/__generated__/**")
                        if (artifactDir != null) {
                            val artifactPath = artifactDir.absolutePath
                            tree.exclude { element ->
                                element.file.absolutePath == artifactPath ||
                                    element.file.absolutePath.startsWith(artifactPath + File.separator)
                            }
                        }
                    },
                )
            }
            inputs
        },
    )

    /**
     * Adds the generated output directory to the named Kotlin source set.
     * Reflection is used because the plugin deliberately has no compile
     * dependency on the Kotlin Gradle plugin or AGP; the `named(...).configure`
     * form also handles source sets created after this plugin is applied.
     */
    private fun wireKotlinSourceSet(
        project: Project,
        sourceSetName: String,
        generateTask: TaskProvider<GenerateRelayKotlinTask>,
    ) {
        val kotlinExt = project.extensions.findByName("kotlin") ?: return
        runCatching {
            @Suppress("UNCHECKED_CAST")
            val sourceSets = kotlinExt.javaClass.getMethod("getSourceSets")
                .invoke(kotlinExt) as NamedDomainObjectContainer<Any>
            val provider = sourceSets.named(sourceSetName)
            configureProvider(provider) { sourceSet ->
                val kotlinSrcDirSet = sourceSet.javaClass.getMethod("getKotlin")
                    .invoke(sourceSet) as SourceDirectorySet
                kotlinSrcDirSet.srcDir(generateTask.flatMap { it.outputDirectory })
            }
        }
    }

    private fun configureProvider(
        provider: NamedDomainObjectProvider<Any>,
        action: (Any) -> Unit,
    ) {
        // NamedDomainObjectProvider.configure(Action) via a dynamic proxy:
        // the provider's element type is a Kotlin-plugin class that is not
        // on this plugin's compile classpath.
        val configure = provider.javaClass.methods.firstOrNull {
            it.name == "configure" && it.parameterCount == 1
        } ?: return
        val actionType = configure.parameterTypes[0]
        val proxy = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(actionType),
        ) { _, method, args ->
            if (method.name == "execute" && args != null && args.isNotEmpty()) {
                action(args[0])
            }
            null
        }
        configure.invoke(provider, proxy)
    }
}
