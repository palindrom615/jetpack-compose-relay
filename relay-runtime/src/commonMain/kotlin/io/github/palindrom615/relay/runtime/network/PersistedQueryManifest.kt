package io.github.palindrom615.relay.runtime.network

import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A relay-compiler persisted query manifest, consumed as-is.
 *
 * With a local `persistConfig` (`{ "file": "./persisted-queries.json",
 * "algorithm": "MD5" | "SHA1" | "SHA256", "include_query_text": false }`)
 * relay-compiler writes the manifest file as a single JSON object mapping
 * persisted id -> operation text (keys sorted, pretty-printed, trailing
 * newline), and generated artifacts carry that id as `params.id` with
 * `params.text = null` (text is included only with
 * `include_query_text: true`; remote `persistConfig: { "url": ...,
 * "params": {...}, "headers": {...}, "includeQueryText": ... }` POSTs
 * each document to the server instead and writes no manifest file).
 *
 * The manifest is normally a server-side artifact — the server resolves
 * `doc_id` from it — but consuming it on the client covers the cases the
 * artifact alone cannot:
 *
 * - text-only artifacts (compiled without `persistConfig`, or
 *   `include_query_text` builds whose id was stripped) can send the
 *   persisted id instead of the full text ([PersistedQueryMode.DOC_ID_ONLY]);
 * - id-only artifacts can recover their text for
 *   [PersistedQueryMode.ID_AND_QUERY] and for the APQ registration retry,
 *   which otherwise has no text to register on a
 *   `PersistedQueryNotFound` miss.
 *
 * [resolve] is exact-match only (manifest text is the compiler's printed
 * operation text; no whitespace normalization) and falls back to the
 * unchanged parameters when the id/text is not in the manifest: a
 * `DOC_ID_ONLY` request then still sends its `doc_id`, and an APQ request
 * for an unknown id-only operation still cannot register. Lookup is by
 * persisted id and by operation text — the manifest carries no operation
 * names, so there is no name lookup.
 *
 * Ship the manifest JSON with the app (asset/resource) and parse it once:
 * `PersistedQueryManifest.parse(manifestJson)`, then pass it as
 * `persistedQueryManifest` to `HttpGraphQLNetwork.create`, the
 * environment builder `http(...)`, `OkHttpRelayNetwork.create` /
 * `IosRelayNetwork.create`, or `GraphQLWsSubscriptionClient`.
 */
public class PersistedQueryManifest private constructor(
    /** Persisted id -> operation text, as written by relay-compiler. */
    public val entries: Map<String, String>,
) {
    // Reverse index text -> id. Duplicate texts (same document persisted
    // under several ids, e.g. after an algorithm change) resolve to the
    // lexicographically smallest id so resolution is deterministic.
    private val idByText: Map<String, String> = buildMap {
        // this@PersistedQueryManifest: plain `entries` inside buildMap
        // would resolve to the builder map's own (empty) entries.
        for ((id, text) in this@PersistedQueryManifest.entries) {
            val existing = this[text]
            if (existing == null || id < existing) this[text] = id
        }
    }

    public val size: Int get() = entries.size

    /** Operation text persisted under [id], or null when not present. */
    public fun textForId(id: String): String? = entries[id]

    /** Persisted id for exactly [text], or null when not present. */
    public fun idForText(text: String): String? = idByText[text]

    /**
     * Fills in whichever of `params.id` / `params.text` is missing from
     * the manifest. Parameters with both or neither, and parameters whose
     * id/text is unknown to the manifest, are returned unchanged.
     */
    public fun resolve(params: RequestParameters): RequestParameters = when {
        params.id != null && params.text == null ->
            entries[params.id]?.let { params.copy(text = it) } ?: params
        params.id == null && params.text != null ->
            idByText[params.text]?.let { params.copy(id = it) } ?: params
        else -> params
    }

    override fun equals(other: Any?): Boolean =
        other is PersistedQueryManifest && entries == other.entries

    override fun hashCode(): Int = entries.hashCode()

    override fun toString(): String = "PersistedQueryManifest(size=$size)"

    public companion object {
        /**
         * Parses the relay-compiler manifest JSON (id -> text object).
         * Fails fast with [IllegalArgumentException] on anything else —
         * a non-object document, non-string values, or blank ids/texts —
         * instead of silently treating a corrupt manifest as empty the
         * way the compiler's local persister does on re-read.
         */
        public fun parse(json: String): PersistedQueryManifest {
            val parsed = try {
                Json.parseToJsonElement(json)
            } catch (e: Exception) {
                throw IllegalArgumentException(
                    "Persisted query manifest is not valid JSON: ${e.message}",
                    e,
                )
            }
            val obj = parsed as? JsonObject ?: throw IllegalArgumentException(
                "Persisted query manifest must be a JSON object mapping " +
                    "persisted id -> operation text (the relay-compiler " +
                    "persistConfig file format), got: ${json.take(80)}",
            )
            val entries = LinkedHashMap<String, String>(obj.size)
            for ((id, value) in obj) {
                val text = (value as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException(
                        "Persisted query manifest entry \"$id\" must map to " +
                            "the operation text string, got: $value",
                    )
                entries[id] = text
            }
            return of(entries)
        }

        /** Builds a manifest from an in-memory id -> text map. */
        public fun of(entries: Map<String, String>): PersistedQueryManifest {
            for ((id, text) in entries) {
                require(id.isNotBlank()) {
                    "Persisted query manifest id must not be blank"
                }
                require(text.isNotBlank()) {
                    "Persisted query manifest text for id \"$id\" must not be blank"
                }
            }
            return PersistedQueryManifest(LinkedHashMap(entries))
        }
    }
}
