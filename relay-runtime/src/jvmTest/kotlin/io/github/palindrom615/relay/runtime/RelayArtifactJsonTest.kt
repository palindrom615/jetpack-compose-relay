package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `RelayArtifactJson` against real fork-compiler `nodeJson` fixtures
 * (see `src/jvmTest/resources/node-json/README.md`).
 */
class RelayArtifactJsonTest {

    @Test
    fun parsesSampleRequest() {
        val request = RelayArtifactJson.parseRequest(NodeJsonFixtures.nodeJson("SampleViewerQuery"))
        assertEquals("SampleViewerQuery", request.params.name)
        assertEquals(OperationKind.QUERY, request.params.operationKind)
        assertEquals("74aca5d1f2f1ded42b30e3e2fe8a352f", request.params.cacheID)
        assertNull(request.params.id)
        assertTrue(request.params.text!!.contains("...SampleViewer_user"))
        assertNull(request.params.metadata)

        val readerViewer = assertIs<ReaderSelection.LinkedField>(request.fragment.selections.single())
        assertEquals("viewer", readerViewer.name)
        assertEquals("User", readerViewer.concreteType)
        assertEquals(
            listOf("id", "SampleViewer_user"),
            readerViewer.selections.map {
                when (it) {
                    is ReaderSelection.ScalarField -> it.name
                    is ReaderSelection.FragmentSpread -> it.name
                    else -> error("unexpected selection $it")
                }
            },
        )
        val normViewer = assertIs<NormalizationSelection.LinkedField>(request.operation.selections.single())
        assertEquals(
            listOf("id", "name", "postCount", "joinedAt"),
            normViewer.selections.map { (it as NormalizationSelection.ScalarField).name },
        )
    }

    @Test
    fun parsesSampleFragment() {
        val fragment = RelayArtifactJson.parseFragment(NodeJsonFixtures.nodeJson("SampleViewer_user"))
        assertEquals("SampleViewer_user", fragment.name)
        assertEquals("User", fragment.type)
        assertEquals(
            listOf("id", "name", "postCount", "joinedAt"),
            fragment.selections.map { (it as ReaderSelection.ScalarField).name },
        )
    }

    @Test
    fun parsesRefetchableConnectionFragmentMetadata() {
        val artifact = RelayArtifactJson.parseFragmentArtifact(
            NodeJsonFixtures.nodeJson("FixturesFeed_query"),
        )
        assertEquals("FixturesFeed_query", artifact.fragment.name)
        // parseFragment is exactly the artifact's fragment.
        assertEquals(
            artifact.fragment,
            RelayArtifactJson.parseFragment(NodeJsonFixtures.nodeJson("FixturesFeed_query")),
        )
        val refetch = artifact.refetchMetadata!!
        // metadata.refetch.operation is a {"__graphqlModule": ...} marker.
        assertEquals("FixturesFeedPaginationQuery", refetch.refetchQueryName)
        val pagination = refetch.pagination!!
        assertEquals("FixturesFeed_feed", pagination.connectionKey)
        assertEquals(listOf("feed"), pagination.connectionPath)
        assertEquals("count", pagination.countVariable)
        assertEquals("cursor", pagination.cursorVariable)
        assertEquals(false, artifact.isPlural)
        assertEquals(false, artifact.isInline)
    }

    @Test
    fun parsesUserConnectionRefetchMetadata() {
        val artifact = RelayArtifactJson.parseFragmentArtifact(
            NodeJsonFixtures.nodeJson("FixturesUserPosts_user"),
        )
        assertEquals("FixturesUserPostsPaginationQuery", artifact.refetchMetadata?.refetchQueryName)
        assertEquals("FixturesUserPosts_posts", artifact.refetchMetadata?.pagination?.connectionKey)
        assertEquals(listOf("posts"), artifact.refetchMetadata?.pagination?.connectionPath)
    }

    @Test
    fun mapsClientEdgeMarkersToRuntimeNames() {
        val fragment = RelayArtifactJson.parseFragment(
            NodeJsonFixtures.nodeJson("FixturesClientEdgeUser_user"),
        )
        val serverEdge = fragment.selections
            .filterIsInstance<ReaderSelection.ClientEdgeToServerObject>().single()
        // operation: {"__graphqlModule": "ClientEdgeQuery_..._bestFriend"}
        assertEquals(
            "ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend",
            serverEdge.operationName,
        )
        assertNull(serverEdge.operation)
        // resolverModule: {"__jsModule": "../src/FixturesClientEdges.js",
        //                  "importName": "bestFriend"}
        assertEquals("FixturesClientEdges.bestFriend", serverEdge.backingField.resolverModule)

        val clientEdge = fragment.selections
            .filterIsInstance<ReaderSelection.ClientEdgeToClientObject>().single()
        assertEquals("FixturesClientEdges.profile", clientEdge.backingField.resolverModule)
        // Weak-type edge: modelResolvers is null and the field resolvers in
        // the linked field carry {"__relayResolverModel": ...} markers
        // wrapping the resolverFn __jsModule.
        assertTrue(clientEdge.modelResolvers.isEmpty())
        val displayName = clientEdge.linkedField.selections
            .filterIsInstance<ReaderSelection.RelayResolver>()
            .single { it.name == "displayName" }
        assertEquals("FixturesClientEdges.displayName", displayName.resolverModule)
    }

    @Test
    fun parsesClientEdgeRequestWithMarkers() {
        val request = RelayArtifactJson.parseRequest(
            NodeJsonFixtures.nodeJson("FixturesClientEdgeQuery"),
        )
        assertEquals("FixturesClientEdgeQuery", request.params.name)
        assertTrue(request.params.cacheID != null)
        val resolvers = mutableListOf<ReaderSelection.RelayResolver>()
        fun collect(selections: List<ReaderSelection>) {
            for (sel in selections) {
                when (sel) {
                    is ReaderSelection.RelayResolver -> resolvers += sel
                    is ReaderSelection.LinkedField -> collect(sel.selections)
                    is ReaderSelection.ClientEdgeToClientObject -> {
                        resolvers += sel.backingField
                        resolvers += sel.modelResolvers.values
                        collect(sel.linkedField.selections)
                    }
                    is ReaderSelection.ClientEdgeToServerObject -> {
                        resolvers += sel.backingField
                        collect(sel.linkedField.selections)
                    }
                    is ReaderSelection.InlineFragment -> collect(sel.selections)
                    is ReaderSelection.ClientExtension -> collect(sel.selections)
                    else -> Unit
                }
            }
        }
        collect(request.fragment.selections)
        assertTrue(resolvers.isNotEmpty())
        assertTrue(
            resolvers.all { it.resolverModule?.startsWith("FixturesClientEdges.") == true },
            "unexpected resolverModules: ${resolvers.map { it.resolverModule }}",
        )
    }

    @Test
    fun unwrapsReaderDeferAndKeepsNormalizationDefer() {
        val fragment = RelayArtifactJson.parseFragment(NodeJsonFixtures.nodeJson("Split_user"))
        assertEquals(
            listOf("id", "name", "Split_friend"),
            fragment.selections.map {
                when (it) {
                    is ReaderSelection.ScalarField -> it.name
                    is ReaderSelection.FragmentSpread -> it.name
                    else -> error("unexpected selection $it")
                }
            },
        )
        val request = RelayArtifactJson.parseRequest(NodeJsonFixtures.nodeJson("SplitQuery"))
        fun hasDefer(selections: List<NormalizationSelection>): Boolean = selections.any {
            it is NormalizationSelection.Defer ||
                (it is NormalizationSelection.LinkedField && hasDefer(it.selections))
        }
        assertTrue(hasDefer(request.operation.selections))
    }

    @Test
    fun parsesSplitOperation() {
        val operation = RelayArtifactJson.parseSplitOperation(
            """
            {
              "kind": "SplitOperation",
              "name": "PostDetail_defer",
              "argumentDefinitions": [],
              "selections": [
                { "kind": "ScalarHandle", "name": "id", "alias": null, "args": null,
                  "handle": "deleteRecord", "key": "", "filters": null },
                { "kind": "Defer", "label": "Bio_defer", "if": null,
                  "selections": [{ "kind": "ScalarField", "name": "bio", "alias": null,
                                   "args": null, "storageKey": null }] },
                { "kind": "Stream", "label": "Comments_stream", "if": null,
                  "selections": [{ "kind": "ScalarField", "name": "comments", "alias": null,
                                   "args": null, "storageKey": null }] }
              ]
            }
            """.trimIndent(),
        )
        assertEquals("PostDetail_defer", operation.name)
        assertEquals(3, operation.selections.size)
        assertIs<NormalizationSelection.Defer>(operation.selections[1])
        assertIs<NormalizationSelection.Stream>(operation.selections[2])
    }

    @Test
    fun parsesUpdatableQueryAndPreloadableParameters() {
        val fragment = RelayArtifactJson.parseUpdatableQuery(
            """
            { "kind": "UpdatableQuery", "fragment": {
                "kind": "Fragment", "name": "FooQuery", "type": "Query",
                "argumentDefinitions": [], "metadata": null, "abstractKey": null,
                "selections": [{ "kind": "ScalarField", "name": "id", "alias": null,
                                 "args": null, "storageKey": null }] } }
            """.trimIndent(),
        )
        assertEquals("FooQuery", fragment.name)
        assertEquals(1, fragment.selections.size)

        val params = RelayArtifactJson.parsePreloadableParameters(
            """
            { "kind": "PreloadableConcreteRequest", "params": {
                "cacheID": "abc", "id": "123", "metadata": {}, "name": "FooQuery",
                "operationKind": "query", "text": null } }
            """.trimIndent(),
        )
        assertEquals("FooQuery", params.name)
        assertEquals("123", params.id)
        assertEquals("abc", params.cacheID)
    }

    @Test
    fun mapsExternalPersistedIdJsModuleMarker() {
        val params = RelayArtifactJson.parsePreloadableParameters(
            """
            { "kind": "PreloadableConcreteRequest", "params": {
                "cacheID": null,
                "id": { "__jsModule": "FooQueryId", "importName": "FooQueryId" },
                "metadata": {}, "name": "FooQuery",
                "operationKind": "query", "text": null } }
            """.trimIndent(),
        )
        assertEquals("FooQueryId", params.id)
    }

    @Test
    fun inlineDataFragmentArtifactFailsFastWithKind() {
        val error = assertFailsWith<IllegalStateException> {
            RelayArtifactJson.parseFragment(NodeJsonFixtures.nodeJson("FixturesInlineUser_user"))
        }
        assertTrue(error.message!!.contains("InlineDataFragment"), error.message)
    }

    @Test
    fun wrongKindAndUnknownKindsFailFast() {
        val wrongKind = assertFailsWith<IllegalStateException> {
            RelayArtifactJson.parseRequest(NodeJsonFixtures.nodeJson("SampleViewer_user"))
        }
        assertTrue(wrongKind.message!!.contains("Fragment"), wrongKind.message)

        val unknownSelection = assertFailsWith<IllegalStateException> {
            RelayArtifactJson.parseFragment(
                """
                { "kind": "Fragment", "name": "F", "type": "Query",
                  "argumentDefinitions": [], "metadata": null,
                  "selections": [{ "kind": "ModuleImport", "documentName": "F",
                    "fragmentName": "F", "fragmentPropName": "f", "args": null,
                    "componentModuleProvider": { "__dynamicImport": "F.react" } }] }
                """.trimIndent(),
            )
        }
        assertTrue(unknownSelection.message!!.contains("ModuleImport"), unknownSelection.message)
    }

    @Test
    fun unsupportedMarkersFailFast() {
        // __relayResolverModel whose resolverFn is a __propertyAccessor has
        // no Kotlin module to register; refuse instead of guessing.
        val propertyAccessor = assertFailsWith<IllegalStateException> {
            RelayArtifactJson.parseFragment(
                """
                { "kind": "Fragment", "name": "F", "type": "User",
                  "argumentDefinitions": [], "metadata": null,
                  "selections": [{ "kind": "RelayResolver", "name": "label",
                    "alias": null, "args": null, "fragment": null, "path": "label",
                    "resolverModule": { "__relayResolverModel": {
                      "graphqlModuleName": "F", "graphqlModulePath": "F",
                      "resolverFn": { "__propertyAccessor": "label" } } } }] }
                """.trimIndent(),
            )
        }
        assertTrue(propertyAccessor.message!!.contains("__propertyAccessor"), propertyAccessor.message)

        // A marker object where a literal argument value belongs.
        val markerValue = assertFailsWith<IllegalStateException> {
            RelayArtifactJson.parseFragment(
                """
                { "kind": "Fragment", "name": "F", "type": "Query",
                  "argumentDefinitions": [], "metadata": null,
                  "selections": [{ "kind": "ScalarField", "name": "field",
                    "alias": null, "storageKey": null,
                    "args": [{ "kind": "Literal", "name": "arg",
                               "value": { "__variable": "x" } }] }] }
                """.trimIndent(),
            )
        }
        assertTrue(markerValue.message!!.contains("__variable"), markerValue.message)
    }

    @Test
    fun readsForkEnrichmentKeysWhenPresent() {
        // The fork may enrich nodeJson beyond the JS artifact shape:
        // scalar concreteType, inline-fragment possibleTypes, and
        // field-level throwOnFieldError must be read when present
        // (absent keys keep the JS-artifact defaults).
        val fragment = RelayArtifactJson.parseFragment(
            """
            { "kind": "Fragment", "name": "F", "type": "Query",
              "argumentDefinitions": [], "metadata": null,
              "selections": [
                { "kind": "ScalarField", "name": "joinedAt", "alias": null,
                  "args": null, "storageKey": null, "concreteType": "DateTime",
                  "throwOnFieldError": true },
                { "kind": "LinkedField", "name": "viewer", "alias": null,
                  "args": null, "storageKey": null, "plural": false,
                  "concreteType": "User", "throwOnFieldError": true,
                  "selections": [
                    { "kind": "InlineFragment", "type": "Node",
                      "abstractKey": "__isNode",
                      "possibleTypes": ["User", "Post"],
                      "selections": [] } ] } ] }
            """.trimIndent(),
        )
        val scalar = assertIs<ReaderSelection.ScalarField>(fragment.selections[0])
        assertEquals("DateTime", scalar.concreteType)
        assertEquals(true, scalar.throwOnFieldError)
        val linked = assertIs<ReaderSelection.LinkedField>(fragment.selections[1])
        assertEquals(true, linked.throwOnFieldError)
        val inline = assertIs<ReaderSelection.InlineFragment>(linked.selections.single())
        assertEquals(setOf("User", "Post"), inline.possibleTypes)

        val operation = RelayArtifactJson.parseSplitOperation(
            """
            { "kind": "SplitOperation", "name": "Op", "argumentDefinitions": [],
              "selections": [
                { "kind": "ScalarField", "name": "joinedAt", "alias": null,
                  "args": null, "storageKey": null, "concreteType": "DateTime" },
                { "kind": "InlineFragment", "type": "Node",
                  "abstractKey": "__isNode", "possibleTypes": ["User"],
                  "selections": [] } ] }
            """.trimIndent(),
        )
        val normScalar = assertIs<NormalizationSelection.ScalarField>(operation.selections[0])
        assertEquals("DateTime", normScalar.concreteType)
        val normInline = assertIs<NormalizationSelection.InlineFragment>(operation.selections[1])
        assertEquals(setOf("User"), normInline.possibleTypes)
    }

    @Test
    fun refetchOperationStringFormStillParses() {
        // Adapter JS-artifact shape: require('./X.graphql') reduced to the
        // file-name string by the extractor before delegation.
        val artifact = RelayArtifactJson.parseFragmentArtifact(
            """
            { "kind": "Fragment", "name": "Feed_query", "type": "Query",
              "argumentDefinitions": [], "selections": [],
              "metadata": { "plural": true, "refetch": {
                "connection": null, "fragmentPathInResult": [],
                "operation": "FeedPaginationQuery.graphql" } } }
            """.trimIndent(),
        )
        assertEquals("FeedPaginationQuery", artifact.refetchMetadata?.refetchQueryName)
        assertEquals(true, artifact.isPlural)
    }
}
