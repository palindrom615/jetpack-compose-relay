package io.relaykotlin.runtime.store

import io.relaykotlin.runtime.RelayInternalApi
import io.relaykotlin.runtime.network.GraphQLJsonCodec
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import kotlin.test.Test
import kotlin.test.assertEquals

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

        val treeResponse = GraphQLJsonCodec.decodeResponse(json)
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
}
