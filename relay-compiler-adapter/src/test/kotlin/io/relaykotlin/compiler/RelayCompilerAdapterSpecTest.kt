package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.OperationKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RelayCompilerAdapterSpecTest {

    // S03-1 & S03-2: Parse Meta relay-compiler JS artifact & generate masked Kotlin code
    @Test
    fun parsesRelayCompilerFragmentArtifactAndGeneratesMaskedKotlin() {
        val relayCompilerJsOutput = """
            /**
             * @generated SignedSource<<12345>>
             */
            "use strict";
            var node = {
              "kind": "Fragment",
              "name": "PostCard_post",
              "type": "Post",
              "argumentDefinitions": [],
              "selections": [
                { "kind": "ScalarField", "name": "title", "alias": null, "args": null, "storageKey": null },
                { "kind": "FragmentSpread", "name": "AuthorBadge_author", "args": null }
              ]
            };
            module.exports = node;
        """.trimIndent()

        val parsed = RelayArtifactParser.parse(relayCompilerJsOutput)
        val fragArtifact = assertIs<ParsedRelayArtifact.FragmentArtifact>(parsed)
        assertEquals("PostCard_post", fragArtifact.fragment.name)
        assertEquals("Post", fragArtifact.fragment.type)
        assertEquals(2, fragArtifact.fragment.selections.size)

        val kotlinCode = KotlinCodeGenerator.generate(parsed, "com.example.generated")
        assertTrue(kotlinCode.contains("interface PostCard_post_Key : FragmentRef<PostCard_post_Data>"))
        assertTrue(kotlinCode.contains("data class PostCard_post_Data("))
        assertTrue(kotlinCode.contains("AuthorBadge_author_Key"))
        assertTrue(kotlinCode.contains("object PostCard_post : RelayFragment<PostCard_post_Key, PostCard_post_Data>"))
    }

    @Test
    fun parsesRelayCompilerRequestArtifactAndGeneratesQuery() {
        val relayCompilerJson = """
            {
              "kind": "Request",
              "params": {
                "name": "FeedQuery",
                "operationKind": "query",
                "id": null,
                "text": "query FeedQuery { viewer { id } }"
              },
              "operation": {
                "kind": "Operation",
                "name": "FeedQuery",
                "argumentDefinitions": [],
                "selections": [
                  { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null }
                ]
              },
              "fragment": {
                "kind": "Fragment",
                "name": "FeedQuery",
                "type": "Query",
                "argumentDefinitions": [],
                "selections": [
                  { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null }
                ]
              }
            }
        """.trimIndent()

        val parsed = RelayArtifactParser.parse(relayCompilerJson)
        val reqArtifact = assertIs<ParsedRelayArtifact.RequestArtifact>(parsed)
        assertEquals("FeedQuery", reqArtifact.request.params.name)
        assertEquals(OperationKind.QUERY, reqArtifact.request.params.operationKind)

        val kotlinCode = KotlinCodeGenerator.generate(parsed, "com.example.generated")
        assertTrue(kotlinCode.contains("object FeedQuery : RelayQuery<FeedQuery.Data>"))
    }

    @Test
    fun parsesArgumentDefinitionsLinkedHandleAndGeneratesMutation() {
        val mutationJson = """
            {
              "kind": "Request",
              "params": {
                "name": "CreatePostMutation",
                "operationKind": "mutation",
                "id": "hash-123",
                "text": null
              },
              "operation": {
                "kind": "Operation",
                "name": "CreatePostMutation",
                "argumentDefinitions": [
                  { "kind": "LocalArgument", "name": "input", "defaultValue": null }
                ],
                "selections": [
                  {
                    "kind": "LinkedHandle",
                    "name": "posts",
                    "alias": null,
                    "args": [{ "kind": "Literal", "name": "first", "value": 10 }],
                    "handle": "connection",
                    "key": "Feed_posts",
                    "filters": ["order"]
                  }
                ]
              },
              "fragment": {
                "kind": "Fragment",
                "name": "CreatePostMutation",
                "type": "Mutation",
                "argumentDefinitions": [
                  { "kind": "LocalArgument", "name": "count", "defaultValue": 5 },
                  { "kind": "RootArgument", "name": "order" }
                ],
                "selections": [
                  { "kind": "ScalarField", "name": "clientMutationId", "alias": null, "args": null, "storageKey": null }
                ]
              }
            }
        """.trimIndent()

        val parsed = RelayArtifactParser.parse(mutationJson)
        val req = assertIs<ParsedRelayArtifact.RequestArtifact>(parsed).request
        assertEquals(OperationKind.MUTATION, req.params.operationKind)
        assertEquals("hash-123", req.params.id)
        assertEquals(2, req.fragment.argumentDefinitions.size)
        assertEquals(1, req.operation.selections.size)

        val kotlinCode = KotlinCodeGenerator.generate(parsed, "com.example.mutations")
        assertTrue(kotlinCode.contains("object CreatePostMutation : RelayMutation<CreatePostMutation.Data>"))
        assertTrue(kotlinCode.contains("id = \"hash-123\""))
        assertTrue(kotlinCode.contains("NormalizationSelection.LinkedHandle"))
    }

    @Test
    fun generatesNestedDataClassesForLinkedFieldsWithFragmentSpread() {
        val nestedQueryJson = """
            {
              "kind": "Request",
              "params": {
                "name": "ViewerFeedQuery",
                "operationKind": "query",
                "id": null,
                "text": "query ViewerFeedQuery { viewer { id posts { id } } }"
              },
              "operation": {
                "kind": "Operation",
                "name": "ViewerFeedQuery",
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
                      { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null }
                    ]
                  }
                ]
              },
              "fragment": {
                "kind": "Fragment",
                "name": "ViewerFeedQuery",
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
                      { "kind": "FragmentSpread", "name": "ViewerHeader_viewer", "args": null }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val parsed = RelayArtifactParser.parse(nestedQueryJson)
        val kotlinCode = KotlinCodeGenerator.generate(parsed, "com.example.feed")
        assertTrue(kotlinCode.contains("data class Data_Viewer("))
        assertTrue(kotlinCode.contains("ViewerHeader_viewer_Key"))
        assertTrue(kotlinCode.contains("val viewer: Data_Viewer?"))
        assertTrue(kotlinCode.contains("NormalizationSelection.LinkedField"))
    }

    @Test
    fun parsesRequiredCatchAndRefetchableConnectionMetadata() {
        val paginationFragJson = """
            {
              "kind": "Fragment",
              "name": "FeedList_query",
              "type": "Query",
              "argumentDefinitions": [],
              "metadata": {
                "refetch": {
                  "operation": "FeedListRefetchQuery.graphql",
                  "connection": {
                    "key": "FeedList_posts",
                    "path": ["posts"],
                    "forward": { "count": "count", "cursor": "cursor" },
                    "backward": null
                  }
                }
              },
              "selections": [
                {
                  "kind": "RequiredField",
                  "action": "THROW",
                  "path": "title",
                  "field": { "kind": "ScalarField", "name": "title", "alias": null, "args": null, "storageKey": null }
                },
                {
                  "kind": "CatchField",
                  "to": "RESULT",
                  "field": { "kind": "ScalarField", "name": "subtitle", "alias": null, "args": null, "storageKey": null }
                }
              ]
            }
        """.trimIndent()

        val parsed = RelayArtifactParser.parse(paginationFragJson)
        val frag = assertIs<ParsedRelayArtifact.FragmentArtifact>(parsed)
        assertEquals("FeedListRefetchQuery", frag.refetchMetadata?.refetchQueryName)
        assertEquals("FeedList_posts", frag.refetchMetadata?.pagination?.connectionKey)
        assertEquals(listOf("posts"), frag.refetchMetadata?.pagination?.connectionPath)

        val kotlinCode = KotlinCodeGenerator.generate(parsed, "com.example.feed")
        assertTrue(kotlinCode.contains("RelayPaginationFragment<FeedList_query_Key, FeedList_query_Data>"))
        assertTrue(kotlinCode.contains("override val refetchQuery: RelayQuery<*> = FeedListRefetchQuery"))
        assertTrue(kotlinCode.contains("ReaderSelection.RequiredField"))
        assertTrue(kotlinCode.contains("ReaderSelection.CatchField"))
    }

    @Test
    fun parsesSplitOperationScalarHandleDeferStreamAndPluralMetadata() {
        val splitOpJson = """
            {
              "kind": "SplitOperation",
              "name": "PostDetail_defer",
              "argumentDefinitions": [],
              "selections": [
                { "kind": "ScalarHandle", "name": "id", "alias": null, "args": null, "handle": "deleteRecord", "key": "", "filters": null },
                { "kind": "Defer", "label": "Bio_defer", "selections": [{ "kind": "ScalarField", "name": "bio", "alias": null, "args": null, "storageKey": null }] },
                { "kind": "Stream", "label": "Comments_stream", "selections": [{ "kind": "ScalarField", "name": "comments", "alias": null, "args": null, "storageKey": null }] }
              ]
            }
        """.trimIndent()

        val parsed = RelayArtifactParser.parse(splitOpJson)
        val split = assertIs<ParsedRelayArtifact.SplitOperationArtifact>(parsed)
        assertEquals("PostDetail_defer", split.operation.name)
        assertEquals(3, split.operation.selections.size)

        val code = KotlinCodeGenerator.generate(parsed, "com.example.split")
        assertTrue(code.contains("NormalizationSelection.ScalarHandle"))
        assertTrue(code.contains("NormalizationSelection.Defer"))
        assertTrue(code.contains("NormalizationSelection.Stream"))
    }
}
