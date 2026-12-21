package io.relaykotlin.gradle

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
 * [srcPath]/[language] are parsed for completeness/diagnostics but not
 * wired into the DSL: `compilerInputs` already tracks document sources
 * under the working directory, and artifact suffixes for both
 * `javascript` and `typescript` output are already recognized.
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

        /** `relay.readRelayConfig` opt-out. */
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
        if (!parameters.enabled.getOrElse(true)) return null
        val explicit = parameters.explicitConfigFile.orNull?.asFile
        if (explicit != null) {
            if (!explicit.isFile) {
                throw GradleException(
                    "Relay-Kotlin: relay.compilerConfigFile does not exist: " +
                        "${explicit.path}. Fix the path, or set " +
                        "relay.readRelayConfig.set(false) to disable relay.config auto-read.",
                )
            }
            return RelayConfigParser.parse(explicit, evaluateJs = shouldEvaluateJs())
        }
        val start = parameters.workingDirectory.orNull?.asFile ?: return null
        val discovered = RelayConfigParser.discover(start) ?: return null
        return RelayConfigParser.parse(discovered, evaluateJs = shouldEvaluateJs())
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
 *   only the five auto-read fields are read back as JSON. Dynamic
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
                            "point relay.compilerConfigFile at a relay.config file or set " +
                            "relay.readRelayConfig.set(false).",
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
                    "Fix the config, or set relay.readRelayConfig.set(false) and declare " +
                    "schemaFile/artifactDirectory/clientSchemaFiles in the Gradle DSL.",
                e,
            )
        }
        return parsed as? Map<*, *> ?: throw GradleException(
            "Relay-Kotlin: ${configFile.path} must contain a JSON object at the top level; " +
                "set relay.readRelayConfig.set(false) to disable relay.config auto-read.",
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
        return RelayConfigValues(
            configFilePath = configFile.absolutePath,
            fromPackageJson = fromPackageJson,
            schemaPath = stringField("schema")?.let { resolve(baseDir, it) },
            artifactDirectoryPath = stringField("artifactDirectory")?.let { resolve(baseDir, it) },
            schemaExtensionPaths = schemaExtensions.map { resolve(baseDir, it) },
            srcPath = stringField("src")?.let { resolve(baseDir, it) },
            language = stringField("language"),
            warnings = warnings,
        )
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
     * `schemaExtensions`, `src`, `language`, and whether `projects`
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
          schemaExtensions: Array.isArray(extensions)
            ? extensions.map((e) => (typeof e === 'string' ? e : { __nonString: typeof e }))
            : (extensions === undefined || extensions === null
                ? null : { __nonString: typeof extensions }),
          projects: (cfg.projects && typeof cfg.projects === 'object' &&
            !Array.isArray(cfg.projects)) ? {} : null,
        };
        process.stdout.write('\n__RELAY_KOTLIN_CONFIG__' + JSON.stringify(out) + '\n');
    """.trimIndent()

    private fun fromJsSource(text: String, configFile: File, baseDir: File): RelayConfigValues {
        val warnings = mutableListOf<String>()
        if (Regex("""(?<![\w$'"])['"]?projects['"]?\s*:""").containsMatchIn(text)) {
            warnings += multiProjectWarning(configFile)
            return RelayConfigValues(
                configFilePath = configFile.absolutePath,
                fromPackageJson = false,
                schemaPath = null,
                artifactDirectoryPath = null,
                schemaExtensionPaths = emptyList(),
                srcPath = null,
                language = null,
                warnings = warnings,
            )
        }
        fun stringField(name: String): String? {
            val match = jsKeyRegex(name).find(text) ?: return null
            val value = match.groupValues[2]
            if (match.groupValues[1] == "`" && value.contains("\${")) {
                warnings += dynamicWarning(name, configFile)
                return null
            }
            return unescapeJsString(value)
        }
        // A key that is present but not a plain string literal (variable,
        // path.join(...), ...) is dynamic: warn instead of guessing.
        for (name in listOf("schema", "artifactDirectory", "src", "language")) {
            if (jsKeyRegex(name).find(text) == null &&
                Regex("""(?<![\w$'"])['"]?$name['"]?\s*:""").containsMatchIn(text)
            ) {
                warnings += dynamicWarning(name, configFile)
            }
        }
        val schemaExtensions = jsStringArrayField(text, "schemaExtensions", configFile, warnings)
        return RelayConfigValues(
            configFilePath = configFile.absolutePath,
            fromPackageJson = false,
            schemaPath = stringField("schema")?.let { resolve(baseDir, it) },
            artifactDirectoryPath = stringField("artifactDirectory")?.let { resolve(baseDir, it) },
            schemaExtensionPaths = schemaExtensions.map { resolve(baseDir, it) },
            srcPath = stringField("src")?.let { resolve(baseDir, it) },
            language = stringField("language"),
            warnings = warnings,
        )
    }

    /** Matches `name: 'value'` / `"name": "value"` / `` name: `value` ``. */
    private fun jsKeyRegex(name: String): Regex = Regex(
        """(?<![\w$'"])['"]?$name['"]?\s*:\s*(['"`])((?:\\.|(?!\1).)*)\1""",
    )

    private fun jsStringArrayField(
        text: String,
        name: String,
        configFile: File,
        warnings: MutableList<String>,
    ): List<String> {
        val arrayMatch = Regex(
            """(?<![\w$'"])['"]?$name['"]?\s*:\s*\[([^\]]*)\]""",
        ).find(text)
        if (arrayMatch == null) {
            if (Regex("""(?<![\w$'"])['"]?$name['"]?\s*:""").containsMatchIn(text)) {
                warnings += dynamicWarning(name, configFile)
            }
            return emptyList()
        }
        val body = arrayMatch.groupValues[1]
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
            "auto-read is skipped because the applicable project is unknown. Declare " +
            "schemaFile/artifactDirectory/clientSchemaFiles in the relay {} Gradle DSL, " +
            "or point relay.compilerConfigFile at a single-project config."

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
 * no JSON library on its compile classpath (the adapter's
 * kotlinx-serialization dependency is not an `api` dependency), and a
 * config file needs nothing more. Throws [IllegalArgumentException]
 * with the failing offset on invalid input.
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
