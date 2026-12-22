package io.github.palindrom615.relay.gradle

import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.NamedDomainObjectProvider
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.file.SourceDirectorySet
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.tasks.TaskProvider
import java.io.File
import java.lang.reflect.Proxy

/**
 * Relay Kotlin Gradle plugin (loop9): one task,
 * `generateRelayKotlin`, runs the Relay compiler fork
 * (`@palindrom615/relay-compiler`, Kotlin language target) — or
 * syncs pre-generated `.graphql.kt` artifacts when
 * `relay.runRelayCompiler` is false — into
 * `relay.outputDirectory`, which is wired into Kotlin source sets.
 * The old `runRelayCompiler` task and the Kotlin-side codegen
 * (relay-compiler-adapter) are gone; the fork compiler emits Kotlin
 * directly.
 */
public class RelayGradlePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val extension = project.extensions.create("relay", RelayExtension::class.java)
        extension.outputDirectory.convention(
            project.layout.buildDirectory.dir("generated/source/relay/kotlin"),
        )
        // Convention (not a task-execution `project.projectDir`
        // fallback) so tasks never touch Project at execution time:
        // configuration cache compatible (loop5 L5-9).
        extension.compilerWorkingDirectory.convention(project.layout.projectDirectory)
        extension.compilerInputs.convention(defaultCompilerInputs(project, extension))
        val discoveredConfigFile = wireRelayConfigConventions(project, extension)

        val generateTask = project.tasks.register(
            "generateRelayKotlin",
            GenerateRelayKotlinTask::class.java,
        ) { task ->
            task.group = "relay"
            task.description =
                "Runs the Kotlin Relay compiler fork to generate .graphql.kt " +
                    "artifacts (or syncs pre-generated artifacts when " +
                    "relay.runRelayCompiler is false)."
            task.runRelayCompiler.set(extension.runRelayCompiler)
            task.packageName.set(extension.packageName)
            task.compilerCommand.set(extension.compilerCommand)
            task.compilerBinary.set(extension.compilerBinary)
            // Environment fallback for the fork binary, tracked by
            // the configuration cache via the provider.
            task.compilerBinaryEnv.set(
                project.providers.environmentVariable("RELAY_COMPILER_BINARY"),
            )
            // Explicit DSL config wins; otherwise the discovered
            // relay.config.* / package.json is passed explicitly
            // (and tracked as a task input even when it lives above
            // the compiler working directory).
            task.compilerConfigFile.set(
                extension.compilerConfigFile.orElse(discoveredConfigFile),
            )
            task.schemaFile.set(extension.schemaFile)
            task.clientSchemaFiles.from(extension.clientSchemaFiles)
            task.compilerInputs.from(extension.compilerInputs)
            // The persisted query manifest is read and rewritten by
            // the compiler: track it as an input so deleting/editing
            // it re-runs the compiler (the task recreates a missing
            // manifest as {} before invoking the compiler). Via a
            // value source yielding the file only when it exists:
            // adding the RegularFileProperty itself to the collection
            // makes input fingerprinting throw MissingValueException
            // for every project without a local persistConfig, and
            // @InputFile on the task property fails validation when
            // the manifest is configured but not created yet.
            task.compilerInputs.from(
                project.providers.of(PersistedManifestValueSource::class.java) { spec ->
                    spec.parameters.manifestFile.set(
                        extension.persistedQueryManifestFile,
                    )
                },
            )
            task.persistedQueryManifestFile.set(extension.persistedQueryManifestFile)
            // Pre-generated artifacts are inputs only when the
            // compiler does not run. With the compiler on (JS-config
            // path) they are the compiler's own output, and tracking
            // them made the build after every artifact change re-run
            // the compiler instead of being UP-TO-DATE.
            task.preGeneratedArtifacts.from(
                project.providers.of(PreGeneratedArtifactsValueSource::class.java) { spec ->
                    spec.parameters.runRelayCompiler.set(extension.runRelayCompiler)
                    spec.parameters.artifactDirectory.set(extension.artifactDirectory)
                    spec.parameters.outputDirectory.set(extension.outputDirectory)
                },
            )
            task.evaluateJsRelayConfig.set(
                extension.evaluateJsRelayConfig.orElse(false),
            )
            task.compilerWorkingDirectory.set(extension.compilerWorkingDirectory)
            task.artifactDirectory.set(extension.artifactDirectory)
            task.mergedConfigFile.set(
                project.layout.buildDirectory.file(
                    "generated/source/relay/relay.config.json",
                ),
            )
            task.compilerTimeoutSeconds.set(extension.compilerTimeoutSeconds)
            task.outputDirectory.set(extension.outputDirectory)
        }

        // Wire the generated directory into Kotlin source sets:
        // - Kotlin Multiplatform: commonMain (covers Android/iOS/JVM)
        // - Kotlin JVM: main
        // - Kotlin Android (AGP + kotlin-android): main. AGP variant
        //   source registration is not used because the plugin has
        //   no AGP compile dependency; the kotlin-android `main`
        //   source set feeds every variant compilation, and the
        //   compile-task dependency below orders generation before
        //   compilation.
        project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            wireKotlinSourceSet(project, "commonMain", generateTask)
        }
        project.pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
            wireKotlinSourceSet(project, "main", generateTask)
        }
        project.pluginManager.withPlugin("org.jetbrains.kotlin.android") {
            wireKotlinSourceSet(project, "main", generateTask)
        }

        // Generation must precede every Kotlin compilation,
        // including Android variant tasks (compileDebugKotlin,
        // compileReleaseKotlin) and KMP metadata compilations,
        // whose names do not start with "compileKotlin".
        project.tasks.configureEach { task ->
            if (task.name.startsWith("compile") && task.name.contains("Kotlin")) {
                task.dependsOn(generateTask)
            }
        }
    }

    /**
     * Relay config auto-read (loop6 L6-6): `schema` /
     * `artifactDirectory` / `schemaExtensions` from the
     * relay-compiler config become the conventions for
     * `relay.schemaFile` / `relay.artifactDirectory` /
     * `relay.clientSchemaFiles`, so paths are declared once.
     * Explicit DSL values override (conventions lose to explicit
     * values; `clientSchemaFiles.from(...)` replaces the config
     * list wholesale). `relay.readRelayConfig=false` disables the
     * conventions, but the config file is still located for the
     * compiler task's merged/validated config (loop9).
     *
     * The config is read through a [RelayConfigValueSource] so the
     * configuration cache tracks it — editing the config
     * invalidates a stored configuration instead of reusing stale
     * conventions. The transform lambdas below capture nothing
     * (configuration-cache serializable). Nothing here resolves the
     * value source during configuration: `help`/`clean`/IDE sync
     * must not read — let alone execute, with JS evaluation opted
     * in — `relay.config.js` for a build that runs no relay task
     * (loop7 review). Non-fatal auto-read warnings therefore
     * surface from the convention transforms themselves, when a
     * relay task first resolves them ([RelayConfigWarnings.logOnce]
     * deduplicates). Returns the discovered config file (including
     * a `package.json` `relay` key, which the task merges like a
     * JSON config).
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
                    if (values.autoReadEnabled) values.schemaPath?.let(::File) else null
                },
            ),
        )
        extension.artifactDirectory.convention(
            project.layout.dir(
                configValues.map { values ->
                    RelayConfigWarnings.logOnce(values)
                    if (values.autoReadEnabled) {
                        values.artifactDirectoryPath?.let(::File)
                    } else {
                        null
                    }
                },
            ).orElse(project.layout.projectDirectory.dir("__generated__")),
        )
        extension.clientSchemaFiles.convention(
            configValues.map { values ->
                RelayConfigWarnings.logOnce(values)
                if (values.autoReadEnabled) {
                    values.schemaExtensionPaths.map(::File)
                } else {
                    emptyList()
                }
            }.orElse(emptyList()),
        )
        extension.persistedQueryManifestFile.convention(
            project.layout.file(
                configValues.map { values ->
                    RelayConfigWarnings.logOnce(values)
                    if (values.autoReadEnabled) {
                        values.persistManifestPath?.let(::File)
                    } else {
                        null
                    }
                },
            ),
        )
        return project.layout.file(
            configValues.map { values ->
                RelayConfigWarnings.logOnce(values)
                File(values.configFilePath)
            },
        )
    }

    /**
     * Convention for `relay.compilerInputs`: relay config
     * (json/js/cjs/mjs), package manifest and lockfiles (npm/yarn/
     * pnpm; compiler version pin), and document sources anywhere
     * under the compiler working directory (node_modules/build/
     * .git/__generated__ excluded), so non-`src/` layouts are
     * tracked (loop5 L5-2). Kotlin sources are included (loop9):
     * the fork extracts `graphql("""...""")` documents from `.kt`
     * files. The artifact and output directories are subtracted as
     * file trees so generated `.graphql.kt` never invalidates the
     * compiler's own inputs, wherever the user points them.
     * Config/lockfile entries are tracked even while missing, so
     * creating one re-runs the compiler.
     *
     * Built only from lazy providers/file trees rooted at the
     * extension properties — no `project.provider {}` lambda
     * capturing Project or the extension, and no exclude-spec
     * lambda — so the resulting task input collection is
     * configuration-cache serializable (loop5 L5-9).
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
                "**/*.kt", "**/*.kts",
                "**/*.graphql", "**/*.gql",
            )
            exclude(
                "**/node_modules/**", "**/build/**", "**/.git/**",
                "**/__generated__/**", "**/__generated_kotlin__/**",
            )
        }
        val artifacts = project.objects.fileTree().from(extension.artifactDirectory)
        val outputs = project.objects.fileTree().from(extension.outputDirectory)
        return project.files(
            configAndLockFiles,
            documents.minus(artifacts).minus(outputs),
        )
    }

    /**
     * Adds the generated output directory to the named Kotlin
     * source set. Reflection is used because the plugin deliberately
     * has no compile dependency on the Kotlin Gradle plugin or AGP;
     * the `named(...).configure` form also handles source sets
     * created after this plugin is applied.
     */
    private fun wireKotlinSourceSet(
        project: Project,
        sourceSetName: String,
        generateTask: TaskProvider<GenerateRelayKotlinTask>,
    ) {
        // Failures here used to be swallowed silently (loop8): the
        // build then compiled without the generated sources and the
        // only symptom was unresolved references to generated
        // types. Warn loudly with the manual wiring as the fallback.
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
        // NamedDomainObjectProvider.configure(Action) via a dynamic
        // proxy: the provider's element type is a Kotlin-plugin
        // class that is not on this plugin's compile classpath.
        // Select configure(Action) specifically: the provider
        // implementation also has a Groovy configure(Closure)
        // overload, and picking that one (reflection order is
        // unspecified) made Proxy creation fail and silently skipped
        // wiring (loop8).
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
 * Pre-generated artifacts tracked as task inputs — but only when
 * `relay.runRelayCompiler` is false, i.e. the task syncs committed
 * `.graphql.kt` artifacts and editing one must re-run the sync.
 * With the compiler on, the artifact directory holds the compiler's
 * own output (JS-config path); tracking it as an input made the
 * build after every artifact change re-run the compiler instead of
 * being UP-TO-DATE. A [ValueSource] so the configuration cache
 * tracks the parameters and re-obtains the file list on reuse
 * instead of freezing it at store time.
 */
internal abstract class PreGeneratedArtifactsValueSource :
    ValueSource<List<File>, PreGeneratedArtifactsValueSource.Parameters> {

    internal interface Parameters : ValueSourceParameters {
        val runRelayCompiler: Property<Boolean>
        val artifactDirectory: DirectoryProperty
        val outputDirectory: DirectoryProperty
    }

    override fun obtain(): List<File> {
        if (parameters.runRelayCompiler.getOrElse(true)) return emptyList()
        val artifactDir = parameters.artifactDirectory.orNull?.asFile
            ?: return emptyList()
        if (!artifactDir.isDirectory) return emptyList()
        val outputPath = parameters.outputDirectory.orNull?.asFile
            ?.canonicalFile?.path
        return artifactDir.walkTopDown()
            .filter { file ->
                file.isFile &&
                    (file.name.endsWith(".graphql.kt") ||
                        file.name == "RelaySchemaTypes.kt") &&
                    (outputPath == null ||
                        !file.canonicalFile.path.startsWith(
                            outputPath + File.separator,
                        ))
            }
            .sortedBy { it.path }
            .toList()
    }
}

/**
 * The persisted-query manifest as a compiler input, yielded only
 * when the file exists. See the wiring in [RelayGradlePlugin] for
 * why neither the RegularFileProperty itself nor @InputFile works:
 * the property has no value without a local persistConfig, and the
 * file does not exist yet on the first run with one.
 */
internal abstract class PersistedManifestValueSource :
    ValueSource<List<File>, PersistedManifestValueSource.Parameters> {

    internal interface Parameters : ValueSourceParameters {
        val manifestFile: RegularFileProperty
    }

    override fun obtain(): List<File> {
        val file = parameters.manifestFile.orNull?.asFile ?: return emptyList()
        return if (file.isFile) listOf(file) else emptyList()
    }
}
