package io.relaykotlin.compiler

import com.sun.net.httpserver.HttpServer
import io.relaykotlin.runtime.environment.RelayEnvironment
import io.relaykotlin.runtime.network.HttpGraphQLNetwork
import io.relaykotlin.runtime.network.JdkHttpTransport
import io.relaykotlin.runtime.store.ROOT_ID
import io.relaykotlin.runtime.store.SingularReaderSelector
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Full End-to-End integration test:
 * Meta relay-compiler JS artifacts -> RelayArtifactParser -> HttpGraphQLNetwork + JdkHttpTransport
 * -> live local HTTP GraphQL server -> RelayEnvironment + RelayStore -> Data Masking & Fragment Unmasking.
 */
class RelayEndToEndIntegrationTest {

    private val feedQueryJs = """
        /**
         * @generated SignedSource<<abcdef123456>>
         */
        "use strict";
        var node = {
          "kind": "Request",
          "params": {
            "name": "FeedQuery",
            "operationKind": "query",
            "id": null,
            "text": "query FeedQuery { viewer { id post { id title body } } }"
          },
          "operation": {
            "kind": "Operation",
            "name": "FeedQuery",
            "argumentDefinitions": [],
            "selections": [
              {
                "kind": "LinkedField",
                "name": "viewer",
                "alias": null,
                "args": null,
                "storageKey": null,
                "plural": false,
                "concreteType": "Viewer",
                "selections": [
                  { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null },
                  {
                    "kind": "LinkedField",
                    "name": "post",
                    "alias": null,
                    "args": null,
                    "storageKey": null,
                    "plural": false,
                    "concreteType": "Post",
                    "selections": [
                      { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null },
                      { "kind": "ScalarField", "name": "title", "alias": null, "args": null, "storageKey": null },
                      { "kind": "ScalarField", "name": "body", "alias": null, "args": null, "storageKey": null }
                    ]
                  }
                ]
              }
            ]
          },
          "fragment": {
            "kind": "Fragment",
            "name": "FeedQuery",
            "type": "Query",
            "argumentDefinitions": [],
            "selections": [
              {
                "kind": "LinkedField",
                "name": "viewer",
                "alias": null,
                "args": null,
                "storageKey": null,
                "plural": false,
                "concreteType": "Viewer",
                "selections": [
                  { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null },
                  {
                    "kind": "LinkedField",
                    "name": "post",
                    "alias": null,
                    "args": null,
                    "storageKey": null,
                    "plural": false,
                    "concreteType": "Post",
                    "selections": [
                      { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null },
                      { "kind": "FragmentSpread", "name": "PostCard_post", "args": null }
                    ]
                  }
                ]
              }
            ]
          }
        };
        module.exports = node;
    """.trimIndent()

    private val postCardFragmentJs = """
        /**
         * @generated SignedSource<<fedcba654321>>
         */
        "use strict";
        var node = {
          "kind": "Fragment",
          "name": "PostCard_post",
          "type": "Post",
          "argumentDefinitions": [],
          "selections": [
            { "kind": "ScalarField", "name": "title", "alias": null, "args": null, "storageKey": null },
            { "kind": "ScalarField", "name": "body", "alias": null, "args": null, "storageKey": null }
          ]
        };
        module.exports = node;
    """.trimIndent()

    @Test
    fun fullEndToEndPipelineFromRelayCompilerArtifactsThroughHttpToStore(@TempDir tempDir: File) = runBlocking {
        // 1. Parse Meta relay-compiler JS artifacts
        val request = assertIs<ParsedRelayArtifact.RequestArtifact>(RelayArtifactParser.parse(feedQueryJs)).request
        val postFragment = assertIs<ParsedRelayArtifact.FragmentArtifact>(RelayArtifactParser.parse(postCardFragmentJs)).fragment

        // 2. Also verify batch Kotlin codegen via RelayCompilerRunner
        val artifactDir = File(tempDir, "__generated__").apply { mkdirs() }
        val outDir = File(tempDir, "out").apply { mkdirs() }
        File(artifactDir, "FeedQuery.graphql.js").writeText(feedQueryJs)
        File(artifactDir, "PostCard_post.graphql.js").writeText(postCardFragmentJs)

        val generatedFiles = RelayCompilerRunner().generateKotlinFromArtifacts(artifactDir, outDir, "com.e2e.relay")
        assertEquals(2, generatedFiles.size)

        // 3. Spin up live local HTTP GraphQL server
        val server = HttpServer.create(InetSocketAddress(0), 0)
        server.createContext("/graphql") { exchange ->
            val payload = """
                {
                  "data": {
                    "viewer": {
                      "id": "v1",
                      "post": {
                        "id": "p1",
                        "title": "Relay on Jetpack Compose",
                        "body": "100% Data Masking & Normalized Store"
                      }
                    }
                  }
                }
            """.trimIndent().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()

        try {
            val env = RelayEnvironment(
                network = HttpGraphQLNetwork.create(
                    url = "http://127.0.0.1:${server.address.port}/graphql",
                    transport = JdkHttpTransport(),
                ),
            )

            // 4. Execute over HTTP and normalize into store
            env.execute(request)

            // 5. Parent read enforces Data Masking
            val rootSnap = env.store.lookup(SingularReaderSelector(ROOT_ID, request.fragment))
            assertFalse(rootSnap.isMissingData)
            @Suppress("UNCHECKED_CAST")
            val viewer = rootSnap.data?.get("viewer") as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val maskedPost = viewer["post"] as Map<String, Any?>
            assertEquals("p1", maskedPost["id"])
            assertNull(maskedPost["title"], "Parent must NOT see PostCard_post's title field")
            assertNull(maskedPost["body"], "Parent must NOT see PostCard_post's body field")
            assertEquals("p1", maskedPost["__id"])

            // 6. Unmask child fragment & verify reactivity
            val childSnap = env.store.lookup(SingularReaderSelector("p1", postFragment))
            assertEquals("Relay on Jetpack Compose", childSnap.data?.get("title"))
            assertEquals("100% Data Masking & Normalized Store", childSnap.data?.get("body"))

            var updatedTitle: String? = null
            val sub = env.store.subscribe(childSnap) { next ->
                updatedTitle = next.data?.get("title") as? String
            }
            env.commitUpdate { proxy ->
                proxy.get("p1")?.setValue("Updated Title", "title")
            }
            assertEquals("Updated Title", updatedTitle)
            sub.dispose()
        } finally {
            server.stop(0)
        }
    }
}
