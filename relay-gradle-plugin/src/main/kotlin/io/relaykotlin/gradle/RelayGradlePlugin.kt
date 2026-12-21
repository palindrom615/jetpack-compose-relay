package io.relaykotlin.gradle

import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.NamedDomainObjectProvider
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.RegularFile
import org.gradle.api.file.SourceDirectorySet
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.TaskProvider
import java.io.File
import java.io.Serializable
import java.lang.reflect.Proxy

public class RelayGradlePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val extension = project.extensions.create("relay", RelayExtension::class.java)
        extension.outputDirectory.convention(project.layout.buildDirectory.dir("generated/source/relay/kotlin"))
        // Convention (not a task-execution `project.projectDir` fallback)
        // so tasks never touch Project at execution time: configuration
        // cache compatible (loop5 L5-9).
        extension.compilerWorkingDirectory.convention(project.layout.projectDirectory)
        extension.compilerInputs.convention(defaultCompilerInputs(project, extension))
        val discoveredConfigFile = wireRelayConfigConventions(project, extension)

        val runCompilerTask = project.tasks.register(
            "runRelayCompiler",
            RunRelayCompilerTask::class.java,
        ) { task ->
            task.group = "relay"
            task.description =
                "Runs the official Meta relay-compiler to produce GraphQL artifacts."
            // Serializable Spec, not a lambda: configuration cache must
            // serialize the onlyIf condition (loop5 L5-9).
            task.onlyIf(RunRelayCompilerSpec())
            task.runRelayCompiler.set(extension.runRelayCompiler)
            task.compilerCommand.set(extension.compilerCommand)
            // Explicit DSL config wins; otherwise the auto-read discovered
            // relay.config.* is passed to the compiler explicitly (and
            // tracked as a task input even when it lives above the
            // compiler working directory). A package.json `relay` key is
            // not passed: the compiler finds that itself.
            task.compilerConfigFile.set(
                extension.compilerConfigFile.orElse(discoveredConfigFile),
            )
            task.schemaFile.set(extension.schemaFile)
            task.clientSchemaFiles.from(extension.clientSchemaFiles)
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
            task.scalarTypes.set(extension.scalarTypes)
            task.composeImmutable.set(extension.composeImmutable)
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
     * Relay config auto-read (loop6 L6-6): `schema` / `artifactDirectory`
     * / `schemaExtensions` from the relay-compiler config become the
     * conventions for `relay.schemaFile` / `relay.artifactDirectory` /
     * `relay.clientSchemaFiles`, so paths are declared once. Explicit
     * DSL values override (conventions lose to explicit values;
     * `clientSchemaFiles.from(...)` replaces the config list wholesale).
     *
     * The config is read through a [RelayConfigValueSource] so the
     * configuration cache tracks it — editing the config invalidates a
     * stored configuration instead of reusing stale conventions. The
     * transform lambdas below capture nothing (configuration-cache
     * serializable). Nothing here resolves the value source during
     * configuration: `help`/`clean`/IDE sync must not read — let alone
     * execute, with JS evaluation opted in — `relay.config.js` for a
     * build that runs no relay task (loop7 review). Non-fatal auto-read
     * warnings therefore surface from the convention transforms
     * themselves, when a relay task first resolves them
     * ([RelayConfigWarnings.logOnce] deduplicates). Returns the
     * discovered `relay.config.*` file (not a `package.json` `relay`
     * key) for explicit compiler invocation.
     */
    private fun wireRelayConfigConventions(
        project: Project,
        extension: RelayExtension,
    ): Provider<RegularFile> {
        val configValues = project.providers.of(RelayConfigValueSource::class.java) { spec ->
            spec.parameters.explicitConfigFile.set(extension.compilerConfigFile)
            spec.parameters.workingDirectory.set(extension.compilerWorkingDirectory)
            spec.parameters.enabled.set(extension.readRelayConfig)
            spec.parameters.evaluateJsConfig.set(extension.evaluateJsRelayConfig)
        }
        extension.schemaFile.convention(
            project.layout.file(
                configValues.map { values ->
                    RelayConfigWarnings.logOnce(values)
                    values.schemaPath?.let(::File)
                },
            ),
        )
        extension.artifactDirectory.convention(
            project.layout.dir(
                configValues.map { values ->
                    RelayConfigWarnings.logOnce(values)
                    values.artifactDirectoryPath?.let(::File)
                },
            ).orElse(project.layout.projectDirectory.dir("__generated__")),
        )
        extension.clientSchemaFiles.convention(
            configValues.map { values ->
                RelayConfigWarnings.logOnce(values)
                values.schemaExtensionPaths.map(::File)
            }.orElse(emptyList()),
        )
        return project.layout.file(
            configValues.map { values ->
                RelayConfigWarnings.logOnce(values)
                if (values.fromPackageJson) null else File(values.configFilePath)
            },
        )
    }

    /**
     * Convention for `relay.compilerInputs`: relay config
     * (json/js/cjs/mjs), package manifest and lockfiles (npm/yarn/pnpm;
     * compiler version pin), and document sources anywhere under the
     * compiler working directory (node_modules/build/.git/__generated__
     * excluded), so non-`src/` layouts are tracked (loop5 L5-2).
     *
     * Built only from lazy providers/file trees rooted at the extension
     * properties — no `project.provider {}` lambda capturing Project or
     * the extension, and no exclude-spec lambda — so the resulting task
     * input collection is configuration-cache serializable (loop5 L5-9).
     * The artifact directory is subtracted as a file tree so the
     * compiler's own output never invalidates its inputs, wherever the
     * user points it. Config/lockfile entries are tracked even while
     * missing, so creating one re-runs the compiler.
     */
    private fun defaultCompilerInputs(
        project: Project,
        extension: RelayExtension,
    ): FileCollection {
        val base = extension.compilerWorkingDirectory
        val configAndLockFiles = listOf(
            "relay.config.json", "relay.config.js", "relay.config.cjs",
            "relay.config.mjs", "package.json", "package-lock.json",
            "yarn.lock", "pnpm-lock.yaml",
        ).map { name -> base.file(name) }
        val documents = project.objects.fileTree().from(base).apply {
            include(
                "**/*.js", "**/*.jsx", "**/*.ts", "**/*.tsx",
                "**/*.graphql", "**/*.gql",
            )
            exclude(
                "**/node_modules/**", "**/build/**", "**/.git/**",
                "**/__generated__/**",
            )
        }
        val artifacts = project.objects.fileTree().from(extension.artifactDirectory)
        return project.files(configAndLockFiles, documents.minus(artifacts))
    }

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
        // Failures here used to be swallowed silently (loop8): the
        // build then compiled without the generated sources and the
        // only symptom was unresolved references to generated types.
        // Warn loudly with the manual wiring as the fallback.
        fun warn(cause: Throwable?) {
            project.logger.warn(
                "Relay-Kotlin: could not add the generated sources to the " +
                    "\"$sourceSetName\" Kotlin source set" +
                    (cause?.let { " (${it.javaClass.simpleName}: ${it.message})" } ?: "") +
                    "; generated Kotlin will not be compiled. Wire it manually, " +
                    "e.g. kotlin.sourceSets.getByName(\"$sourceSetName\")" +
                    ".kotlin.srcDir(tasks.named(\"generateRelayKotlin\")) " +
                    "with the output directory of that task.",
            )
        }
        val kotlinExt = project.extensions.findByName("kotlin")
        if (kotlinExt == null) {
            warn(null)
            return
        }
        runCatching {
            @Suppress("UNCHECKED_CAST")
            val sourceSets = kotlinExt.javaClass.getMethod("getSourceSets")
                .invoke(kotlinExt) as NamedDomainObjectContainer<Any>
            val provider = sourceSets.named(sourceSetName)
            val wired = configureProvider(provider) { sourceSet ->
                runCatching {
                    val kotlinSrcDirSet = sourceSet.javaClass.getMethod("getKotlin")
                        .invoke(sourceSet) as SourceDirectorySet
                    kotlinSrcDirSet.srcDir(generateTask.flatMap { it.outputDirectory })
                }.onFailure { warn(it) }
            }
            if (!wired) warn(null)
        }.onFailure { warn(it) }
    }

    private fun configureProvider(
        provider: NamedDomainObjectProvider<Any>,
        action: (Any) -> Unit,
    ): Boolean {
        // NamedDomainObjectProvider.configure(Action) via a dynamic proxy:
        // the provider's element type is a Kotlin-plugin class that is not
        // on this plugin's compile classpath.
        // Select configure(Action) specifically: the provider
        // implementation also has a Groovy configure(Closure) overload,
        // and picking that one (reflection order is unspecified) made
        // Proxy creation fail and silently skipped wiring (loop8).
        val configure = provider.javaClass.methods.firstOrNull {
            it.name == "configure" && it.parameterCount == 1 &&
                it.parameterTypes[0].name == "org.gradle.api.Action"
        } ?: return false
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
        return true
    }
}

/**
 * `onlyIf` condition for `runRelayCompiler`: run only when
 * `relay.runRelayCompiler` is true. A named [Serializable] [Spec] (not a
 * lambda) so the configuration cache can serialize it (loop5 L5-9); it
 * reads the task's own input property, capturing nothing.
 */
internal class RunRelayCompilerSpec : Spec<org.gradle.api.Task>, Serializable {
    override fun isSatisfiedBy(task: org.gradle.api.Task): Boolean =
        task is RunRelayCompilerTask && task.runRelayCompiler.get()
}
