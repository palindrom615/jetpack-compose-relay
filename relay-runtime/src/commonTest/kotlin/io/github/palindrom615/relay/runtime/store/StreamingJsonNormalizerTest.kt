package io.github.palindrom615.relay.runtime.store

import io.github.palindrom615.relay.runtime.RelayInternalApi
import io.github.palindrom615.relay.runtime.network.GraphQLJsonCodec
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationArgumentDefinition
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(RelayInternalApi::class)
class StreamingJsonNormalizerTest {

    @Test
    fun streamingMatchesTreeDecodeNormalizerOnComplexPayload() {
        val operation = NormalizationOperation(
            name = "StreamTestQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "posts",
                    storageKey = "posts",
                    plural = true,
                    concreteType = "Post",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id", storageKey = "id"),
                        NormalizationSelection.ScalarField("title", storageKey = "title"),
                        NormalizationSelection.ScalarField("likeCount", storageKey = "likeCount"),
                        NormalizationSelection.ScalarField("score", storageKey = "score"),
                        NormalizationSelection.ScalarField("published", storageKey = "published"),
                        NormalizationSelection.ScalarField("tags", storageKey = "tags"),
                        NormalizationSelection.Condition(
                            condition = "includeBody",
                            passingValue = true,
                            selections = listOf(
                                NormalizationSelection.ScalarField("body", storageKey = "body"),
                            ),
                        ),
                        NormalizationSelection.LinkedField(
                            name = "author",
                            storageKey = "author",
                            plural = false,
                            concreteType = "User",
                            selections = listOf(
                                NormalizationSelection.ScalarField("id", storageKey = "id"),
                                NormalizationSelection.ScalarField("name", storageKey = "name"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        // Intentionally puts "id" and "__typename" after other fields, includes
        // escaped strings, unselected fields, null linked field, and Int/Double/Boolean/List.
        val json = """
            {
              "extensions": {"traceId": "abc"},
              "data": {
                "ignoredTop": [1, 2, {"nested": true}],
                "posts": [
                  {
                    "title": "Hello \"World\"\nLine2",
                    "likeCount": 42,
                    "score": 3.5,
                    "published": true,
                    "tags": ["kotlin", "relay"],
                    "body": "Included body",
                    "author": {
                      "name": "Alice",
                      "id": "user:1"
                    },
                    "extraUnused": {"a": 1},
                    "id": "post:1",
                    "__typename": "Post"
                  },
                  {
                    "id": "post:2",
                    "title": "Second",
                    "likeCount": 0,
                    "score": 0.0,
                    "published": false,
                    "tags": [],
                    "body": "Second body",
                    "author": null
                  }
                ]
              }
            }
        """.trimIndent()

        val variables = mapOf("includeBody" to true)

        // Tree reference: explicit JsonObject decode (decodeResponse(String)
        // now carries raw text for streaming, loop4 L4-2).
        val treeResponse = GraphQLJsonCodec.decodeResponse(Json.parseToJsonElement(json).jsonObject)
        val treeResult = RelayResponseNormalizer(RecordSource())
            .normalize(operation, variables, treeResponse.dataJson!!)

        val streamResult = StreamingJsonNormalizer(RecordSource())
            .normalizeResponseJson(operation, variables, json)

        assertEquals(treeResult.recordSource.size(), streamResult.recordSource.size())
        for ((id, expectedRecord) in treeResult.recordSource.entries()) {
            val actualRecord = streamResult.recordSource.get(id)
            assertEquals(expectedRecord, actualRecord, "Mismatch for record $id")
        }
    }

    // --- loop4 L4-1 differential tests vs RelayResponseNormalizer ---

    /**
     * Normalizes [dataJson] with both normalizers (tree via the decoded
     * JsonObject, streaming via the raw string) and asserts identical record
     * sources and handle payloads.
     */
    private fun assertDifferential(
        operation: NormalizationOperation,
        variables: Map<String, Any?> = emptyMap(),
        dataJson: String,
        existing: () -> RecordSource = { RecordSource() },
    ): StreamingNormalizationResult {
        val treeData = GraphQLJsonCodec.decodeResponse(
            Json.parseToJsonElement("""{"data":$dataJson}""").jsonObject,
        ).dataJson
        assertNotNull(treeData)
        val treeResult = RelayResponseNormalizer(existing()).normalize(operation, variables, treeData)
        val streamResult = StreamingJsonNormalizer(existing())
            .normalizeDataJson(operation, variables, dataJson)
        assertEquals(
            treeResult.recordSource.entries(),
            streamResult.recordSource.entries(),
            "Record sources differ for data=$dataJson",
        )
        assertEquals(
            treeResult.handlePayloads,
            streamResult.handlePayloads,
            "Handle payloads differ for data=$dataJson",
        )
        return streamResult
    }

    private fun connectionOperation(handleFirst: Boolean = false): NormalizationOperation {
        val field = NormalizationSelection.LinkedField(
            name = "posts",
            args = listOf(
                NormalizationArgument.Variable("first", "first"),
                NormalizationArgument.Variable("after", "after"),
            ),
            concreteType = "PostConnection",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "edges",
                    plural = true,
                    concreteType = "PostEdge",
                    selections = listOf(
                        NormalizationSelection.ScalarField("cursor"),
                        NormalizationSelection.LinkedField(
                            name = "node",
                            concreteType = "Post",
                            selections = listOf(
                                NormalizationSelection.ScalarField("id"),
                                NormalizationSelection.ScalarField("title"),
                            ),
                        ),
                    ),
                ),
                NormalizationSelection.LinkedField(
                    name = "pageInfo",
                    concreteType = "PageInfo",
                    selections = listOf(
                        NormalizationSelection.ScalarField("hasNextPage"),
                        NormalizationSelection.ScalarField("endCursor"),
                    ),
                ),
            ),
        )
        val handle = NormalizationSelection.LinkedHandle(
            name = "posts",
            args = listOf(
                NormalizationArgument.Variable("first", "first"),
                NormalizationArgument.Variable("after", "after"),
            ),
            handle = "connection",
            key = "Feed_posts",
        )
        return NormalizationOperation(
            name = "FeedQuery",
            selections = if (handleFirst) listOf(handle, field) else listOf(field, handle),
        )
    }

    @Test
    fun connectionHandleFieldValueComesFromPayload() {
        val variables = mapOf<String, Any?>("first" to 1, "after" to null)
        val data = """
            {"posts":{"edges":[{"cursor":"c1","node":{"id":"p1","title":"First"}}],
             "pageInfo":{"hasNextPage":true,"endCursor":"c1"}}}
        """.trimIndent()
        for (handleFirst in listOf(false, true)) {
            val result = assertDifferential(connectionOperation(handleFirst), variables, data)
            val payload = result.handlePayloads.single()
            assertEquals("client:root:posts(first:1)", payload.fieldValue)
            assertEquals("__Feed_posts_connection", payload.handleKey)
            assertEquals("posts(first:1)", payload.fieldKey)
        }

        // Explicit null must not resurrect a stale connection ID.
        val staleRoot = {
            RecordSource(
                mapOf(
                    ROOT_ID to Record(
                        ROOT_ID,
                        ROOT_TYPE,
                        mutableMapOf(
                            "posts(first:1)" to RecordValue.LinkedRecordRef("stale-conn"),
                        ),
                    ),
                ),
            )
        }
        val nullResult = assertDifferential(
            connectionOperation(),
            variables,
            """{"posts":null}""",
            existing = staleRoot,
        )
        assertNull(nullResult.handlePayloads.single().fieldValue)
        assertNull(nullResult.recordSource.get(ROOT_ID)?.getLinkedRecordId("posts(first:1)"))

        // Absent field (loop8): no handle payload, and the cached link
        // is left intact — a partial payload must not wipe it.
        val missingResult = assertDifferential(
            connectionOperation(),
            variables,
            """{}""",
            existing = staleRoot,
        )
        assertTrue(missingResult.handlePayloads.isEmpty())
        assertEquals(
            "stale-conn",
            missingResult.recordSource.get(ROOT_ID)?.getLinkedRecordId("posts(first:1)"),
        )
    }

    @Test
    fun linkedHandleOnlyAndPluralSiblingAndHandleArgs() {
        // Handle with no sibling LinkedField: fieldValue is the payload ID.
        val handleOnly = NormalizationOperation(
            name = "HandleOnly",
            selections = listOf(
                NormalizationSelection.LinkedHandle(
                    name = "posts",
                    handle = "connection",
                    key = "Feed_posts",
                ),
            ),
        )
        val onlyResult = assertDifferential(
            handleOnly,
            dataJson = """{"posts":{"id":"conn1","edges":[]}}""",
        )
        assertEquals("conn1", onlyResult.handlePayloads.single().fieldValue)
        assertEquals("conn1", onlyResult.recordSource.get(ROOT_ID)?.getLinkedRecordId("posts"))

        // Plural sibling field: fieldValue is the normalized ID list.
        val plural = NormalizationOperation(
            name = "PluralHandle",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "posts",
                    plural = true,
                    concreteType = "Post",
                    selections = listOf(NormalizationSelection.ScalarField("id")),
                ),
                NormalizationSelection.LinkedHandle(
                    name = "posts",
                    handle = "connection",
                    key = "Feed_posts",
                ),
            ),
        )
        val pluralResult = assertDifferential(
            plural,
            dataJson = """{"posts":[{"id":"p1"},{"id":"p2"}]}""",
        )
        assertEquals(listOf("p1", "p2"), pluralResult.handlePayloads.single().fieldValue)

        // Declarative-mutation shape: handleArgs (connections) reach payload.
        val appendEdge = NormalizationOperation(
            name = "AppendEdgeMutation",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "postEdge",
                    concreteType = "PostEdge",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("cursor"),
                    ),
                ),
                NormalizationSelection.LinkedHandle(
                    name = "postEdge",
                    handle = "appendEdge",
                    key = "",
                    handleArgs = listOf(NormalizationArgument.Variable("connections", "connections")),
                ),
            ),
        )
        val appendResult = assertDifferential(
            appendEdge,
            variables = mapOf("connections" to listOf("conn1")),
            dataJson = """{"postEdge":{"id":"e1","cursor":"c1"}}""",
        )
        assertEquals("e1", appendResult.handlePayloads.single().fieldValue)
        assertEquals(listOf("conn1"), appendResult.handlePayloads.single().args["connections"])
    }

    @Test
    fun typeDiscriminatorAndAbstractInlineFragment() {
        val operation = NormalizationOperation(
            name = "NodeQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "node",
                    selections = listOf(
                        NormalizationSelection.ScalarField("__typename"),
                        NormalizationSelection.TypeDiscriminator("__isNode"),
                        NormalizationSelection.InlineFragment(
                            type = "Node",
                            abstractKey = "__isNode",
                            selections = listOf(
                                NormalizationSelection.ScalarField("id"),
                                NormalizationSelection.ScalarField("name"),
                            ),
                        ),
                        NormalizationSelection.ScalarField("title"),
                    ),
                ),
            ),
        )
        val matching = assertDifferential(
            operation,
            dataJson = """{"node":{"__typename":"User","__isNode":"User","id":"u1","name":"Ada","title":null}}""",
        )
        assertEquals(true, matching.recordSource.get("client:__type:User")?.getScalar("__isNode"))
        assertEquals("Ada", matching.recordSource.get("u1")?.getScalar("name"))
        assertNull(matching.recordSource.get("u1")?.getScalar("__isNode"))

        // No discriminator in payload: type record records false, fragment
        // selections are not normalized (id stays unwritten).
        val nonMatching = assertDifferential(
            operation,
            dataJson = """{"node":{"__typename":"Post","id":"p1","name":"Nope","title":"Hello"}}""",
        )
        assertEquals(false, nonMatching.recordSource.get("client:__type:Post")?.getScalar("__isNode"))
        assertEquals("Hello", nonMatching.recordSource.get("p1")?.getScalar("title"))
        assertFalse(nonMatching.recordSource.get("p1")!!.fields.containsKey("name"))

        // Boolean discriminator value false: presence still writes true on
        // the type record, but the fragment does not match.
        val booleanFalse = assertDifferential(
            operation,
            dataJson = """{"node":{"__typename":"User","__isNode":false,"id":"u1","name":"Ada","title":null}}""",
        )
        assertEquals(true, booleanFalse.recordSource.get("client:__type:User")?.getScalar("__isNode"))
        assertFalse(booleanFalse.recordSource.get("u1")!!.fields.containsKey("name"))
    }

    @Test
    fun inlineFragmentPossibleTypesAndPayloadTypename() {
        val union = NormalizationOperation(
            name = "SearchQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "result",
                    selections = listOf(
                        NormalizationSelection.InlineFragment(
                            type = "SearchResult",
                            possibleTypes = setOf("User", "Post"),
                            selections = listOf(NormalizationSelection.ScalarField("title")),
                        ),
                    ),
                ),
            ),
        )
        val post = assertDifferential(
            union,
            dataJson = """{"result":{"__typename":"Post","id":"p1","title":"Hello"}}""",
        )
        assertEquals("Hello", post.recordSource.get("p1")?.getScalar("title"))
        val comment = assertDifferential(
            union,
            dataJson = """{"result":{"__typename":"Comment","id":"c1","title":"Nope"}}""",
        )
        assertFalse(comment.recordSource.get("c1")!!.fields.containsKey("title"))

        // Payload __typename (not the existing record's typename) drives
        // inline-fragment matching, and the record typename follows the
        // payload (loop8: previously the stale typename was kept).
        val existing = {
            RecordSource(
                mapOf(
                    "u1" to Record(
                        "u1",
                        "User",
                        mutableMapOf("id" to RecordValue.ScalarValue("u1")),
                    ),
                ),
            )
        }
        val operation = NormalizationOperation(
            name = "NodeQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "node",
                    selections = listOf(
                        NormalizationSelection.InlineFragment(
                            type = "Admin",
                            selections = listOf(NormalizationSelection.ScalarField("role")),
                        ),
                        NormalizationSelection.InlineFragment(
                            type = "User",
                            selections = listOf(NormalizationSelection.ScalarField("name")),
                        ),
                    ),
                ),
            ),
        )
        val result = assertDifferential(
            operation,
            dataJson = """{"node":{"__typename":"Admin","id":"u1","role":"root","name":"Ada"}}""",
            existing = existing,
        )
        assertEquals("Admin", result.recordSource.get("u1")?.typename)
        assertEquals("root", result.recordSource.get("u1")?.getScalar("role"))
        assertFalse(result.recordSource.get("u1")!!.fields.containsKey("name"))
    }

    @Test
    fun relayResolverDependenciesNormalizeButFieldDoesNot() {
        val operation = NormalizationOperation(
            name = "UserQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "user",
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.RelayResolver(
                            name = "fullName",
                            fragment = NormalizationSelection.InlineFragment(
                                type = "User",
                                selections = listOf(
                                    NormalizationSelection.ScalarField("firstName"),
                                    NormalizationSelection.ScalarField("lastName"),
                                ),
                            ),
                        ),
                        NormalizationSelection.ScalarField("name"),
                    ),
                ),
            ),
        )
        val result = assertDifferential(
            operation,
            dataJson = """{"user":{"id":"u1","firstName":"Ada","lastName":"Lovelace","fullName":"FromServer","name":"ada"}}""",
        )
        val record = result.recordSource.get("u1")!!
        assertEquals("Ada", record.getScalar("firstName"))
        assertEquals("Lovelace", record.getScalar("lastName"))
        assertFalse(record.fields.containsKey("fullName"))
    }

    @Test
    fun clientExtensionNeverNormalizedFromServerPayload() {
        val operation = NormalizationOperation(
            name = "UserQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "user",
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ClientExtension(
                            selections = listOf(
                                NormalizationSelection.ScalarField("isSelected"),
                                NormalizationSelection.ScalarField("theme"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val existing = {
            RecordSource(
                mapOf(
                    "u1" to Record(
                        "u1",
                        "User",
                        mutableMapOf(
                            "id" to RecordValue.ScalarValue("u1"),
                            "isSelected" to RecordValue.ScalarValue(true),
                            "theme" to RecordValue.ScalarValue("dark"),
                        ),
                    ),
                ),
            )
        }
        val result = assertDifferential(
            operation,
            dataJson = """{"user":{"id":"u1","isSelected":false,"theme":"light"}}""",
            existing = existing,
        )
        assertEquals(true, result.recordSource.get("u1")?.getScalar("isSelected"))
        assertEquals("dark", result.recordSource.get("u1")?.getScalar("theme"))

        // Missing client fields are not null-written either.
        val fresh = assertDifferential(
            operation,
            dataJson = """{"user":{"id":"u2"}}""",
        )
        assertFalse(fresh.recordSource.get("u2")!!.fields.containsKey("isSelected"))
        assertFalse(fresh.recordSource.get("u2")!!.fields.containsKey("theme"))
    }

    @Test
    fun envelopeErrorsIncrementalHasNextExtensionsSurface() {
        val operation = NormalizationOperation(
            name = "EnvelopeQuery",
            selections = listOf(NormalizationSelection.ScalarField("name")),
        )
        val json = """
            {"data":{"name":"Ada"},
             "errors":[{"message":"Boom","path":["user",0,"name"],"extensions":{"code":"X"}},
                       {"path":null}],
             "incremental":[
               {"label":"frag","path":["user"],"data":{"name":"Grace"},
                "errors":[{"message":"Inc"}]},
               {"label":"stream","path":["items"],"items":[{"id":"1"},null]}],
             "hasNext":true,
             "extensions":{"traceId":"abc","n":1}}
        """.trimIndent()
        val result = StreamingJsonNormalizer(RecordSource())
            .normalizeResponseJson(operation, emptyMap(), json)
        val decoded = GraphQLJsonCodec.decodeResponse(Json.parseToJsonElement(json).jsonObject)
        assertTrue(result.hasData)
        assertEquals(decoded.errors, result.errors)
        assertEquals(decoded.incremental, result.incremental)
        assertEquals(decoded.hasNext, result.hasNext)
        assertEquals(decoded.extensions, result.extensions)
        assertEquals("Ada", result.recordSource.get(ROOT_ID)?.getScalar("name"))

        // Errors with null data: surfaced, no root record created.
        val noData = StreamingJsonNormalizer(RecordSource()).normalizeResponseJson(
            operation,
            emptyMap(),
            """{"data":null,"errors":[{"message":"Nope"}],"hasNext":false}""",
        )
        assertFalse(noData.hasData)
        assertEquals(0, noData.recordSource.size())
        assertEquals("Nope", noData.errors?.single()?.message)

        // Duplicate envelope keys: "data" is rejected, others last-wins.
        assertFailsWith<IllegalArgumentException> {
            StreamingJsonNormalizer(RecordSource()).normalizeResponseJson(
                operation,
                emptyMap(),
                """{"data":{"name":"a"},"data":{"name":"b"}}""",
            )
        }
        val lastWins = StreamingJsonNormalizer(RecordSource()).normalizeResponseJson(
            operation,
            emptyMap(),
            """{"errors":[{"message":"first"}],"errors":[{"message":"second"}],"data":{}}""",
        )
        assertEquals("second", lastWins.errors?.single()?.message)
    }

    @Test
    fun escapedKeysAndPayloadTypenamePriority() {
        val operation = NormalizationOperation(
            name = "UserQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "user",
                    concreteType = "Account",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("name"),
                        NormalizationSelection.ScalarField("__typename"),
                    ),
                ),
            ),
        )
        // Escaped "id"/"__typename"/"name" keys; payload typename beats the
        // selection concreteType.
        val result = assertDifferential(
            operation,
            dataJson = """{"user":{"__typen\u0061me":"User","i\u0064":"u1","na\u006de":"Ada"}}""",
        )
        assertEquals("User", result.recordSource.get("u1")?.typename)
        assertEquals("Ada", result.recordSource.get("u1")?.getScalar("name"))

        // Duplicate field keys are last-wins, including identity.
        val duplicate = assertDifferential(
            operation,
            dataJson = """{"user":{"id":"first","id":"second","__typename":"User","name":"Ada"}}""",
        )
        assertNotNull(duplicate.recordSource.get("second"))
        assertNull(duplicate.recordSource.get("first"))

        // Surrogate-pair escapes decode identically.
        val emoji = assertDifferential(
            NormalizationOperation(
                name = "EmojiQuery",
                selections = listOf(NormalizationSelection.ScalarField("name")),
            ),
            dataJson = """{"name":"\uD83D\uDE00"}""",
        )
        assertEquals("\uD83D\uDE00", emoji.recordSource.get(ROOT_ID)?.getScalar("name"))
    }

    @Test
    fun argumentDefinitionDefaultsApply() {
        val operation = NormalizationOperation(
            name = "FeedQuery",
            argumentDefinitions = listOf(
                NormalizationArgumentDefinition("count", 2),
                NormalizationArgumentDefinition("includeBody", true),
                NormalizationArgumentDefinition("cursor", null),
                NormalizationArgumentDefinition("locale", "en"),
            ),
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "feed",
                    args = listOf(
                        NormalizationArgument.Variable("first", "count"),
                        NormalizationArgument.Variable("after", "cursor"),
                    ),
                    concreteType = "PostConnection",
                    selections = listOf(NormalizationSelection.ScalarField("totalCount")),
                ),
                NormalizationSelection.Condition(
                    condition = "includeBody",
                    passingValue = true,
                    selections = listOf(NormalizationSelection.ScalarField("body")),
                ),
                NormalizationSelection.ScalarField(
                    name = "greeting",
                    args = listOf(NormalizationArgument.Variable("locale", "locale")),
                ),
            ),
        )
        val data = """{"feed":{"totalCount":3},"body":"B","greeting":"hi"}"""
        val defaulted = assertDifferential(operation, dataJson = data)
        val root = defaulted.recordSource.get(ROOT_ID)!!
        assertTrue(root.fields.containsKey("feed(first:2)"))
        assertEquals("B", root.getScalar("body"))
        assertEquals("hi", root.getScalar("""greeting(locale:"en")"""))

        // Provided variables override defaults.
        val overridden = assertDifferential(
            operation,
            variables = mapOf("count" to 5, "includeBody" to false),
            dataJson = data,
        )
        val overriddenRoot = overridden.recordSource.get(ROOT_ID)!!
        assertTrue(overriddenRoot.fields.containsKey("feed(first:5)"))
        assertFalse(overriddenRoot.fields.containsKey("body"))
    }

    @Test
    fun missingFieldSemanticsAlignWithTreeNormalizer() {
        val operation = NormalizationOperation(
            name = "MissingQuery",
            selections = listOf(
                NormalizationSelection.ScalarField("name"),
                NormalizationSelection.LinkedField(
                    name = "user",
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("__typename"),
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("name"),
                        NormalizationSelection.LinkedField(
                            name = "friends",
                            plural = true,
                            concreteType = "User",
                            selections = listOf(NormalizationSelection.ScalarField("id")),
                        ),
                        NormalizationSelection.LinkedField(
                            name = "profile",
                            concreteType = "Profile",
                            selections = listOf(NormalizationSelection.ScalarField("bio")),
                        ),
                    ),
                ),
                NormalizationSelection.LinkedField(
                    name = "posts",
                    plural = true,
                    concreteType = "Post",
                    selections = listOf(NormalizationSelection.ScalarField("id")),
                ),
                NormalizationSelection.ScalarHandle(
                    name = "deletedId",
                    handle = "deleteRecord",
                ),
            ),
        )
        // Absent fields are not written (loop8): no null/empty-list
        // placeholders, so cached values survive and check() reports
        // the fields missing. Explicit nulls (below) still clear.
        val partial = assertDifferential(operation, dataJson = """{"user":{"id":"u1"}}""")
        val root = partial.recordSource.get(ROOT_ID)!!
        assertFalse(root.fields.containsKey("name"))
        assertFalse(root.fields.containsKey("posts"))
        val user = partial.recordSource.get("u1")!!
        assertEquals("User", user.getScalar("__typename"))
        assertFalse(user.fields.containsKey("name"))
        assertFalse(user.fields.containsKey("friends"))
        assertFalse(user.fields.containsKey("profile"))
        assertTrue(partial.handlePayloads.isEmpty())

        assertDifferential(operation, dataJson = """{}""")
        assertDifferential(
            operation,
            dataJson = """{"name":null,"user":null,"posts":null,"deletedId":null}""",
        )

        // Present scalar handle: payload emitted, empty key falls back to name.
        val deleted = assertDifferential(operation, dataJson = """{"deletedId":"p1"}""")
        assertEquals("p1", deleted.handlePayloads.single().fieldValue)
        assertEquals("__deletedId_deleteRecord", deleted.handlePayloads.single().handleKey)
    }

    @Test
    fun scalarTypesAndWrapperSelectionsAlign() {
        val scalars = NormalizationOperation(
            name = "ScalarQuery",
            selections = listOf("a", "b", "c", "d", "e", "f", "g", "h").map {
                NormalizationSelection.ScalarField(it)
            },
        )
        val result = assertDifferential(
            scalars,
            dataJson = """{"a":3000000000,"b":1e2,"c":-0,"d":{"x":[1,true,null]},"e":3.0,"f":12345678901234567890,"g":1.0e2,"h":100e-2}""",
        )
        val root = result.recordSource.get(ROOT_ID)!!
        assertTrue(root.getScalar("a") is Double)
        assertTrue(root.getScalar("f") is Double)
        assertEquals(0, root.getScalar("c"))

        val wrappers = NormalizationOperation(
            name = "WrapperQuery",
            selections = listOf(
                NormalizationSelection.Defer(
                    label = "d",
                    selections = listOf(NormalizationSelection.ScalarField("name")),
                ),
                NormalizationSelection.Stream(
                    label = "s",
                    selections = listOf(NormalizationSelection.ScalarField("title")),
                ),
                NormalizationSelection.Condition(
                    condition = "includeBody",
                    passingValue = true,
                    selections = listOf(NormalizationSelection.ScalarField("body")),
                ),
            ),
        )
        val wrapped = assertDifferential(
            wrappers,
            variables = mapOf("includeBody" to false),
            dataJson = """{"name":"Ada","title":"T","body":"B"}""",
        )
        assertFalse(wrapped.recordSource.get(ROOT_ID)!!.fields.containsKey("body"))

        // Non-object linked values are tolerated exactly like the tree path.
        val linked = NormalizationOperation(
            name = "LinkedQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "posts",
                    plural = true,
                    concreteType = "Post",
                    selections = listOf(NormalizationSelection.ScalarField("id")),
                ),
                NormalizationSelection.LinkedField(
                    name = "user",
                    concreteType = "User",
                    selections = listOf(NormalizationSelection.ScalarField("id")),
                ),
            ),
        )
        assertDifferential(linked, dataJson = """{"posts":[null,42,{"id":"p1"}],"user":"oops"}""")
        assertDifferential(linked, dataJson = """{"posts":{"id":"x"},"user":[1]}""")
    }

    @Test
    fun instanceReuseResetsHandlePayloads() {
        val operation = NormalizationOperation(
            name = "DeleteMutation",
            selections = listOf(
                NormalizationSelection.ScalarHandle(name = "deletedId", handle = "deleteRecord"),
            ),
        )
        val streaming = StreamingJsonNormalizer(RecordSource())
        val first = streaming.normalizeDataJson(operation, emptyMap(), """{"deletedId":"p1"}""")
        val second = streaming.normalizeDataJson(operation, emptyMap(), """{"deletedId":"p2"}""")
        assertEquals(1, first.handlePayloads.size)
        assertEquals("p1", first.handlePayloads.single().fieldValue)
        assertEquals(1, second.handlePayloads.size)
        assertEquals("p2", second.handlePayloads.single().fieldValue)
        // Reuse after a malformed payload still works and stays reset.
        assertFailsWith<IllegalArgumentException> {
            streaming.normalizeDataJson(operation, emptyMap(), """{"deletedId":}""")
        }
        val third = streaming.normalizeDataJson(operation, emptyMap(), """{"deletedId":"p3"}""")
        assertEquals(1, third.handlePayloads.size)

        val tree = RelayResponseNormalizer(RecordSource())
        val treeFirst = tree.normalize(operation, emptyMap(), mapOf("deletedId" to "p1"))
        val treeSecond = tree.normalize(operation, emptyMap(), mapOf("deletedId" to "p2"))
        assertEquals(1, treeFirst.handlePayloads.size)
        assertEquals(1, treeSecond.handlePayloads.size)
    }

    @Test
    fun malformedJsonIsRejected() {
        val operation = NormalizationOperation(
            name = "MalformedQuery",
            selections = listOf(
                NormalizationSelection.ScalarField("name"),
                NormalizationSelection.LinkedField(
                    name = "user",
                    concreteType = "User",
                    selections = listOf(NormalizationSelection.ScalarField("id")),
                ),
            ),
        )
        val control = 1.toChar()
        val malformed = listOf(
            // Invalid literals, selected and skipped.
            """{"name":tru}""",
            """{"name":truex}""",
            """{"name":nul}""",
            """{"name":fals}""",
            """{"name":nulll}""",
            """{"ignored":tru,"name":"x"}""",
            // Non-grammar numbers, selected and skipped.
            """{"name":01}""",
            """{"name":+1}""",
            """{"name":.5}""",
            """{"name":1.}""",
            """{"name":1e}""",
            """{"name":1e+}""",
            """{"name":-}""",
            """{"name":NaN}""",
            """{"name":Infinity}""",
            """{"ignored":01,"name":"x"}""",
            // Invalid / truncated escapes, selected and skipped.
            """{"name":"bad\x"}""",
            """{"ignored":"bad\x","name":"x"}""",
            """{"name":"\u12"}""",
            """{"name":"\u12G4"}""",
            """{"name":"\u"}""",
            """{"ignored":"\u1","name":"x"}""",
            // Raw control characters in strings.
            "{\"name\":\"x" + control + "y\"}",
            "{\"ignored\":\"x" + control + "y\",\"name\":\"x\"}",
            // Structural errors.
            """{"name":"x"} garbage""",
            """{"name":"x"} {"name":"y"}""",
            """{"name":"x",}""",
            """{"name":[1,2,]}""",
            """{"name":"x" "user":null}""",
            """{name:"x"}""",
            """{"name"}""",
            """{"name":}""",
            "",
            "   ",
            "[1,2]",
            "42",
            // Nesting beyond the depth limit, in a skipped subtree.
            "{\"ignored\":" + "[".repeat(600) + "]".repeat(600) + ",\"name\":\"x\"}",
        )
        for (json in malformed) {
            assertFailsWith<IllegalArgumentException>("Expected rejection of: $json") {
                StreamingJsonNormalizer(RecordSource()).normalizeDataJson(operation, emptyMap(), json)
            }
        }
        // Envelope trailing garbage is rejected too.
        assertFailsWith<IllegalArgumentException> {
            StreamingJsonNormalizer(RecordSource()).normalizeResponseJson(
                operation,
                emptyMap(),
                """{"data":{"name":"x"}} trailing""",
            )
        }
        // Moderate nesting within the limit is accepted.
        val deep = "{\"ignored\":" + "[".repeat(100) + "]".repeat(100) + ",\"name\":\"x\"}"
        val accepted = StreamingJsonNormalizer(RecordSource())
            .normalizeDataJson(operation, emptyMap(), deep)
        assertEquals("x", accepted.recordSource.get(ROOT_ID)?.getScalar("name"))
    }
}
