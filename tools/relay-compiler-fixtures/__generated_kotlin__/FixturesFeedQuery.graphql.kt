/**
 * @generated SignedSource<<bb9535f05b9bd165fa6ab93b964f162b>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public data class FixturesFeedQuery_Variables(
    public val count: Int? = null,
    public val cursor: String? = null,
) : RelayVariables<FixturesFeedQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = buildMap {
        (count)?.let { put("count", it) }
        (cursor)?.let { put("cursor", it) }
    }
}

public data class FixturesFeedQuery_Data(
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesFeed_query_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesFeedQuery_Data_parse(raw: Map<String, Any?>): FixturesFeedQuery_Data = FixturesFeedQuery_Data(
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesFeed_query selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesFeed_query selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


public object FixturesFeedQuery : RelayQuery<FixturesFeedQuery_Data> {
    public const val hash: String = "a9d2e5d56962982862eebb02b664d016"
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
      }
    ],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesFeedQuery",
    "selections": [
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
        "name": "FixturesFeed_query"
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
        "name": "count"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "cursor"
      }
    ],
    "kind": "Operation",
    "name": "FixturesFeedQuery",
    "selections": [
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
        "name": "feed",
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
                    "name": "status",
                    "storageKey": null
                  },
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "createdAt",
                    "storageKey": null,
                    "concreteType": "DateTime"
                  },
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "tags",
                    "storageKey": null
                  },
                  {
                    "alias": null,
                    "args": null,
                    "concreteType": "User",
                    "kind": "LinkedField",
                    "name": "author",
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
                        "name": "name",
                        "storageKey": null
                      }
                    ],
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
        "key": "FixturesFeed_feed",
        "kind": "LinkedHandle",
        "name": "feed"
      }
    ]
  },
  "params": {
    "cacheID": "798c1783355a754859123ac6d4d93be7",
    "id": null,
    "metadata": {},
    "name": "FixturesFeedQuery",
    "operationKind": "query",
    "text": "query FixturesFeedQuery(\n  ${'$'}count: Int\n  ${'$'}cursor: String\n) {\n  ...FixturesFeed_query_1G22uz\n}\n\nfragment FixturesFeed_query_1G22uz on Query {\n  feed(first: ${'$'}count, after: ${'$'}cursor) {\n    edges {\n      node {\n        id\n        title\n        ...FixturesPostCard_post\n        __typename\n      }\n      cursor\n    }\n    pageInfo {\n      hasNextPage\n      endCursor\n    }\n  }\n}\n\nfragment FixturesPostCard_post on Post {\n  id\n  title\n  status\n  createdAt\n  tags\n  author {\n    id\n    name\n  }\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesFeedQuery_Data = FixturesFeedQuery_Data_parse(raw)
}
