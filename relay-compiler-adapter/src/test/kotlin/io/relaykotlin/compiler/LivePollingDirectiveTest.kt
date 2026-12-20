package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.textForNetwork
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertIs

/**
 * Loop5 L5-3: `@live`/`@client_polling` directive support.
 *
 * Real-fixture expectations are the pinned official relay-compiler
 * 21.0.1 lowering (verified experimentally, see
 * docs/live-polling-and-entrypoints.md): `@client_polling(interval:)`
 * -> `params.metadata.live.polling_interval`; `@live` alone ->
 * `params.metadata = {}` with the directive retained in the operation
 * text (declared in the fixture schema.graphql), recovered by the
 * parser. Synthetic artifacts cover the metadata-only (client-schema
 * declaration), text-only fallback, and fail-fast shapes.
 */
class LivePollingDirectiveTest {

    private fun request(name: String): ConcreteRequest =
        assertIs<ParsedRelayArtifact.RequestArtifact>(RelayCompilerFixtures.parse(name)).request

    @Test
    fun realFixturesCarryLivePollingMetadata() {
        val live = request("FixturesLiveQuery.graphql.js")
        assertEquals(null, live.params.metadata?.live?.pollingIntervalMs)
        assertTrue(live.params.metadata?.live != null, "@live must surface as live metadata")
        assertTrue(live.params.text!!.contains("@live"))
        assertEquals(
            "query FixturesLiveQuery {\n  viewer {\n    id\n    name\n  }\n}\n",
            live.params.textForNetwork(),
        )

        val polling = request("FixturesPollingQuery.graphql.js")
        assertEquals(5_000L, polling.params.metadata?.live?.pollingIntervalMs)
        assertEquals(
            "query FixturesPollingQuery {\n  viewer {\n    id\n    name\n  }\n}\n",
            polling.params.textForNetwork(),
        )

        // Both directives: compiler metadata carries only the interval.
        val both = request("FixturesLivePollingQuery.graphql.js")
        assertEquals(2_000L, both.params.metadata?.live?.pollingIntervalMs)
        assertEquals(
            "query FixturesLivePollingQuery {\n  viewer {\n    id\n    name\n  }\n}\n",
            both.params.textForNetwork(),
        )

        // Plain operations have no metadata.
        assertNull(request("FixturesQuery.graphql.js").params.metadata)
    }

    @Test
    fun codegenEmitsMetadataOnlyWhenPresent() {
        val polling = KotlinCodeGenerator.generate(
            RelayCompilerFixtures.parse("FixturesPollingQuery.graphql.js"), "com.example.generated",
        )
        assertTrue(
            polling.contains(
                "metadata = RequestMetadata(live = LiveQueryMetadata(pollingIntervalMs = 5000L))",
            ),
            polling,
        )
        val live = KotlinCodeGenerator.generate(
            RelayCompilerFixtures.parse("FixturesLiveQuery.graphql.js"), "com.example.generated",
        )
        assertTrue(
            live.contains(
                "metadata = RequestMetadata(live = LiveQueryMetadata(pollingIntervalMs = null))",
            ),
            live,
        )
        val plain = KotlinCodeGenerator.generate(
            RelayCompilerFixtures.parse("FixturesQuery.graphql.js"), "com.example.generated",
        )
        assertTrue(!plain.contains("RequestMetadata"), plain)
    }

    // --- Synthetic artifacts ---

    private fun artifact(
        name: String = "SyntheticQuery",
        operationKind: String = "query",
        metadataJson: String = "{}",
        text: String?,
    ): String {
        val textJson = text?.let {
            "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        } ?: "null"
        return """
        {
          "kind": "Request",
          "fragment": {
            "argumentDefinitions": [], "kind": "Fragment", "metadata": null,
            "name": "$name", "selections": [], "type": "Query", "abstractKey": null
          },
          "operation": {
            "argumentDefinitions": [], "kind": "Operation",
            "name": "$name", "selections": []
          },
          "params": {
            "cacheID": "abc", "id": null, "metadata": $metadataJson,
            "name": "$name", "operationKind": "$operationKind", "text": $textJson
          }
        }
        """.trimIndent()
    }

    private fun parse(artifact: String): ConcreteRequest =
        assertIs<ParsedRelayArtifact.RequestArtifact>(RelayArtifactParser.parse(artifact)).request

    @Test
    fun metadataOnlyPollingParsesWhenTextWasStrippedByClientSchema() {
        // Declared via schemaExtensions: compiler strips the directive
        // from the text but still emits polling_interval metadata.
        val request = parse(
            artifact(
                metadataJson = """{"live": {"polling_interval": 3000}}""",
                text = "query SyntheticQuery {\n  viewer { id }\n}\n",
            ),
        )
        assertEquals(3_000L, request.params.metadata?.live?.pollingIntervalMs)
    }

    @Test
    fun textOnlyPollingFallsBackToLiteralInterval() {
        val request = parse(
            artifact(
                metadataJson = "{}",
                text = "query SyntheticQuery @client_polling(interval: 750) {\n  viewer { id }\n}\n",
            ),
        )
        assertEquals(750L, request.params.metadata?.live?.pollingIntervalMs)
    }

    @Test
    fun unknownMetadataKeysAreIgnored() {
        val request = parse(
            artifact(
                metadataJson = """{"live": {"polling_interval": 1000, "config_id": "x"}, "other": true}""",
                text = "query SyntheticQuery {\n  viewer { id }\n}\n",
            ),
        )
        assertEquals(1_000L, request.params.metadata?.live?.pollingIntervalMs)

        val plain = parse(
            artifact(
                metadataJson = """{"other": {"nested": 1}}""",
                text = "query SyntheticQuery {\n  viewer { id }\n}\n",
            ),
        )
        assertNull(plain.params.metadata)
    }

    @Test
    fun invalidIntervalsFailFast() {
        val zero = assertFailsWith<IllegalArgumentException> {
            parse(
                artifact(
                    metadataJson = """{"live": {"polling_interval": 0}}""",
                    text = "query SyntheticQuery @client_polling(interval: 0) { viewer { id } }",
                ),
            )
        }
        assertTrue(zero.message!!.contains("SyntheticQuery"), zero.message)
        assertTrue(zero.message!!.contains("positive"), zero.message)

        val negative = assertFailsWith<IllegalArgumentException> {
            parse(
                artifact(
                    text = "query SyntheticQuery @client_polling(interval: -5) { viewer { id } }",
                ),
            )
        }
        assertTrue(negative.message!!.contains("-5"), negative.message)

        val fractional = assertFailsWith<IllegalStateException> {
            parse(
                artifact(
                    metadataJson = """{"live": {"polling_interval": 1500.5}}""",
                    text = "query SyntheticQuery { viewer { id } }",
                ),
            )
        }
        assertTrue(fractional.message!!.contains("polling_interval"), fractional.message)
    }

    @Test
    fun pollingWithoutLiteralIntervalOrMetadataFailsFast() {
        val error = assertFailsWith<IllegalStateException> {
            parse(
                artifact(
                    text = "query SyntheticQuery @client_polling { viewer { id } }",
                ),
            )
        }
        assertTrue(error.message!!.contains("directive @client_polling"), error.message)
    }

    @Test
    fun livePollingOnNonQueryFailsFast() {
        val mutation = assertFailsWith<IllegalArgumentException> {
            parse(
                artifact(
                    name = "SyntheticMutation",
                    operationKind = "mutation",
                    text = "mutation SyntheticMutation @client_polling(interval: 1000) { doIt }",
                ),
            )
        }
        assertTrue(mutation.message!!.contains("only supported on queries"), mutation.message)

        val subscription = assertFailsWith<IllegalArgumentException> {
            parse(
                artifact(
                    name = "SyntheticSubscription",
                    operationKind = "subscription",
                    metadataJson = """{"live": {"polling_interval": 1000}}""",
                    text = "subscription SyntheticSubscription { postAdded { id } }",
                ),
            )
        }
        assertTrue(subscription.message!!.contains("only supported on queries"), subscription.message)
    }

    @Test
    fun malformedLiveMetadataFailsFast() {
        val error = assertFailsWith<IllegalStateException> {
            parse(
                artifact(
                    metadataJson = """{"live": 42}""",
                    text = "query SyntheticQuery { viewer { id } }",
                ),
            )
        }
        assertTrue(error.message!!.contains("metadata.live"), error.message)
    }
}
