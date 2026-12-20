package io.relaykotlin.gradle

import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import java.io.File
import java.io.Serializable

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
    }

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
            return RelayConfigParser.parse(explicit)
        }
        val start = parameters.workingDirectory.orNull?.asFile ?: return null
        val discovered = RelayConfigParser.discover(start) ?: return null
        return RelayConfigParser.parse(discovered)
    }
}

/**
 * Parser for relay-compiler configuration files.
 *
 * - `relay.config.json` and the `relay` key of `package.json`: parsed
 *   fully as JSON. Invalid JSON fails fast (relay-compiler would reject
 *   it too), with the `readRelayConfig` opt-out named in the message.
 * - `relay.config.js` / `.cjs` / `.mjs`: never executed. Only plain
 *   string literals (`schema`, `artifactDirectory`, `src`, `language`)
 *   and string-array literals (`schemaExtensions`) are extracted.
 *   Dynamic values (variables, `path.join(...)`, template interpolation,
 *   spreads) are skipped with a warning telling the user to declare that
 *   path in the Gradle DSL instead; the build does not fail.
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

    fun parse(configFile: File): RelayConfigValues {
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
            else -> fromJsSource(text, configFile, baseDir)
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
            "JS relay configs are never executed, so declare that path in the relay {} " +
            "Gradle DSL instead (explicit DSL values override the config)."

    private fun multiProjectWarning(configFile: File): String =
        "Relay-Kotlin: ${configFile.path} is a multi-project relay config (\"projects\"); " +
            "auto-read is skipped because the applicable project is unknown. Declare " +
            "schemaFile/artifactDirectory/clientSchemaFiles in the relay {} Gradle DSL, " +
            "or point relay.compilerConfigFile at a single-project config."

    private fun resolve(baseDir: File, path: String): String =
        File(baseDir, path).canonicalPath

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
