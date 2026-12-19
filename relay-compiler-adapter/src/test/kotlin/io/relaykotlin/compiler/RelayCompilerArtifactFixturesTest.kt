package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Hand-crafted fixtures faithfully matching relay-compiler (Rust) JS/TS
 * artifact shape: shared `vN` variables factored into an IIFE, alphabetically
 * sorted object keys, `node` assignment, `.hash` stamp, CommonJS/ESM export,
 * Flow/TS type wrappers, `params.cacheID`/`metadata`, and the full selection
 * kind set. No real relay-compiler binary was available to generate these, so
 * exact hash/cacheID computation, SignedSource tokens, and the compiler's
 * shared-variable factoring choices are NOT verified here — only that
 * artifacts of this shape parse losslessly and unknown kinds fail fast.
 */
class RelayCompilerArtifactFixturesTest {

    @Test
    fun parsesJsRequestArtifactWithSharedVarsAndAllSelectionKinds() {
        val parsed = RelayArtifactParser.parse(JS_QUERY_ARTIFACT)
        val request = assertIs<ParsedRelayArtifact.RequestArtifact>(parsed).request

        assertEquals("NodeQuery", request.params.name)
        assertEquals(OperationKind.QUERY, request.params.operationKind)
        assertEquals(null, request.params.id)
        assertTrue(request.params.text!!.startsWith("query NodeQuery(\$id: ID!"))
        assertTrue(request.params.text!!.contains("\n"), "escaped newlines in params.text must decode")
        assertEquals(listOf("id", "includeBio"), request.operation.argumentDefinitions.map { it.name })

        val normKinds = mutableSetOf<String>()
        fun collectNorm(sels: List<NormalizationSelection>) {
            for (sel in sels) {
                normKinds.add(sel::class.simpleName!!)
                when (sel) {
                    is NormalizationSelection.LinkedField -> collectNorm(sel.selections)
                    is NormalizationSelection.InlineFragment -> collectNorm(sel.selections)
                    is NormalizationSelection.Condition -> collectNorm(sel.selections)
                    is NormalizationSelection.ClientExtension -> collectNorm(sel.selections)
                    is NormalizationSelection.Defer -> collectNorm(sel.selections)
                    is NormalizationSelection.Stream -> collectNorm(sel.selections)
                    else -> Unit
                }
            }
        }
        collectNorm(request.operation.selections)
        assertEquals(
            setOf(
                "ScalarField", "LinkedField", "LinkedHandle", "InlineFragment",
                "TypeDiscriminator", "Condition", "ClientExtension", "Defer", "Stream",
            ),
            normKinds,
        )

        val readerKinds = mutableSetOf<String>()
        fun collectReader(sels: List<ReaderSelection>) {
            for (sel in sels) {
                readerKinds.add(sel::class.simpleName!!)
                when (sel) {
                    is ReaderSelection.LinkedField -> collectReader(sel.selections)
                    is ReaderSelection.InlineFragment -> collectReader(sel.selections)
                    is ReaderSelection.Condition -> collectReader(sel.selections)
                    is ReaderSelection.ClientExtension -> collectReader(sel.selections)
                    is ReaderSelection.RequiredField -> collectReader(listOf(sel.field))
                    is ReaderSelection.CatchField -> collectReader(listOf(sel.field))
                    else -> Unit
                }
            }
        }
        collectReader(request.fragment.selections)
        assertEquals(
            setOf(
                "ScalarField", "LinkedField", "FragmentSpread", "InlineFragment",
                "Condition", "RequiredField", "CatchField", "ClientExtension", "RelayResolver",
            ),
            readerKinds,
        )

        // abstractKey survives on both ASTs; storageKey and shared-var reuse parse.
        val nodeField = request.operation.selections
            .filterIsInstance<NormalizationSelection.LinkedField>().first { it.name == "node" }
        val normInline = nodeField.selections
            .filterIsInstance<NormalizationSelection.InlineFragment>().first { it.type == "Node" }
        assertEquals("__isNode", normInline.abstractKey)
        assertTrue(
            nodeField.selections.any {
                it is NormalizationSelection.TypeDiscriminator && it.abstractKey == "__isNode"
            },
        )
        val readerNode = request.fragment.selections
            .filterIsInstance<ReaderSelection.LinkedField>().first { it.name == "node" }
        assertEquals(
            "__isNode",
            readerNode.selections.filterIsInstance<ReaderSelection.InlineFragment>()
                .first { it.type == "Node" }.abstractKey,
        )

        val code = KotlinCodeGenerator.generate(parsed, "com.example.generated")
        assertTrue(code.contains("NormalizationSelection.TypeDiscriminator(abstractKey = \"__isNode\")"))
        assertTrue(code.contains("abstractKey = \"__isNode\""))
        assertTrue(code.contains("NormalizationSelection.LinkedHandle"))
        assertTrue(code.contains("ReaderSelection.RelayResolver"))
    }

    @Test
    fun parsesTsMutationArtifactWithScalarHandlesAndHandleArgs() {
        val parsed = RelayArtifactParser.parse(TS_MUTATION_ARTIFACT)
        val request = assertIs<ParsedRelayArtifact.RequestArtifact>(parsed).request

        assertEquals("DeletePostMutation", request.params.name)
        assertEquals(OperationKind.MUTATION, request.params.operationKind)

        val payload = request.operation.selections
            .filterIsInstance<NormalizationSelection.LinkedField>().single()
        val handles = payload.selections.filterIsInstance<NormalizationSelection.ScalarHandle>()
        assertEquals(listOf("deleteRecord", "deleteEdge"), handles.map { it.handle })
        assertEquals("id", handles[0].name)
        assertEquals(emptyList(), handles[0].handleArgs)
        assertEquals(
            listOf("connections"),
            handles[1].handleArgs.map { it.name },
        )
        val appendEdge = payload.selections
            .filterIsInstance<NormalizationSelection.LinkedHandle>().single()
        assertEquals("appendEdge", appendEdge.handle)
        assertEquals(listOf("connections"), appendEdge.handleArgs.map { it.name })

        val code = KotlinCodeGenerator.generate(parsed, "com.example.generated")
        assertTrue(code.contains("handle = \"deleteEdge\""))
        assertTrue(code.contains("handleArgs = listOf(NormalizationArgument.Variable(\"connections\", \"connections\"))"))
    }

    @Test
    fun parsesJsFragmentArtifactWithRefetchMetadataAndHashStamp() {
        val parsed = RelayArtifactParser.parse(JS_FRAGMENT_ARTIFACT)
        val fragment = assertIs<ParsedRelayArtifact.FragmentArtifact>(parsed)
        assertEquals("FeedList_query", fragment.fragment.name)
        assertEquals("Query", fragment.fragment.type)
        assertEquals("FeedListRefetchQuery", fragment.refetchMetadata?.refetchQueryName)
        assertEquals("FeedList_posts", fragment.refetchMetadata?.pagination?.connectionKey)
        assertEquals(false, fragment.isPlural)
    }

    @Test
    fun unknownReaderSelectionKindFailsFastWithContext() {
        val artifact = """
            {
              "kind": "Fragment",
              "name": "Bad_frag",
              "type": "User",
              "argumentDefinitions": [],
              "metadata": null,
              "selections": [
                {
                  "alias": null, "args": null, "concreteType": "User",
                  "kind": "LinkedField", "name": "author", "plural": false,
                  "selections": [{ "kind": "RelayLiveResolver", "name": "liveName" }],
                  "storageKey": null
                }
              ]
            }
        """.trimIndent()
        val error = assertFailsWith<IllegalStateException> { RelayArtifactParser.parse(artifact) }
        assertTrue(error.message!!.contains("Unknown reader selection kind 'RelayLiveResolver'"))
        assertTrue(error.message!!.contains("fragment 'Bad_frag' > LinkedField 'author'"))
        assertTrue(error.message!!.contains("refusing to silently drop"))
    }

    @Test
    fun unknownNormalizationSelectionKindFailsFastWithContext() {
        val artifact = """
            {
              "kind": "SplitOperation",
              "name": "Bad_op",
              "argumentDefinitions": [],
              "selections": [{ "kind": "NormalizationOperation", "name": "nested" }]
            }
        """.trimIndent()
        val error = assertFailsWith<IllegalStateException> { RelayArtifactParser.parse(artifact) }
        assertTrue(error.message!!.contains("Unknown normalization selection kind 'NormalizationOperation'"))
        assertTrue(error.message!!.contains("operation 'Bad_op'"))
    }

    @Test
    fun unknownArgumentAndArgumentDefinitionKindsFailFast() {
        val badArg = """
            {
              "kind": "Fragment", "name": "Bad_frag", "type": "User",
              "argumentDefinitions": [], "metadata": null,
              "selections": [{
                "alias": null,
                "args": [{ "kind": "ObjectValue", "name": "filter", "value": {} }],
                "kind": "ScalarField", "name": "name", "storageKey": null
              }]
            }
        """.trimIndent()
        val argError = assertFailsWith<IllegalStateException> { RelayArtifactParser.parse(badArg) }
        assertTrue(argError.message!!.contains("Unknown argument kind 'ObjectValue'"))

        val badArgDef = """
            {
              "kind": "Fragment", "name": "Bad_frag", "type": "User",
              "argumentDefinitions": [{ "kind": "GlobalArgument", "name": "id" }],
              "metadata": null, "selections": []
            }
        """.trimIndent()
        val defError = assertFailsWith<IllegalStateException> { RelayArtifactParser.parse(badArgDef) }
        assertTrue(defError.message!!.contains("Unknown argument definition kind 'GlobalArgument'"))
    }

    @Test
    fun missingKindAndBadWrapperFailWithClearMessage() {
        val noKind = assertFailsWith<IllegalStateException> {
            RelayArtifactParser.parse("""{ "name": "NoKind" }""")
        }
        assertTrue(noKind.message!!.contains("missing 'kind'"))

        val noNode = assertFailsWith<IllegalStateException> {
            RelayArtifactParser.parse("const somethingElse = { \"kind\": \"Fragment\" };")
        }
        assertTrue(noNode.message!!.contains("Could not find 'node' assignment"))
    }

    private companion object {
        // relay-compiler JS (Flow) request artifact shape.
        val JS_QUERY_ARTIFACT = """
            /**
             * @flow
             * @lightSyntaxTransform
             * @nogenerated
             *//*:: import type { ConcreteRequest } from 'relay-runtime';*/
            var node/*: ConcreteRequest*/ = (function(){
            var v0 = [
              {
                "defaultValue": null,
                "kind": "LocalArgument",
                "name": "id"
              },
              {
                "defaultValue": false,
                "kind": "LocalArgument",
                "name": "includeBio"
              }
            ],
            v1 = [
              {
                "kind": "Variable",
                "name": "id",
                "variableName": "id"
              }
            ],
            v2 = {
              "alias": null,
              "args": null,
              "kind": "ScalarField",
              "name": "__typename",
              "storageKey": null
            },
            v3 = {
              "alias": null,
              "args": null,
              "kind": "ScalarField",
              "name": "id",
              "storageKey": null
            };
            return {
              "fragment": {
                "argumentDefinitions": v0,
                "kind": "Fragment",
                "metadata": null,
                "name": "NodeQuery",
                "selections": [
                  {
                    "alias": null,
                    "args": v1,
                    "concreteType": null,
                    "kind": "LinkedField",
                    "name": "node",
                    "plural": false,
                    "selections": [
                      v2,
                      {
                        "abstractKey": "__isNode",
                        "kind": "InlineFragment",
                        "selections": [v3],
                        "type": "Node"
                      },
                      {
                        "kind": "InlineFragment",
                        "selections": [
                          {
                            "action": "THROW",
                            "field": {
                              "alias": null,
                              "args": null,
                              "kind": "ScalarField",
                              "name": "name",
                              "storageKey": null
                            },
                            "kind": "RequiredField",
                            "path": "node.name"
                          },
                          {
                            "field": {
                              "alias": null,
                              "args": null,
                              "kind": "ScalarField",
                              "name": "nickname",
                              "storageKey": null
                            },
                            "kind": "CatchField",
                            "to": "RESULT"
                          },
                          {
                            "condition": "includeBio",
                            "kind": "Condition",
                            "passingValue": true,
                            "selections": [
                              {
                                "alias": null,
                                "args": null,
                                "kind": "ScalarField",
                                "name": "bio",
                                "storageKey": null
                              }
                            ]
                          },
                          {
                            "kind": "ClientExtension",
                            "selections": [
                              {
                                "alias": null,
                                "args": null,
                                "kind": "ScalarField",
                                "name": "localNote",
                                "storageKey": null
                              }
                            ]
                          },
                          {
                            "alias": null,
                            "args": null,
                            "fragment": {
                              "argumentDefinitions": [],
                              "kind": "Fragment",
                              "metadata": null,
                              "name": "NodeQuery_displayName",
                              "selections": [
                                {
                                  "alias": null,
                                  "args": null,
                                  "kind": "ScalarField",
                                  "name": "name",
                                  "storageKey": null
                                }
                              ],
                              "type": "User"
                            },
                            "kind": "RelayResolver",
                            "name": "displayName"
                          },
                          {
                            "args": null,
                            "kind": "FragmentSpread",
                            "name": "UserCard_user"
                          }
                        ],
                        "type": "User"
                      }
                    ],
                    "storageKey": null
                  }
                ],
                "type": "Query"
              },
              "kind": "Request",
              "operation": {
                "argumentDefinitions": v0,
                "kind": "Operation",
                "name": "NodeQuery",
                "selections": [
                  {
                    "alias": null,
                    "args": v1,
                    "concreteType": null,
                    "kind": "LinkedField",
                    "name": "node",
                    "plural": false,
                    "selections": [
                      v2,
                      {
                        "abstractKey": "__isNode",
                        "kind": "TypeDiscriminator"
                      },
                      {
                        "abstractKey": "__isNode",
                        "kind": "InlineFragment",
                        "selections": [v3],
                        "type": "Node"
                      },
                      {
                        "kind": "InlineFragment",
                        "selections": [
                          {
                            "alias": null,
                            "args": null,
                            "kind": "ScalarField",
                            "name": "name",
                            "storageKey": null
                          },
                          {
                            "condition": "includeBio",
                            "kind": "Condition",
                            "passingValue": true,
                            "selections": [
                              {
                                "alias": null,
                                "args": null,
                                "kind": "ScalarField",
                                "name": "bio",
                                "storageKey": null
                              }
                            ]
                          },
                          {
                            "kind": "ClientExtension",
                            "selections": [
                              {
                                "alias": null,
                                "args": null,
                                "kind": "ScalarField",
                                "name": "localNote",
                                "storageKey": null
                              }
                            ]
                          },
                          {
                            "kind": "Defer",
                            "label": "NodeQuery_defer",
                            "selections": [
                              {
                                "alias": null,
                                "args": null,
                                "kind": "ScalarField",
                                "name": "bio",
                                "storageKey": null
                              }
                            ]
                          },
                          {
                            "alias": null,
                            "args": null,
                            "concreteType": "User",
                            "kind": "LinkedField",
                            "name": "friends",
                            "plural": true,
                            "selections": [v2, v3],
                            "storageKey": null
                          },
                          {
                            "kind": "Stream",
                            "label": "NodeQuery_stream",
                            "selections": [
                              {
                                "alias": null,
                                "args": [
                                  {
                                    "kind": "Literal",
                                    "name": "first",
                                    "value": 10
                                  }
                                ],
                                "concreteType": "Comment",
                                "kind": "LinkedField",
                                "name": "comments",
                                "plural": true,
                                "selections": [v3],
                                "storageKey": "comments(first:10)"
                              }
                            ]
                          }
                        ],
                        "type": "User"
                      }
                    ],
                    "storageKey": null
                  },
                  {
                    "alias": null,
                    "args": null,
                    "concreteType": "Viewer",
                    "kind": "LinkedField",
                    "name": "viewer",
                    "plural": false,
                    "selections": [
                      v3,
                      {
                        "alias": null,
                        "args": [
                          {
                            "kind": "Literal",
                            "name": "first",
                            "value": 10
                          }
                        ],
                        "concreteType": "PostConnection",
                        "kind": "LinkedField",
                        "name": "posts",
                        "plural": false,
                        "selections": [v2],
                        "storageKey": "posts(first:10)"
                      },
                      {
                        "alias": null,
                        "args": [
                          {
                            "kind": "Literal",
                            "name": "first",
                            "value": 10
                          }
                        ],
                        "filters": null,
                        "handle": "connection",
                        "handleArgs": null,
                        "key": "NodeQuery_posts",
                        "kind": "LinkedHandle",
                        "name": "posts"
                      }
                    ],
                    "storageKey": null
                  }
                ]
              },
              "params": {
                "cacheID": "9f2c1ab4e5d6478890abcdef12345678",
                "id": null,
                "metadata": {},
                "name": "NodeQuery",
                "operationKind": "query",
                "text": "query NodeQuery(\${'$'}id: ID!, \${'$'}includeBio: Boolean = false) {\n  node(id: \${'$'}id) {\n    __typename\n    __isNode: __typename\n    ... on Node {\n      id\n    }\n    ... on User {\n      name\n    }\n  }\n}\n"
              }
            };
            })();
            (node/*: any*/).hash = "a1b2c3d4e5f60718293a4b5c6d7e8f90";
            module.exports = node;
        """.trimIndent()

        // relay-compiler TS mutation artifact shape.
        val TS_MUTATION_ARTIFACT = """
            import { ConcreteRequest, FragmentRefs } from "relay-runtime";
            export type DeletePostMutation${'$'}variables = {
              connections: ReadonlyArray<string>;
              input: DeletePostInput;
            };
            export type DeletePostMutation${'$'}data = {
              readonly deletePost: {
                readonly id: string;
                readonly ${'$'}fragmentSpreads: FragmentRefs<"PostCard_post">;
              } | null;
            };
            const node: ConcreteRequest = (function () {
              var v0 = [
                {
                  "defaultValue": null,
                  "kind": "LocalArgument",
                  "name": "connections"
                },
                {
                  "defaultValue": null,
                  "kind": "LocalArgument",
                  "name": "input"
                }
              ],
              v1 = [
                {
                  "kind": "Variable",
                  "name": "connections",
                  "variableName": "connections"
                }
              ];
              return {
                "fragment": {
                  "argumentDefinitions": v0,
                  "kind": "Fragment",
                  "metadata": null,
                  "name": "DeletePostMutation",
                  "selections": [
                    {
                      "alias": null,
                      "args": [
                        {
                          "kind": "Variable",
                          "name": "input",
                          "variableName": "input"
                        }
                      ],
                      "concreteType": "DeletePostPayload",
                      "kind": "LinkedField",
                      "name": "deletePost",
                      "plural": false,
                      "selections": [
                        {
                          "alias": null,
                          "args": null,
                          "kind": "ScalarField",
                          "name": "id",
                          "storageKey": null
                        }
                      ],
                      "storageKey": null
                    }
                  ],
                  "type": "Mutation"
                },
                "kind": "Request",
                "operation": {
                  "argumentDefinitions": v0,
                  "kind": "Operation",
                  "name": "DeletePostMutation",
                  "selections": [
                    {
                      "alias": null,
                      "args": [
                        {
                          "kind": "Variable",
                          "name": "input",
                          "variableName": "input"
                        }
                      ],
                      "concreteType": "DeletePostPayload",
                      "kind": "LinkedField",
                      "name": "deletePost",
                      "plural": false,
                      "selections": [
                        {
                          "alias": null,
                          "args": null,
                          "filters": null,
                          "handle": "deleteRecord",
                          "handleArgs": null,
                          "key": "",
                          "kind": "ScalarHandle",
                          "name": "id"
                        },
                        {
                          "alias": null,
                          "args": null,
                          "filters": null,
                          "handle": "deleteEdge",
                          "handleArgs": v1,
                          "key": "",
                          "kind": "ScalarHandle",
                          "name": "id"
                        },
                        {
                          "alias": null,
                          "args": null,
                          "filters": null,
                          "handle": "appendEdge",
                          "handleArgs": v1,
                          "key": "",
                          "kind": "LinkedHandle",
                          "name": "edge"
                        }
                      ],
                      "storageKey": null
                    }
                  ]
                },
                "params": {
                  "cacheID": "0123456789abcdef0123456789abcdef",
                  "id": null,
                  "metadata": {},
                  "name": "DeletePostMutation",
                  "operationKind": "mutation",
                  "text": "mutation DeletePostMutation(\${'$'}connections: [ID!]!, \${'$'}input: DeletePostInput!) {\n  deletePost(input: \${'$'}input) {\n    id\n  }\n}\n"
                }
              };
            })();
            (node as any).hash = "f0e1d2c3b4a5968778695a4b3c2d1e0f";
            export default node;
        """.trimIndent()

        // relay-compiler JS fragment artifact shape (no IIFE needed).
        val JS_FRAGMENT_ARTIFACT = """
            /**
             * @flow
             * @lightSyntaxTransform
             * @nogenerated
             *//*:: import type { ReaderFragment } from 'relay-runtime';*/
            var node/*: ReaderFragment*/ = {
              "argumentDefinitions": [],
              "kind": "Fragment",
              "metadata": {
                "connection": [
                  {
                    "count": "count",
                    "cursor": "cursor",
                    "direction": "forward",
                    "path": ["posts"]
                  }
                ],
                "refetch": {
                  "connection": {
                    "backward": null,
                    "forward": {
                      "count": "count",
                      "cursor": "cursor"
                    },
                    "key": "FeedList_posts",
                    "path": ["posts"]
                  },
                  "fragmentPathInResult": ["viewer"],
                  "operation": "FeedListRefetchQuery.graphql"
                }
              },
              "name": "FeedList_query",
              "selections": [
                {
                  "alias": null,
                  "args": null,
                  "concreteType": "Viewer",
                  "kind": "LinkedField",
                  "name": "viewer",
                  "plural": false,
                  "selections": [
                    {
                      "args": null,
                      "kind": "FragmentSpread",
                      "name": "FeedList_viewer"
                    }
                  ],
                  "storageKey": null
                }
              ],
              "type": "Query"
            };
            (node/*: any*/).hash = "00112233445566778899aabbccddeeff";
            module.exports = node;
        """.trimIndent()
    }
}
