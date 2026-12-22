/**
 * @generated SignedSource<<9cbfd556781eee5896b5d8587599f604>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayMutation
import io.github.palindrom615.relay.runtime.query.RelayVariables


public data class FixturesCreatePostMutation_Variables(
    public val connections: List<String>,
    public val input: CreatePostInput,
) : RelayVariables<FixturesCreatePostMutation> {
    public override fun toVariablesMap(): Map<String, Any?> = buildMap {
        put("connections", connections.map { item0 -> item0 })
        put("input", input.toVariablesMap())
    }
}

public data class FixturesCreatePostMutation_Data(
    public val createPost: FixturesCreatePostMutation_Data_CreatePost?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesCreatePostMutation_Data_parse(raw: Map<String, Any?>): FixturesCreatePostMutation_Data = FixturesCreatePostMutation_Data(
    createPost = (raw["createPost"] as? Map<String, Any?>)?.let { FixturesCreatePostMutation_Data_CreatePost_parse(it) },
)

public data class FixturesCreatePostMutation_Data_CreatePost(
    public val clientMutationId: String?,
    public val post: FixturesCreatePostMutation_Data_CreatePost_Post?,
    public val postEdge: FixturesCreatePostMutation_Data_CreatePost_PostEdge?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesCreatePostMutation_Data_CreatePost_parse(raw: Map<String, Any?>): FixturesCreatePostMutation_Data_CreatePost = FixturesCreatePostMutation_Data_CreatePost(
    clientMutationId = raw["clientMutationId"] as? String,
    post = (raw["post"] as? Map<String, Any?>)?.let { FixturesCreatePostMutation_Data_CreatePost_Post_parse(it) },
    postEdge = (raw["postEdge"] as? Map<String, Any?>)?.let { FixturesCreatePostMutation_Data_CreatePost_PostEdge_parse(it) },
)

public data class FixturesCreatePostMutation_Data_CreatePost_Post(
    public val id: String,
    public val title: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesCreatePostMutation_Data_CreatePost_Post_parse(raw: Map<String, Any?>): FixturesCreatePostMutation_Data_CreatePost_Post = FixturesCreatePostMutation_Data_CreatePost_Post(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    title = (raw["title"] as? String) ?: error("Relay field 'title' was null"),
)

public data class FixturesCreatePostMutation_Data_CreatePost_PostEdge(
    public val cursor: String?,
    public val node: FixturesCreatePostMutation_Data_CreatePost_PostEdge_Node?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesCreatePostMutation_Data_CreatePost_PostEdge_parse(raw: Map<String, Any?>): FixturesCreatePostMutation_Data_CreatePost_PostEdge = FixturesCreatePostMutation_Data_CreatePost_PostEdge(
    cursor = raw["cursor"] as? String,
    node = (raw["node"] as? Map<String, Any?>)?.let { FixturesCreatePostMutation_Data_CreatePost_PostEdge_Node_parse(it) },
)

public data class FixturesCreatePostMutation_Data_CreatePost_PostEdge_Node(
    public val id: String,
    public val status: PostStatus,
    public val title: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesCreatePostMutation_Data_CreatePost_PostEdge_Node_parse(raw: Map<String, Any?>): FixturesCreatePostMutation_Data_CreatePost_PostEdge_Node = FixturesCreatePostMutation_Data_CreatePost_PostEdge_Node(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    status = (raw["status"] as? String)?.let { PostStatus.safeValueOf(it) } ?: error("Relay field 'status' was null"),
    title = (raw["title"] as? String) ?: error("Relay field 'title' was null"),
)


public object FixturesCreatePostMutation : RelayMutation<FixturesCreatePostMutation_Data> {
    public const val hash: String = "96dcf461eb9fdf7e114ae761b14a1489"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [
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
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesCreatePostMutation",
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
        "concreteType": "CreatePostPayload",
        "kind": "LinkedField",
        "name": "createPost",
        "plural": false,
        "selections": [
          {
            "alias": null,
            "args": null,
            "concreteType": "PostEdge",
            "kind": "LinkedField",
            "name": "postEdge",
            "plural": false,
            "selections": [
              {
                "alias": null,
                "args": null,
                "concreteType": "Post",
                "kind": "LinkedField",
                "name": "node",
                "plural": false,
                "selections": [
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "id",
                    "storageKey": null
                  },
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "title",
                    "storageKey": null
                  },
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "status",
                    "storageKey": null
                  }
                ],
                "storageKey": null
              },
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "cursor",
                "storageKey": null
              }
            ],
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "concreteType": "Post",
            "kind": "LinkedField",
            "name": "post",
            "plural": false,
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "id",
                "storageKey": null
              },
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "title",
                "storageKey": null
              }
            ],
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "clientMutationId",
            "storageKey": null
          }
        ],
        "storageKey": null
      }
    ],
    "type": "Mutation",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "input"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "connections"
      }
    ],
    "kind": "Operation",
    "name": "FixturesCreatePostMutation",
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
        "concreteType": "CreatePostPayload",
        "kind": "LinkedField",
        "name": "createPost",
        "plural": false,
        "selections": [
          {
            "alias": null,
            "args": null,
            "concreteType": "PostEdge",
            "kind": "LinkedField",
            "name": "postEdge",
            "plural": false,
            "selections": [
              {
                "alias": null,
                "args": null,
                "concreteType": "Post",
                "kind": "LinkedField",
                "name": "node",
                "plural": false,
                "selections": [
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "id",
                    "storageKey": null
                  },
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "title",
                    "storageKey": null
                  },
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "status",
                    "storageKey": null
                  }
                ],
                "storageKey": null
              },
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "cursor",
                "storageKey": null
              }
            ],
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "filters": null,
            "handle": "appendEdge",
            "key": "",
            "kind": "LinkedHandle",
            "name": "postEdge",
            "handleArgs": [
              {
                "kind": "Variable",
                "name": "connections",
                "variableName": "connections"
              }
            ]
          },
          {
            "alias": null,
            "args": null,
            "concreteType": "Post",
            "kind": "LinkedField",
            "name": "post",
            "plural": false,
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "id",
                "storageKey": null
              },
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "title",
                "storageKey": null
              }
            ],
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "clientMutationId",
            "storageKey": null
          }
        ],
        "storageKey": null
      }
    ]
  },
  "params": {
    "cacheID": "b30bd1277c364239ed668d2fb65530b4",
    "id": null,
    "metadata": {},
    "name": "FixturesCreatePostMutation",
    "operationKind": "mutation",
    "text": "mutation FixturesCreatePostMutation(\n  ${'$'}input: CreatePostInput!\n) {\n  createPost(input: ${'$'}input) {\n    postEdge {\n      node {\n        id\n        title\n        status\n      }\n      cursor\n    }\n    post {\n      id\n      title\n    }\n    clientMutationId\n  }\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesCreatePostMutation_Data = FixturesCreatePostMutation_Data_parse(raw)
}
