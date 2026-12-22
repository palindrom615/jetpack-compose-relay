package io.github.palindrom615.relay.runtime

import java.io.File

/**
 * Locates the committed fork-compiler `nodeJson` fixtures
 * (`relay-runtime/src/jvmTest/resources/node-json/`, `*.node.json`; see the
 * README there for provenance/regeneration) and the golden traces
 * (`tools/golden-traces`). Resolution mirrors the old adapter
 * `RelayCompilerFixtures`: system property / env override, then walking
 * up from the working directory (works from the repo root, a module
 * directory, Gradle, and the kotlinc preflight harness, which does not
 * copy test resources onto the classpath).
 */
object NodeJsonFixtures {

    val dir: File by lazy {
        val explicit = System.getProperty("relay.nodeJson.dir")
            ?: System.getenv("RELAY_NODE_JSON_DIR")
        if (explicit != null) {
            return@lazy File(explicit).also {
                require(it.isDirectory) { "nodeJson fixtures dir $explicit does not exist" }
            }
        }
        walkUp("relay-runtime/src/jvmTest/resources/node-json")
            ?: error(
                "Could not locate relay-runtime/src/jvmTest/resources/node-json from " +
                    "${System.getProperty("user.dir")}; set -Drelay.nodeJson.dir or RELAY_NODE_JSON_DIR",
            )
    }

    val goldenTracesDir: File by lazy {
        val explicit = System.getProperty("relay.goldenTraces.dir")
            ?: System.getenv("RELAY_GOLDEN_TRACES_DIR")
        if (explicit != null) return@lazy File(explicit)
        walkUp("tools/golden-traces")
            ?: error(
                "Could not locate tools/golden-traces from ${System.getProperty("user.dir")}; " +
                    "set -Drelay.goldenTraces.dir or RELAY_GOLDEN_TRACES_DIR",
            )
    }

    private fun walkUp(relative: String): File? {
        var current: File? = File(System.getProperty("user.dir")).absoluteFile
        while (current != null) {
            val candidate = File(current, relative)
            if (candidate.isDirectory) return candidate
            // Module-directory working dir (e.g. relay-runtime/ under Gradle).
            val fromModule = File(current, relative.removePrefix("relay-runtime/"))
            if (fromModule.isDirectory) return fromModule
            current = current.parentFile
        }
        return null
    }

    /** Raw `nodeJson` for a generated artifact, e.g. `FixturesFeed_query`. */
    fun nodeJson(name: String): String = File(dir, "$name.node.json").readText()
}
