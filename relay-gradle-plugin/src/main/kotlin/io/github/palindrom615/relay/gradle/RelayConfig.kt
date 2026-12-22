package io.github.palindrom615.relay.gradle

import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.logging.Logging
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import java.io.File
import java.io.Serializable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Values auto-read from the project's relay-compiler configuration
 * (loop6 L6-6), so schema/artifact/client-schema paths are declared once
 * in `relay.config.*` instead of being duplicated in the Gradle DSL.
 * Paths are absolute, resolved against the config file's directory
 * (relay-compiler resolves config-relative paths the same way).
 * Explicit Gradle DSL values always override these: they are wired as
 * property *conventions*, never as explicit values.
 *
 * [srcPath] is parsed for completeness/diagnostics but not wired into
 * the DSL: `compilerInputs` already tracks document sources under the
 * working directory. [language]/[kotlinPackage] drive the compiler
 * task's config handling (loop9): JSON configs are merged with
 * `language: "kotlin"` + `kotlinPackage` overrides, JS configs are
 * validated against them. [autoReadEnabled] records
 * `relay.readRelayConfig`: the config is always located and parsed
 * (the compiler task needs it to build/validate the effective
 * config), but schema/artifact/client-schema conventions are only
 * wired when auto-read is enabled. [multiProject] marks a
 * `projects: { ... }` config, which neither auto-read nor the
 * merged-config path can resolve to a single project.
 */
internal data class RelayConfigValues(
    val configFilePath: String,
    /** True when the config came from a `relay` key in `package.json`. */
    val fromPackageJson: Boolean,
    val schemaPath: String?,
    val artifactDirectoryPath: String?,
    val schemaExtensionPaths: List<String>,
    val srcPath: String?,
    val language: String?,
    val kotlinPackage: String?,
    /**
     * Local `persistConfig.file` (persisted query manifest, id -> text
     * JSON object the compiler reads and rewrites), absolute; null for
     * remote `persistConfig` or none. The compiler rejects a local
     * persistConfig whose file does not exist yet, so the task creates
     * the empty manifest before invoking it.
     */
    val persistManifestPath: String? = null,
    /** Remote `persistConfig.url`; null for local persistConfig or none. */
    val persistRemoteUrl: String? = null,
    /**
     * `persistConfig.include_query_text` (local) / `includeQueryText`
     * (remote): whether artifacts keep `params.text` next to the
     * persisted `params.id`. Null when no persistConfig is declared.
     */
    val persistIncludeQueryText: Boolean? = null,
    val multiProject: Boolean = false,
    val autoReadEnabled: Boolean = true,
    /** Non-fatal problems (dynamic JS values, multi-project config, ...). */
    val warnings: List<String>,
) : Serializable

/**
 * Surfaces [RelayConfigValues.warnings] when the auto-read conventions
 * are first resolved (task-graph / input snapshotting for a relay
 * task), instead of resolving the value source in `afterEvaluate`.
 * Resolving during configuration made `help`/`clean`/IDE sync read —
 * and, with JS evaluation enabled, execute — `relay.config.js` for
 * builds that never run a relay task (loop7 review). The plugin only
 * ever queries the conventions through lazy provider transforms, so
 * warning emission rides those transforms; [logOnce] deduplicates
 * across the several convention providers (and repeated resolutions
 * in one daemon) by config path + warning text.
 */
internal object RelayConfigWarnings {
    private val logged: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun logOnce(values: RelayConfigValues) {
        if (values.warnings.isEmpty()) return
        val key = values.configFilePath + "\n" + values.warnings.joinToString("\n")
        if (!logged.add(key)) return
        val logger = Logging.getLogger(RelayConfigWarnings::class.java)
        values.warnings.forEach { warning -> logger.warn(warning) }
    }
}

/**
 * Reads the relay config as a Gradle [ValueSource] so the configuration
 * cache tracks it: editing/creating/removing the config file changes
 * [obtain]'s result and invalidates a stored configuration instead of
 * silently reusing stale schema/artifact conventions (loop5 L5-9
 * configuration-cache compatibility is preserved).
 */
internal abstract class RelayConfigValueSource :
    ValueSource<RelayConfigValues, RelayConfigValueSource.Parameters> {

    internal interface Parameters : ValueSourceParameters {
        /** `relay.compilerConfigFile` when the user set it explicitly. */
        val explicitConfigFile: RegularFileProperty

        /** `relay.compilerWorkingDirectory`; discovery searches upward from here. */
        val workingDirectory: DirectoryProperty

        /**
         * `relay.readRelayConfig`: false disables wiring parsed paths
         * as DSL conventions, but the config is still located/parsed
         * for the compiler task's merged/validated config (loop9).
         */
        val enabled: Property<Boolean>

        /**
         * `relay.evaluateJsRelayConfig`: explicit opt-in only. True =
         * evaluate a JS config with node when the auto-read conventions
         * are resolved (i.e. for a relay task, never during
         * configuration of unrelated tasks such as `help`/`clean` or
         * IDE sync); false/unset = never execute the config, literal
         * extraction only. There is deliberately no
         * "evaluate when the compiler runs" default: the value source
         * is resolved while snapshotting task inputs, before the
         * compiler task's `onlyIf`/up-to-date state is known, so such
         * a default would execute the config for builds that never run
         * relay-compiler (loop7 review).
         */
        val evaluateJsConfig: Property<Boolean>
    }

    private fun shouldEvaluateJs(): Boolean =
        parameters.evaluateJsConfig.getOrElse(false)

    override fun obtain(): RelayConfigValues? {
        // Loop9: the config is located and parsed even when
        // readRelayConfig is false — the compiler task needs the base
        // config to merge `language: "kotlin"` / `kotlinPackage` /
        // `artifactDirectory` overrides into (JSON) or to validate
        // them (JS). readRelayConfig=false only disables wiring the
        // parsed paths as DSL conventions (see autoReadEnabled).
        // JS evaluation still requires the evaluateJsRelayConfig
        // opt-in, so locating the config never executes it by default.
        val autoRead = parameters.enabled.getOrElse(true)
        val explicit = parameters.explicitConfigFile.orNull?.asFile
        if (explicit != null) {
            if (!explicit.isFile) {
                throw GradleException(
                    "Relay-Kotlin: relay.compilerConfigFile does not exist: " +
                        "${explicit.path}. Fix the path, or unset it to let " +
                        "the plugin discover relay.config.* upward from " +
                        "relay.compilerWorkingDirectory.",
                )
            }
            return RelayConfigParser.parse(explicit, evaluateJs = shouldEvaluateJs())
                .copy(autoReadEnabled = autoRead)
        }
        val start = parameters.workingDirectory.orNull?.asFile ?: return null
        val discovered = RelayConfigParser.discover(start) ?: return null
        return RelayConfigParser.parse(discovered, evaluateJs = shouldEvaluateJs())
            .copy(autoReadEnabled = autoRead)
    }
}

/**
 * Parser for relay-compiler configuration files.
 *
 * - `relay.config.json` and the `relay` key of `package.json`: parsed
 *   fully as JSON. Invalid JSON fails fast (relay-compiler would reject
 *   it too), with the `readRelayConfig` opt-out named in the message.
 * - `relay.config.js` / `.cjs` / `.mjs` (loop7): only when evaluation
 *   is explicitly opted into (`relay.evaluateJsRelayConfig.set(true)`;
 *   unset/false never executes the config), the config is loaded once
 *   with node — the same
 *   thing relay-compiler does — in a child process with a timeout, and
 *   only the auto-read fields are read back as JSON. Dynamic
 *   values (variables, spreads, `path.join(__dirname, ...)`, function
 *   calls, `process.env`) therefore resolve exactly as the compiler
 *   sees them. If node is missing, the config throws, or evaluation
 *   times out, parsing falls back to literal extraction (plain
 *   string/array literals only) plus a warning naming the failure;
 *   the build does not fail. With evaluation disabled, literal
 *   extraction is used directly and dynamic values are skipped with
 *   a warning. Note: files/environment the config reads are not
 *   tracked by the configuration cache (only the config file itself
 *   is, via the value source), so a config whose output depends on
 *   mutable external state can serve stale conventions until the
 *   config file changes or the cache is discarded.
 * - Multi-project configs (`projects: { ... }`): auto-read is skipped
 *   with a warning, because which project's paths apply cannot be known
 *   from the Gradle side. Declare the paths in the DSL (or point
 *   `compilerConfigFile` at a single-project config).
 */
internal object RelayConfigParser {

    private val CONFIG_FILE_NAMES = listOf(
        "relay.config.json", "relay.config.js", "relay.config.cjs", "relay.config.mjs",
    )

    /**
     * Searches [startDir] and its ancestors (like relay-compiler) for
     * `relay.config.json`/`.js`/`.cjs`/`.mjs`, then a `package.json`
     * carrying a top-level `relay` object, in that order per directory.
     */
    fun discover(startDir: File): File? {
        var dir: File? = startDir.absoluteFile
        while (dir != null) {
            for (name in CONFIG_FILE_NAMES) {
                val candidate = File(dir, name)
                if (candidate.isFile) return candidate
            }
            val packageJson = File(dir, "package.json")
            if (packageJson.isFile && hasRelayKey(packageJson)) return packageJson
            dir = dir.parentFile
        }
        return null
    }

    private fun hasRelayKey(packageJson: File): Boolean = try {
        val root = JsonParser(packageJson.readText()).parse() as? Map<*, *>
        root?.get("relay") is Map<*, *>
    } catch (e: Exception) {
        // An unparseable package.json is not ours to fail on during
        // discovery; relay-compiler/npm will report it. Only an explicit
        // compilerConfigFile pointing at it fails fast (see parse()).
        false
    }

    fun parse(
        configFile: File,
        evaluateJs: Boolean = false,
        nodeExecutable: String = "node",
        evaluateTimeoutMs: Long = DEFAULT_EVALUATE_TIMEOUT_MS,
    ): RelayConfigValues {
        val baseDir = configFile.absoluteFile.parentFile
        val text = configFile.readText()
        return when {
            configFile.name == "package.json" -> {
                val root = parseJsonObject(text, configFile)
                val relay = root["relay"] as? Map<*, *>
                    ?: throw GradleException(
                        "Relay-Kotlin: ${configFile.path} has no top-level \"relay\" object; " +
                            "point relay.compilerConfigFile at a relay.config file instead.",
                    )
                fromJsonObject(relay, configFile, baseDir, fromPackageJson = true)
            }
            configFile.name.endsWith(".json") ->
                fromJsonObject(parseJsonObject(text, configFile), configFile, baseDir, false)
            else -> fromJsConfig(
                text, configFile, baseDir, evaluateJs, nodeExecutable, evaluateTimeoutMs,
            )
        }
    }

    private fun parseJsonObject(text: String, configFile: File): Map<*, *> {
        val parsed = try {
            JsonParser(text).parse()
        } catch (e: IllegalArgumentException) {
            throw GradleException(
                "Relay-Kotlin: could not parse ${configFile.path} as JSON (${e.message}). " +
                    "Fix the config (the plugin merges language/kotlinPackage/" +
                    "artifactDirectory overrides into it before invoking the " +
                    "Kotlin relay-compiler fork).",
                e,
            )
        }
        return parsed as? Map<*, *> ?: throw GradleException(
            "Relay-Kotlin: ${configFile.path} must contain a JSON object at the top level.",
        )
    }

    private fun fromJsonObject(
        obj: Map<*, *>,
        configFile: File,
        baseDir: File,
        fromPackageJson: Boolean,
    ): RelayConfigValues {
        val warnings = mutableListOf<String>()
        if (obj["projects"] is Map<*, *>) {
            warnings += multiProjectWarning(configFile)
            return RelayConfigValues(
                configFilePath = configFile.absolutePath,
                fromPackageJson = fromPackageJson,
                schemaPath = null,
                artifactDirectoryPath = null,
                schemaExtensionPaths = emptyList(),
                srcPath = null,
                language = null,
                kotlinPackage = null,
                multiProject = true,
                warnings = warnings,
            )
        }
        fun stringField(name: String): String? = when (val value = obj[name]) {
            null -> null
            is String -> value
            else -> {
                warnings += "Relay-Kotlin: \"$name\" in ${configFile.path} is not a string; " +
                    "ignoring it for Gradle auto-read (declare the path in the relay {} DSL)."
                null
            }
        }
        val schemaExtensions = when (val value = obj["schemaExtensions"]) {
            null -> emptyList()
            is List<*> -> value.mapNotNull { entry ->
                (entry as? String) ?: run {
                    warnings += "Relay-Kotlin: non-string entry in \"schemaExtensions\" in " +
                        "${configFile.path}; ignoring it for Gradle auto-read."
                    null
                }
            }
            else -> {
                warnings += "Relay-Kotlin: \"schemaExtensions\" in ${configFile.path} is not " +
                    "an array; ignoring it for Gradle auto-read."
                emptyList()
            }
        }
        val persist = persistConfigValues(obj["persistConfig"], configFile, baseDir, warnings)
        return RelayConfigValues(
            configFilePath = configFile.absolutePath,
            fromPackageJson = fromPackageJson,
            schemaPath = stringField("schema")?.let { resolve(baseDir, it) },
            artifactDirectoryPath = stringField("artifactDirectory")?.let { resolve(baseDir, it) },
            schemaExtensionPaths = schemaExtensions.map { resolve(baseDir, it) },
            srcPath = stringField("src")?.let { resolve(baseDir, it) },
            language = stringField("language"),
            kotlinPackage = stringField("kotlinPackage"),
            persistManifestPath = persist.manifestPath,
            persistRemoteUrl = persist.remoteUrl,
            persistIncludeQueryText = persist.includeQueryText,
            warnings = warnings,
        )
    }

    private class PersistConfigValues(
        val manifestPath: String?,
        val remoteUrl: String?,
        val includeQueryText: Boolean?,
    )

    /**
     * `persistConfig` as relay-compiler defines it (untagged union):
     * local `{ file, algorithm?, include_query_text? }` — note the
     * snake_case key — writes the id -> text manifest file; remote
     * `{ url, params?, headers?, concurrency?, includeQueryText? }`
     * POSTs each document (`text` form parameter plus `params`) and
     * writes no file. Anything else is warned about, not guessed: the
     * compiler itself rejects it, and auto-read must not invent a
     * manifest path.
     */
    private fun persistConfigValues(
        raw: Any?,
        configFile: File,
        baseDir: File,
        warnings: MutableList<String>,
    ): PersistConfigValues {
        if (raw == null) return PersistConfigValues(null, null, null)
        val persist = raw as? Map<*, *> ?: run {
            warnings += "Relay-Kotlin: \"persistConfig\" in ${configFile.path} is not " +
                "an object; ignoring it for Gradle auto-read (relay-compiler " +
                "will reject the config)."
            return PersistConfigValues(null, null, null)
        }
        val file = persist["file"] as? String
        val url = persist["url"] as? String
        // Local spells it include_query_text, remote includeQueryText.
        val includeQueryText =
            (persist["include_query_text"] as? Boolean)
                ?: (persist["includeQueryText"] as? Boolean)
                ?: false
        return when {
            file != null && url == null -> PersistConfigValues(
                manifestPath = resolve(baseDir, file),
                remoteUrl = null,
                includeQueryText = includeQueryText,
            )
            url != null && file == null -> PersistConfigValues(
                manifestPath = null,
                remoteUrl = url,
                includeQueryText = includeQueryText,
            )
            else -> {
                warnings += "Relay-Kotlin: \"persistConfig\" in ${configFile.path} " +
                    "declares neither a local \"file\" nor a remote \"url\" " +
                    "(or both); ignoring it for Gradle auto-read " +
                    "(relay-compiler will reject the config)."
                PersistConfigValues(null, null, null)
            }
        }
    }


    const val DEFAULT_EVALUATE_TIMEOUT_MS: Long = 10_000

    /**
     * JS config entry point: evaluate with node when [evaluateJs],
     * falling back to literal extraction ([fromJsSource]) with a
     * warning on any evaluation failure (node missing, config throws,
     * timeout, unparseable output). A successfully evaluated config is
     * authoritative — literal extraction is not merged in.
     */
    private fun fromJsConfig(
        text: String,
        configFile: File,
        baseDir: File,
        evaluateJs: Boolean,
        nodeExecutable: String,
        evaluateTimeoutMs: Long,
    ): RelayConfigValues {
        if (!evaluateJs) return fromJsSource(text, configFile, baseDir)
        val evaluated = try {
            evaluateWithNode(configFile, nodeExecutable, evaluateTimeoutMs)
        } catch (e: Exception) {
            val fallback = fromJsSource(text, configFile, baseDir)
            return fallback.copy(
                warnings = listOf(evaluationFailureWarning(configFile, e)) + fallback.warnings,
            )
        }
        return fromJsonObject(evaluated, configFile, baseDir, fromPackageJson = false)
    }

    private fun evaluationFailureWarning(configFile: File, cause: Exception): String =
        "Relay-Kotlin: could not evaluate JS relay config ${configFile.path} with node " +
            "(${cause.message}); falling back to literal extraction, so dynamic values " +
            "are skipped. Install node (already required by the default npx " +
            "relay-compiler command), fix the config, declare the paths in the " +
            "relay {} Gradle DSL, or set relay.evaluateJsRelayConfig.set(false) " +
            "to silence this."

    /**
     * Loads [configFile] in a node child process (cwd = config
     * directory, inherited environment so `process.env`/`__dirname`
     * configs resolve as they do under relay-compiler) and returns
     * the auto-read fields as a JSON-shaped map for [fromJsonObject].
     * The loader script only reads `schema`, `artifactDirectory`,
     * `schemaExtensions`, `src`, `language`, `kotlinPackage`, and
     * whether `projects`
     * is an object; non-string values are passed through as markers
     * so [fromJsonObject] warns about them the same way as for JSON.
     * Output is capped and the process (tree) is killed on timeout.
     */
    private fun evaluateWithNode(
        configFile: File,
        nodeExecutable: String,
        timeoutMs: Long,
    ): Map<String, Any?> {
        val process = try {
            ProcessBuilder(
                nodeExecutable, "--input-type=module", "-e", NODE_LOADER_SCRIPT,
                configFile.absolutePath,
            ).directory(configFile.absoluteFile.parentFile)
                .redirectErrorStream(true)
                .start()
        } catch (e: Exception) {
            throw IllegalStateException("could not start '$nodeExecutable': ${e.message}", e)
        }
        val output = StringBuilder()
        val reader = Thread {
            process.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    synchronized(output) {
                        if (output.length < MAX_EVALUATOR_OUTPUT_CHARS) {
                            output.append(line).append('\n')
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            throw IllegalStateException("timed out after ${timeoutMs}ms")
        }
        reader.join(1_000)
        val text = synchronized(output) { output.toString() }
        val markerLine = text.lineSequence()
            .lastOrNull { it.startsWith(NODE_RESULT_MARKER) }
        if (process.exitValue() != 0 || markerLine == null) {
            val detail = (text.lineSequence().firstOrNull { "Error" in it }
                ?: text.trim().lines().takeLast(3).joinToString(" ")).trim().take(300)
            throw IllegalStateException(
                "node exited with code ${process.exitValue()}" +
                    if (detail.isEmpty()) "" else ": $detail",
            )
        }
        val parsed = JsonParser(markerLine.removePrefix(NODE_RESULT_MARKER)).parse()
        return (parsed as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString() to v }
            ?: throw IllegalStateException("evaluator returned a non-object result")
    }

    private const val NODE_RESULT_MARKER = "__RELAY_KOTLIN_CONFIG__"
    private const val MAX_EVALUATOR_OUTPUT_CHARS = 1_000_000

    // Loads CJS (.js/.cjs, module.exports) and ESM (.mjs / type:module
    // .js, default export) configs the way relay-compiler does, via
    // dynamic import(); a function export is called and awaited.
    private val NODE_LOADER_SCRIPT = """
        import { pathToFileURL } from 'node:url';
        const mod = await import(pathToFileURL(process.argv[1]).href);
        let cfg = (mod && typeof mod === 'object' && 'default' in mod) ? mod.default : mod;
        if (typeof cfg === 'function') cfg = await cfg();
        if (!cfg || typeof cfg !== 'object' || Array.isArray(cfg)) {
          throw new Error('relay config did not export an object');
        }
        const field = (name) => {
          const value = cfg[name];
          if (value === undefined || value === null) return null;
          return typeof value === 'string' ? value : { __nonString: typeof value };
        };
        const extensions = cfg.schemaExtensions;
        const out = {
          schema: field('schema'),
          artifactDirectory: field('artifactDirectory'),
          src: field('src'),
          language: field('language'),
          kotlinPackage: field('kotlinPackage'),
          schemaExtensions: Array.isArray(extensions)
            ? extensions.map((e) => (typeof e === 'string' ? e : { __nonString: typeof e }))
            : (extensions === undefined || extensions === null
                ? null : { __nonString: typeof extensions }),
          projects: (cfg.projects && typeof cfg.projects === 'object' &&
            !Array.isArray(cfg.projects)) ? {} : null,
          persistConfig: (cfg.persistConfig &&
            typeof cfg.persistConfig === 'object' &&
            !Array.isArray(cfg.persistConfig)) ? {
            file: typeof cfg.persistConfig.file === 'string'
              ? cfg.persistConfig.file : null,
            url: typeof cfg.persistConfig.url === 'string'
              ? cfg.persistConfig.url : null,
            include_query_text:
              typeof cfg.persistConfig.include_query_text === 'boolean'
                ? cfg.persistConfig.include_query_text : null,
            includeQueryText:
              typeof cfg.persistConfig.includeQueryText === 'boolean'
                ? cfg.persistConfig.includeQueryText : null,
          } : (cfg.persistConfig === undefined || cfg.persistConfig === null
            ? null : { __nonString: typeof cfg.persistConfig }),
        };
        process.stdout.write('\n__RELAY_KOTLIN_CONFIG__' + JSON.stringify(out) + '\n');
    """.trimIndent()

    /**
     * Literal extraction from JS config source (no evaluation). The
     * source is first masked ([maskJsSource]): comments and regex
     * literals are blanked so a `schema:` inside a comment can no
     * longer be mistaken for the real key (loop8), and matches that
     * start inside a string literal are ignored. Constructs literal
     * extraction cannot see through — spread (`...base`), shorthand
     * (`{ schema }`), computed keys (`['schema']: ...`), getters —
     * produce warnings instead of being silently ignored, and a
     * duplicated key resolves last-wins (JS semantics) with a warning
     * instead of first-wins.
     */
    private fun fromJsSource(text: String, configFile: File, baseDir: File): RelayConfigValues {
        val warnings = mutableListOf<String>()
        val masked = maskJsSource(text)
        val clean = masked.commentsBlanked
        if (jsKeyPresent("projects", clean, masked.stringSpans)) {
            warnings += multiProjectWarning(configFile)
            return RelayConfigValues(
                configFilePath = configFile.absolutePath,
                fromPackageJson = false,
                schemaPath = null,
                artifactDirectoryPath = null,
                schemaExtensionPaths = emptyList(),
                srcPath = null,
                language = null,
                kotlinPackage = null,
                multiProject = true,
                warnings = warnings,
            )
        }
        if (hasObjectSpread(masked.structural)) {
            warnings += "Relay-Kotlin: ${configFile.path} uses spread (...) in the " +
                "relay config; literal extraction cannot see values coming from " +
                "the spread object, and a spread after an explicit key would " +
                "override it. Declare schemaFile/artifactDirectory/" +
                "clientSchemaFiles in the relay {} Gradle DSL, or enable " +
                "relay.evaluateJsRelayConfig so the config is evaluated with " +
                "node like relay-compiler does."
        }
        fun stringField(name: String): String? {
            val matches = jsLiteralMatches(name, clean, masked.stringSpans)
            if (matches.isEmpty()) return null
            val values = matches.map { it.groupValues[2] }.distinct()
            if (values.size > 1) {
                warnings += "Relay-Kotlin: \"$name\" is declared ${matches.size} times " +
                    "in ${configFile.path}; using the last value, as JavaScript does."
            }
            val match = matches.last()
            val value = match.groupValues[2]
            if (match.groupValues[1] == "`" && value.contains("\${")) {
                warnings += dynamicWarning(name, configFile)
                return null
            }
            return unescapeJsString(value)
        }
        // A key that is present but not a plain string literal (variable,
        // path.join(...), shorthand, computed key, getter, ...) is
        // dynamic: warn instead of guessing or silently skipping.
        for (name in listOf("schema", "artifactDirectory", "src", "language", "kotlinPackage")) {
            if (jsLiteralMatches(name, clean, masked.stringSpans).isEmpty() &&
                jsKeyPresentOrShorthand(name, clean, masked)
            ) {
                warnings += dynamicWarning(name, configFile)
            }
        }
        val schemaExtensions = jsStringArrayField(clean, masked, "schemaExtensions", configFile, warnings)
        val persist = jsPersistConfig(clean, masked, configFile, baseDir, warnings)
        return RelayConfigValues(
            configFilePath = configFile.absolutePath,
            fromPackageJson = false,
            schemaPath = stringField("schema")?.let { resolve(baseDir, it) },
            artifactDirectoryPath = stringField("artifactDirectory")?.let { resolve(baseDir, it) },
            schemaExtensionPaths = schemaExtensions.map { resolve(baseDir, it) },
            srcPath = stringField("src")?.let { resolve(baseDir, it) },
            language = stringField("language"),
            kotlinPackage = stringField("kotlinPackage"),
            persistManifestPath = persist.manifestPath,
            persistRemoteUrl = persist.remoteUrl,
            persistIncludeQueryText = persist.includeQueryText,
            warnings = warnings,
        )
    }

    /**
     * Literal `persistConfig: { file: '...', ... }` / `{ url: '...' }`
     * extraction: the object span is located on the structural mask
     * (string contents blanked, so braces inside strings cannot break
     * the balance scan) and `file`/`url` string literals are read from
     * inside that span only — a `file:` key elsewhere in the config is
     * not a manifest path. Dynamic forms warn instead of guessing.
     */
    private fun jsPersistConfig(
        clean: String,
        masked: MaskedJsSource,
        configFile: File,
        baseDir: File,
        warnings: MutableList<String>,
    ): PersistConfigValues {
        val keyMatch = Regex("""(?<![\w$'"])['"]?persistConfig['"]?\s*:""")
            .findAll(clean)
            .filter { !isInsideString(it.range.first, "persistConfig", masked.stringSpans) }
            .lastOrNull()
            ?: return PersistConfigValues(null, null, null)
        var i = keyMatch.range.last + 1
        while (i < masked.structural.length && masked.structural[i].isWhitespace()) i++
        if (i >= masked.structural.length || masked.structural[i] != '{') {
            warnings += dynamicWarning("persistConfig", configFile)
            return PersistConfigValues(null, null, null)
        }
        var depth = 0
        var end = i
        while (end < masked.structural.length) {
            when (masked.structural[end]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) break
                }
            }
            end++
        }
        val span = clean.substring(i, minOf(end + 1, clean.length))
        fun literal(name: String): String? =
            jsKeyRegex(name).find(span)?.let { match ->
                val value = match.groupValues[2]
                if (match.groupValues[1] == "`" && value.contains("\${")) null
                else unescapeJsString(value)
            }
        val file = literal("file")
        val url = literal("url")
        val includeQueryText = Regex(
            """(?<![\w$'"])['"]?(?:include_query_text|includeQueryText)['"]?\s*:\s*(true|false)""",
        ).find(span)?.groupValues?.get(1)?.toBoolean() ?: false
        return when {
            file != null && url == null -> PersistConfigValues(
                resolve(baseDir, file), null, includeQueryText,
            )
            url != null && file == null -> PersistConfigValues(
                null, url, includeQueryText,
            )
            else -> {
                warnings += dynamicWarning("persistConfig", configFile)
                PersistConfigValues(null, null, null)
            }
        }
    }

    /** Matches `name: 'value'` / `"name": "value"` / `` name: `value` ``. */
    private fun jsKeyRegex(name: String): Regex = Regex(
        """(?<![\w$'"])['"]?$name['"]?\s*:\s*(['"`])((?:\\.|(?!\1).)*)\1""",
    )

    /** Literal `name: 'value'` matches whose key is not inside a string. */
    private fun jsLiteralMatches(
        name: String,
        clean: String,
        stringSpans: List<IntRange>,
    ): List<MatchResult> = jsKeyRegex(name).findAll(clean)
        .filter { match -> !isInsideString(match.range.first, name, stringSpans) }
        .toList()

    private fun jsKeyPresent(
        name: String,
        clean: String,
        stringSpans: List<IntRange>,
    ): Boolean = Regex("""(?<![\w$'"])['"]?$name['"]?\s*:""")
        .findAll(clean)
        .any { match -> !isInsideString(match.range.first, name, stringSpans) }

    /**
     * True when [name] appears as a dynamic key form: `name: <expr>`,
     * shorthand `{ name }` / `{ name, ... }`, computed `['name']: ...`,
     * or a getter `get name() { ... }`.
     */
    private fun jsKeyPresentOrShorthand(
        name: String,
        clean: String,
        masked: MaskedJsSource,
    ): Boolean {
        if (jsKeyPresent(name, clean, masked.stringSpans)) return true
        // Shorthand and getters are structural: check the mask with
        // string contents blanked so `"schema"` in a value cannot match.
        if (Regex("""(?<![\w$.])$name\s*(?=[,}])""").containsMatchIn(masked.structural)) {
            return true
        }
        if (Regex("""(?<![\w$.])get\s+$name\s*\(""").containsMatchIn(masked.structural)) {
            return true
        }
        // Computed key with a literal name: ['schema']: ...
        return Regex("""\[\s*(['"`])$name\1\s*]\s*:""")
            .findAll(clean)
            .any { match -> !isInsideString(match.range.first, name, masked.stringSpans) }
    }

    /**
     * True when a spread (`...`) appears directly inside an object
     * literal in the structural mask. Array/call spreads are not
     * reported here: an array spread in `schemaExtensions` already
     * produces that field's dynamic warning.
     */
    private fun hasObjectSpread(structural: String): Boolean {
        val stack = ArrayDeque<Char>()
        var i = 0
        while (i < structural.length) {
            when (structural[i]) {
                '{', '[', '(' -> stack.addLast(structural[i])
                '}', ']', ')' -> if (stack.isNotEmpty()) stack.removeLast()
                '.' -> if (structural.startsWith("...", i) &&
                    stack.lastOrNull() == '{'
                ) {
                    return true
                }
            }
            i++
        }
        return false
    }

    private fun isInsideString(
        index: Int,
        name: String,
        stringSpans: List<IntRange>,
    ): Boolean = stringSpans.any { span ->
        // A quoted key ("schema": ...) starts exactly at its span
        // start and the span is exactly the quoted name; anything else
        // starting at or inside a span is text inside another string
        // (e.g. note: "schema: './x.graphql'").
        index in span && !(index == span.first && span.last - span.first == name.length + 1)
    }

    private class MaskedJsSource(
        /** Comments and regex-literal contents blanked; strings intact. */
        val commentsBlanked: String,
        /** Additionally string/template contents blanked (quotes kept). */
        val structural: String,
        /** Spans (inclusive) of string/template literals in the source. */
        val stringSpans: List<IntRange>,
    )

    /**
     * Blanks comments (and, for the structural mask, string contents)
     * while preserving length and newlines, so regex offsets stay
     * valid. Handles line/block comments, single/double-quoted
     * strings, template literals with `${}` nesting, and regex
     * literals (distinguished from division by the preceding
     * significant character). This is a lexer for config files, not a
     * full JS parser; anything it cannot see through is warned about
     * by the caller rather than guessed.
     */
    private fun maskJsSource(text: String): MaskedJsSource {
        val comments = StringBuilder(text)
        val structural = StringBuilder(text)
        val spans = mutableListOf<IntRange>()
        fun blank(sb: StringBuilder, from: Int, until: Int) {
            for (i in from until until) {
                if (sb[i] != '\n') sb[i] = ' '
            }
        }
        var i = 0
        var prevSignificant = ' '
        // Brace depth at which each open template literal resumes.
        val templateDepths = ArrayDeque<Int>()
        var braceDepth = 0
        while (i < text.length) {
            val c = text[i]
            val next = text.getOrNull(i + 1)
            when {
                c == '/' && next == '/' -> {
                    var j = i
                    while (j < text.length && text[j] != '\n') j++
                    blank(comments, i, j)
                    blank(structural, i, j)
                    i = j
                }
                c == '/' && next == '*' -> {
                    var j = i + 2
                    while (j + 1 < text.length && !(text[j] == '*' && text[j + 1] == '/')) j++
                    j = minOf(j + 2, text.length)
                    blank(comments, i, j)
                    blank(structural, i, j)
                    i = j
                }
                c == '/' && prevSignificant in "(,=:[!&|?{};+-*%<>^~" -> {
                    // Regex literal: blank its contents so a `//` or a
                    // quote inside it cannot confuse the masks.
                    var j = i + 1
                    var inClass = false
                    while (j < text.length && text[j] != '\n') {
                        when {
                            text[j] == '\\' -> j++
                            text[j] == '[' -> inClass = true
                            text[j] == ']' -> inClass = false
                            text[j] == '/' && !inClass -> break
                        }
                        j++
                    }
                    blank(comments, i + 1, j)
                    blank(structural, i + 1, j)
                    i = minOf(j + 1, text.length)
                    prevSignificant = '/'
                }
                c == '\'' || c == '"' -> {
                    var j = i + 1
                    while (j < text.length && text[j] != c && text[j] != '\n') {
                        if (text[j] == '\\') j++
                        j++
                    }
                    val end = minOf(j, text.length - 1)
                    spans.add(i..end)
                    blank(structural, i + 1, j)
                    i = minOf(j + 1, text.length)
                    prevSignificant = c
                }
                c == '`' -> {
                    val start = i
                    var j = i + 1
                    var closed = false
                    while (j < text.length) {
                        when {
                            text[j] == '\\' -> j += 2
                            text[j] == '`' -> {
                                closed = true
                                break
                            }
                            text[j] == '$' && text.getOrNull(j + 1) == '{' -> {
                                // Interpolation: scan as code until the
                                // matching brace, then resume the template.
                                templateDepths.addLast(braceDepth)
                                braceDepth++
                                blank(structural, start + 1, j)
                                i = j + 2
                                prevSignificant = '{'
                                break
                            }
                            else -> j++
                        }
                    }
                    if (closed) {
                        spans.add(start..j)
                        blank(structural, start + 1, j)
                        i = j + 1
                        prevSignificant = '`'
                    } else if (j >= text.length) {
                        spans.add(start until text.length)
                        blank(structural, start + 1, text.length)
                        i = text.length
                    }
                    // else: interpolation opened; i already advanced.
                }
                c == '{' -> {
                    braceDepth++
                    prevSignificant = c
                    i++
                }
                c == '}' -> {
                    braceDepth--
                    prevSignificant = c
                    i++
                    if (templateDepths.isNotEmpty() &&
                        braceDepth == templateDepths.last()
                    ) {
                        // Resume the template literal after `${...}`:
                        // rescan from here as template text. The span
                        // recorded for the whole literal is approximate
                        // (interpolated code included), which only makes
                        // the inside-string check more conservative.
                        templateDepths.removeLast()
                        val start = i - 1
                        var j = i
                        while (j < text.length && text[j] != '`') {
                            if (text[j] == '\\') j++
                            j++
                        }
                        spans.add(start..minOf(j, text.length - 1))
                        blank(structural, i, j)
                        i = minOf(j + 1, text.length)
                        prevSignificant = '`'
                    }
                }
                else -> {
                    if (!c.isWhitespace()) prevSignificant = c
                    i++
                }
            }
        }
        return MaskedJsSource(comments.toString(), structural.toString(), spans)
    }

    private fun jsStringArrayField(
        clean: String,
        masked: MaskedJsSource,
        name: String,
        configFile: File,
        warnings: MutableList<String>,
    ): List<String> {
        val arrayMatches = Regex(
            """(?<![\w$'"])['"]?$name['"]?\s*:\s*\[([^\]]*)\]""",
        ).findAll(clean)
            .filter { match -> !isInsideString(match.range.first, name, masked.stringSpans) }
            .toList()
        if (arrayMatches.isEmpty()) {
            if (jsKeyPresentOrShorthand(name, clean, masked)) {
                warnings += dynamicWarning(name, configFile)
            }
            return emptyList()
        }
        if (arrayMatches.size > 1) {
            warnings += "Relay-Kotlin: \"$name\" is declared ${arrayMatches.size} times " +
                "in ${configFile.path}; using the last value, as JavaScript does."
        }
        val body = arrayMatches.last().groupValues[1]
        val strings = Regex("""(['"`])((?:\\.|(?!\1).)*)\1""")
            .findAll(body)
            .map { unescapeJsString(it.groupValues[2]) }
            .toList()
        // Anything left besides string literals, commas and whitespace
        // (identifiers, spreads, calls) means the array is dynamic.
        val remainder = body.replace(Regex("""(['"`])(?:\\.|(?!\1).)*\1"""), "")
            .replace(",", "").trim()
        if (remainder.isNotEmpty() || strings.any { it.contains("\${") }) {
            warnings += dynamicWarning(name, configFile)
            return emptyList()
        }
        return strings
    }

    private fun dynamicWarning(name: String, configFile: File): String =
        "Relay-Kotlin: \"$name\" in ${configFile.path} is not a plain string literal; " +
            "declare that path in the relay {} Gradle DSL instead (explicit DSL " +
            "values override the config), or enable relay.evaluateJsRelayConfig " +
            "so the config is evaluated with node like relay-compiler does."

    private fun multiProjectWarning(configFile: File): String =
        "Relay-Kotlin: ${configFile.path} is a multi-project relay config (\"projects\"); " +
            "auto-read is skipped because the applicable project is unknown, and " +
            "the compiler task cannot merge language/kotlinPackage overrides into " +
            "it. Point relay.compilerConfigFile at a single-project config."

    private fun resolve(baseDir: File, path: String): String {
        // Evaluated JS configs commonly produce absolute paths
        // (path.join(__dirname, ...)); File(parent, absoluteChild)
        // would concatenate them on Unix instead of using the child.
        val file = File(path)
        return if (file.isAbsolute) file.canonicalPath
        else File(baseDir, path).canonicalPath
    }

    private fun unescapeJsString(value: String): String {
        if ('\\' !in value) return value
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (val next = value[i + 1]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    else -> out.append(next)
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}

/**
 * Minimal JSON parser (objects, arrays, strings with escapes, numbers,
 * booleans, null) for relay config files. The plugin deliberately has
 * no JSON library on its compile classpath, and a config file needs
 * nothing more. Throws [IllegalArgumentException] with the failing
 * offset on invalid input.
 */
internal class JsonParser(private val text: String) {
    private var pos = 0

    fun parse(): Any? {
        val value = readValue()
        skipWhitespace()
        if (pos != text.length) fail("trailing content")
        return value
    }

    private fun fail(reason: String): Nothing =
        throw IllegalArgumentException("$reason at offset $pos")

    private fun skipWhitespace() {
        while (pos < text.length && text[pos] in " \t\n\r") pos++
    }

    private fun readValue(): Any? {
        skipWhitespace()
        if (pos >= text.length) fail("unexpected end of input")
        return when (text[pos]) {
            '{' -> readObject()
            '[' -> readArray()
            '"' -> readString()
            't' -> readLiteral("true", true)
            'f' -> readLiteral("false", false)
            'n' -> readLiteral("null", null)
            else -> readNumber()
        }
    }

    private fun readObject(): Map<String, Any?> {
        pos++ // '{'
        val result = linkedMapOf<String, Any?>()
        skipWhitespace()
        if (pos < text.length && text[pos] == '}') {
            pos++
            return result
        }
        while (true) {
            skipWhitespace()
            if (pos >= text.length || text[pos] != '"') fail("expected object key")
            val key = readString()
            skipWhitespace()
            if (pos >= text.length || text[pos] != ':') fail("expected ':'")
            pos++
            result[key] = readValue()
            skipWhitespace()
            if (pos >= text.length) fail("unterminated object")
            when (text[pos]) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return result
                }
                else -> fail("expected ',' or '}'")
            }
        }
    }

    private fun readArray(): List<Any?> {
        pos++ // '['
        val result = mutableListOf<Any?>()
        skipWhitespace()
        if (pos < text.length && text[pos] == ']') {
            pos++
            return result
        }
        while (true) {
            result.add(readValue())
            skipWhitespace()
            if (pos >= text.length) fail("unterminated array")
            when (text[pos]) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return result
                }
                else -> fail("expected ',' or ']'")
            }
        }
    }

    private fun readString(): String {
        pos++ // opening quote
        val out = StringBuilder()
        while (pos < text.length) {
            val c = text[pos++]
            when (c) {
                '"' -> return out.toString()
                '\\' -> {
                    if (pos >= text.length) fail("unterminated escape")
                    when (val esc = text[pos++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (pos + 4 > text.length) fail("truncated \\u escape")
                            val hex = text.substring(pos, pos + 4)
                            val code = hex.toIntOrNull(16) ?: fail("invalid \\u escape")
                            out.append(code.toChar())
                            pos += 4
                        }
                        else -> fail("invalid escape '\\$esc'")
                    }
                }
                else -> out.append(c)
            }
        }
        fail("unterminated string")
    }

    private fun readLiteral(word: String, value: Any?): Any? {
        if (!text.startsWith(word, pos)) fail("invalid literal")
        pos += word.length
        return value
    }

    private fun readNumber(): Double {
        val start = pos
        if (pos < text.length && text[pos] == '-') pos++
        while (pos < text.length && text[pos] in "0123456789.eE+-") pos++
        if (start == pos) fail("unexpected character '${text[pos]}'")
        return text.substring(start, pos).toDoubleOrNull()
            ?: fail("invalid number")
    }
}
