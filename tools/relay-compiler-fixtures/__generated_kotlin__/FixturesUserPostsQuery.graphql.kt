/**
 * @generated SignedSource<<652a529a1a6fad1310c8c3050bfcd474>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public data class FixturesUserPostsQuery_Variables(
    public val count: Int? = null,
    public val cursor: String? = null,
    public val id: String,
) : RelayVariables<FixturesUserPostsQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = buildMap {
        (count)?.let { put("count", it) }
        (cursor)?.let { put("cursor", it) }
        put("id", id)
    }
}

public data class FixturesUserPostsQuery_Data(
    public val user: FixturesUserPostsQuery_Data_User?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesUserPostsQuery_Data_parse(raw: Map<String, Any?>): FixturesUserPostsQuery_Data = FixturesUserPostsQuery_Data(
    user = (raw["user"] as? Map<String, Any?>)?.let { FixturesUserPostsQuery_Data_User_parse(it) },
)

public data class FixturesUserPostsQuery_Data_User(
    public val id: String,
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesUserPosts_user_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesUserPostsQuery_Data_User_parse(raw: Map<String, Any?>): FixturesUserPostsQuery_Data_User = FixturesUserPostsQuery_Data_User(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesUserPosts_user selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesUserPosts_user selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


public object FixturesUserPostsQuery : RelayQuery<FixturesUserPostsQuery_Data> {
    public const val hash: String = "c2c793cd0b7fcef0a2e1a6a50d0c4bd6"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "count"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "cursor"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "id"
      }
    ],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesUserPostsQuery",
    "selections": [
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "id",
            "variableName": "id"
          }
        ],
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "user",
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
            "args": [
              {
                "kind": "Variable",
                "name": "count",
                "variableName": "count"
              },
              {
                "kind": "Variable",
                "name": "cursor",
                "variableName": "cursor"
              }
            ],
            "kind": "FragmentSpread",
            "name": "FixturesUserPosts_user"
          }
        ],
        "storageKey": null
      }
    ],
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "id"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "count"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "cursor"
      }
    ],
    "kind": "Operation",
    "name": "FixturesUserPostsQuery",
    "selections": [
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "id",
            "variableName": "id"
          }
        ],
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "user",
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
            "args": [
              {
                "kind": "Variable",
                "name": "after",
                "variableName": "cursor"
              },
              {
                "kind": "Variable",
                "name": "first",
                "variableName": "count"
              }
            ],
            "concreteType": "PostConnection",
            "kind": "LinkedField",
            "name": "posts",
            "plural": false,
            "selections": [
              {
                "alias": null,
                "args": null,
                "concreteType": "PostEdge",
                "kind": "LinkedField",
                "name": "edges",
                "plural": true,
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
                        "name": "__typename",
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
                "concreteType": "PageInfo",
                "kind": "LinkedField",
                "name": "pageInfo",
                "plural": false,
                "selections": [
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "hasNextPage",
                    "storageKey": null
                  },
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "endCursor",
                    "storageKey": null
                  }
                ],
                "storageKey": null
              }
            ],
            "storageKey": null
          },
          {
            "alias": null,
            "args": [
              {
                "kind": "Variable",
                "name": "after",
                "variableName": "cursor"
              },
              {
                "kind": "Variable",
                "name": "first",
                "variableName": "count"
              }
            ],
            "filters": null,
            "handle": "connection",
            "key": "FixturesUserPosts_posts",
            "kind": "LinkedHandle",
            "name": "posts"
          }
        ],
        "storageKey": null
      }
    ]
  },
  "params": {
    "cacheID": "67bf4b66e170fba6848270eea439557f",
    "id": null,
    "metadata": {},
    "name": "FixturesUserPostsQuery",
    "operationKind": "query",
    "text": "query FixturesUserPostsQuery(\n  ${'$'}id: ID!\n  ${'$'}count: Int\n  ${'$'}cursor: String\n) {\n  user(id: ${'$'}id) {\n    id\n    ...FixturesUserPosts_user_1G22uz\n  }\n}\n\nfragment FixturesUserPosts_user_1G22uz on User {\n  posts(first: ${'$'}count, after: ${'$'}cursor) {\n    edges {\n      node {\n        id\n        title\n        __typename\n      }\n      cursor\n    }\n    pageInfo {\n      hasNextPage\n      endCursor\n    }\n  }\n  id\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesUserPostsQuery_Data = FixturesUserPostsQuery_Data_parse(raw)
}
