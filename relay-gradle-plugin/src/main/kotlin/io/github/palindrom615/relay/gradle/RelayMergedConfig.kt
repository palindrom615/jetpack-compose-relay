package io.github.palindrom615.relay.gradle

import org.gradle.api.GradleException
import java.io.File

/**
 * Effective relay-compiler config construction for the Kotlin fork
 * (loop9). The fork only emits `.graphql.kt` when the config carries
 * `language: "kotlin"` and a `kotlinPackage`, and the plugin needs
 * artifacts in its declared output directory, so the plugin — not
 * the user's config file — has the final say on those three fields:
 *
 * - JSON config (`relay.config.json`, or a `package.json` `relay`
 *   key): the user's object is preserved verbatim (`src`, `schema`,
 *   `schemaExtensions`, `customScalarTypes`, `kotlinComposeImmutable`,
 *   feature flags, ...) except `language` / `kotlinPackage` /
 *   `artifactDirectory`, which are overridden, and known path fields
 *   (`src`, `schema`, `schemaExtensions`, `customScalarTypes.*.path`,
 *   local `persistConfig.file`),
 *   which are rebased to absolute paths. Rebasing is required: the
 *   merged config is written under the build directory, and the
 *   compiler resolves config-relative paths against its working
 *   directory, not the config file's directory (verified against the
 *   fork binary). Relative paths inside *unknown* fields are not
 *   rebased and would resolve against the compiler working
 *   directory; declare such paths absolute in the user config.
 * - JS config (`relay.config.js` / `.cjs` / `.mjs`): cannot be
 *   merged without executing/rewriting user code, so it is validated
 *   instead — `language` must be `"kotlin"`, `kotlinPackage` must
 *   equal `relay.packageName`, and `artifactDirectory` must be
 *   resolvable (the compiler writes there and the task syncs the
 *   `.graphql.kt` artifacts into the output directory). Any mismatch
 *   fails with the exact lines to put in the JS config.
 * - No config found: a minimal config is synthesized from the DSL
 *   (`schemaFile` / `clientSchemaFiles`, `src` = compiler working
 *   directory) when a schema is declared; otherwise the task fails
 *   naming the config file to create.
 *
 * Multi-project (`projects: { ... }`) configs are rejected in all
 * paths: which project the Gradle module corresponds to is unknown.
 */
internal object RelayMergedConfig {

    /**
     * Builds the merged JSON config text from a parsed user config
     * object. [configDir] is the directory relative paths in the user
     * config resolve against (the config file's directory, matching
     * auto-read). [outputDirectory] becomes `artifactDirectory`.
     */
    fun mergeJsonConfig(
        userConfig: Map<*, *>,
        configDir: File,
        packageName: String,
        outputDirectory: File,
        persistManifestOverride: File? = null,
    ): String {
        val merged = LinkedHashMap<String, Any?>()
        for ((key, value) in userConfig) {
            merged[key.toString()] = value
        }
        // Rebase known path fields to absolute before overriding the
        // three plugin-owned fields below.
        for (field in listOf("src", "schema")) {
            (merged[field] as? String)?.let { merged[field] = rebase(configDir, it) }
        }
        (merged["schemaExtensions"] as? List<*>)?.let { extensions ->
            merged["schemaExtensions"] = extensions.map { entry ->
                (entry as? String)?.let { rebase(configDir, it) } ?: entry
            }
        }
        (merged["customScalarTypes"] as? Map<*, *>)?.let { scalars ->
            merged["customScalarTypes"] = scalars.entries.associate { (name, type) ->
                val rebased = if (type is Map<*, *> && type["path"] is String) {
                    LinkedHashMap<String, Any?>().apply {
                        for ((k, v) in type) put(k.toString(), v)
                        put("path", rebase(configDir, type["path"] as String))
                    }
                } else {
                    type
                }
                name.toString() to rebased
            }
        }
        // Local persistConfig: the manifest path is config-relative in
        // the user config, so rebase it like the other path fields
        // (remote persistConfig has no path and passes through
        // verbatim). An explicit relay.persistedQueryManifestFile DSL
        // value wins over the config path.
        (merged["persistConfig"] as? Map<*, *>)?.let { persist ->
            if (persist["file"] is String || persistManifestOverride != null) {
                merged["persistConfig"] = LinkedHashMap<String, Any?>().apply {
                    for ((k, v) in persist) put(k.toString(), v)
                    put(
                        "file",
                        persistManifestOverride?.absolutePath
                            ?: rebase(configDir, persist["file"] as String),
                    )
                }
            }
        }
        merged["language"] = "kotlin"
        merged["kotlinPackage"] = packageName
        merged["artifactDirectory"] = outputDirectory.absolutePath
        return JsonWriter.write(merged)
    }

    /**
     * Minimal config when no relay.config exists but the DSL declares
     * a schema. `src` is the compiler working directory, so document
     * discovery scans it (the artifact/output directory is excluded
     * by the compiler itself); a real `relay.config.json` with a
     * narrower `src` is preferable for large trees.
     */
    fun synthesizeConfig(
        workingDirectory: File,
        schemaFile: File,
        clientSchemaFiles: List<File>,
        packageName: String,
        outputDirectory: File,
    ): String {
        val config = linkedMapOf<String, Any?>(
            "src" to workingDirectory.absolutePath,
            "schema" to schemaFile.absolutePath,
            "language" to "kotlin",
            "kotlinPackage" to packageName,
            "artifactDirectory" to outputDirectory.absolutePath,
        )
        if (clientSchemaFiles.isNotEmpty()) {
            config["schemaExtensions"] =
                clientSchemaFiles.map { it.absolutePath }
        }
        return JsonWriter.write(config)
    }

    /**
     * Validates a JS relay config for the Kotlin fork. Returns the
     * artifact directory the compiler will write to (the task syncs
     * from there into its output directory), or throws
     * [GradleException] with the exact fix. [values] comes from
     * [RelayConfigParser] (literal extraction, or node evaluation
     * when explicitly opted in).
     */
    fun validateJsConfig(values: RelayConfigValues, packageName: String): File {
        val configPath = values.configFilePath
        val problems = mutableListOf<String>()
        if (values.language != "kotlin") {
            problems += "language is ${values.language?.let { "\"$it\"" } ?: "unset/dynamic"}, " +
                "must be \"kotlin\""
        }
        if (values.kotlinPackage != packageName) {
            problems += "kotlinPackage is " +
                "${values.kotlinPackage?.let { "\"$it\"" } ?: "unset/dynamic"}, " +
                "must equal relay.packageName (\"$packageName\")"
        }
        if (values.artifactDirectoryPath == null) {
            problems += "artifactDirectory is unset or not a plain string literal, " +
                "so the plugin cannot locate the generated .graphql.kt artifacts"
        }
        if (problems.isNotEmpty()) {
            throw GradleException(
                "Relay-Kotlin: JS relay config $configPath cannot be merged with " +
                    "the Kotlin compiler overrides (only JSON configs are merged), " +
                    "and it does not already declare them:\n" +
                    problems.joinToString("\n") { "  - $it" } +
                    "\nFix $configPath to include:\n" +
                    "  language: 'kotlin',\n" +
                    "  kotlinPackage: '$packageName',\n" +
                    "  artifactDirectory: './__generated__', // any directory; " +
                    "generated .graphql.kt files are synced into the plugin output directory\n" +
                    "as plain string literals (or enable relay.evaluateJsRelayConfig " +
                    "so dynamic values resolve), or convert the config to " +
                    "relay.config.json, which the plugin merges automatically.",
            )
        }
        return File(values.artifactDirectoryPath!!)
    }

    /** Rejection for `projects: { ... }` configs in the compiler task. */
    fun multiProjectError(configPath: String): GradleException = GradleException(
        "Relay-Kotlin: $configPath is a multi-project relay config " +
            "(\"projects\"); the plugin cannot tell which project this Gradle " +
            "module corresponds to, so it cannot merge/validate the Kotlin " +
            "language overrides. Point relay.compilerConfigFile at a " +
            "single-project relay.config.json (language/kotlinPackage/" +
            "artifactDirectory are merged in automatically), or set " +
            "relay.runRelayCompiler.set(false) and commit pre-generated " +
            ".graphql.kt artifacts in relay.artifactDirectory.",
    )

    private fun rebase(configDir: File, path: String): String {
        val file = File(path)
        return if (file.isAbsolute) file.path
        else File(configDir, path).canonicalPath
    }
}

/**
 * Minimal JSON writer for merged relay configs: the inverse of
 * [JsonParser] for the value shapes it produces (maps, lists,
 * strings, doubles, booleans, null). Integral doubles are written
 * without a fraction so integer config values round-trip.
 */
internal object JsonWriter {

    fun write(value: Any?): String {
        val out = StringBuilder()
        writeValue(value, out, indent = 0)
        out.append('\n')
        return out.toString()
    }

    private fun writeValue(value: Any?, out: StringBuilder, indent: Int) {
        when (value) {
            null -> out.append("null")
            is String -> writeString(value, out)
            is Boolean -> out.append(value.toString())
            is Number -> out.append(formatNumber(value))
            is Map<*, *> -> {
                if (value.isEmpty()) {
                    out.append("{}")
                    return
                }
                out.append("{\n")
                val entries = value.entries.toList()
                entries.forEachIndexed { index, (key, entryValue) ->
                    out.append("  ".repeat(indent + 1))
                    writeString(key.toString(), out)
                    out.append(": ")
                    writeValue(entryValue, out, indent + 1)
                    if (index < entries.size - 1) out.append(',')
                    out.append('\n')
                }
                out.append("  ".repeat(indent)).append('}')
            }
            is List<*> -> {
                if (value.isEmpty()) {
                    out.append("[]")
                    return
                }
                // Short scalar arrays stay on one line (schemaExtensions).
                if (value.all { it is String }) {
                    out.append('[')
                    value.forEachIndexed { index, entry ->
                        if (index > 0) out.append(", ")
                        writeString(entry as String, out)
                    }
                    out.append(']')
                    return
                }
                out.append("[\n")
                value.forEachIndexed { index, entry ->
                    out.append("  ".repeat(indent + 1))
                    writeValue(entry, out, indent + 1)
                    if (index < value.size - 1) out.append(',')
                    out.append('\n')
                }
                out.append("  ".repeat(indent)).append(']')
            }
            else -> writeString(value.toString(), out)
        }
    }

    private fun formatNumber(value: Number): String {
        val d = value.toDouble()
        return if (d.isFinite() && d == Math.floor(d) &&
            d >= Long.MIN_VALUE.toDouble() && d <= Long.MAX_VALUE.toDouble()
        ) {
            d.toLong().toString()
        } else {
            d.toString()
        }
    }

    private fun writeString(value: String, out: StringBuilder) {
        out.append('"')
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (c < ' ') {
                    out.append("\\u%04x".format(c.code))
                } else {
                    out.append(c)
                }
            }
        }
        out.append('"')
    }
}
