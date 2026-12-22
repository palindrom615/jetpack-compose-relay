/**
 * @generated SignedSource<<8bed64687cc48573ae5f24440bfbeee3>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public data class FixturesLoop8Query_Variables(
    public val id: String,
    public val show: Boolean,
) : RelayVariables<FixturesLoop8Query> {
    public override fun toVariablesMap(): Map<String, Any?> = buildMap {
        put("id", id)
        put("show", show)
    }
}

public data class FixturesLoop8Query_Data(
    public val maybePostMatrix: List<List<FixturesLoop8Query_Data_MaybePostMatrixItemItem?>?>?,
    public val node: FixturesLoop8Query_Data_Node?,
    public val postMatrix: List<List<FixturesLoop8Query_Data_PostMatrixItemItem>>,
    public val viewer: FixturesLoop8Query_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesLoop8Query_Data_parse(raw: Map<String, Any?>): FixturesLoop8Query_Data = FixturesLoop8Query_Data(
    maybePostMatrix = (raw["maybePostMatrix"] as? List<*>)?.map { item0 -> (item0 as? List<*>)?.map { item1 -> (item1 as? Map<String, Any?>)?.let { FixturesLoop8Query_Data_MaybePostMatrixItemItem_parse(it) } } },
    node = (raw["node"] as? Map<String, Any?>)?.let { FixturesLoop8Query_Data_Node_parse(it) },
    postMatrix = ((raw["postMatrix"] as? List<*>)?.map { item0 -> ((item0 as? List<*>)?.map { item1 -> ((item1 as? Map<String, Any?>)?.let { FixturesLoop8Query_Data_PostMatrixItemItem_parse(it) }) ?: error("Relay field 'postMatrix' was null") }) ?: error("Relay field 'postMatrix' was null") }) ?: error("Relay field 'postMatrix' was null"),
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { FixturesLoop8Query_Data_Viewer_parse(it) },
)

public data class FixturesLoop8Query_Data_MaybePostMatrixItemItem(
    public val title: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesLoop8Query_Data_MaybePostMatrixItemItem_parse(raw: Map<String, Any?>): FixturesLoop8Query_Data_MaybePostMatrixItemItem = FixturesLoop8Query_Data_MaybePostMatrixItemItem(
    title = (raw["title"] as? String) ?: error("Relay field 'title' was null"),
)

public data class FixturesLoop8Query_Data_Node(
    public val __typename: String,
    public val name: String? = null,
    public val title: String? = null,
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesLoop8Child_node_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesLoop8Query_Data_Node_parse(raw: Map<String, Any?>): FixturesLoop8Query_Data_Node = FixturesLoop8Query_Data_Node(
    __typename = (raw["__typename"] as? String) ?: error("Relay field '__typename' was null"),
    name = raw["name"] as? String,
    title = raw["title"] as? String,
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesLoop8Child_node selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesLoop8Child_node selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)

public data class FixturesLoop8Query_Data_PostMatrixItemItem(
    public val title: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesLoop8Query_Data_PostMatrixItemItem_parse(raw: Map<String, Any?>): FixturesLoop8Query_Data_PostMatrixItemItem = FixturesLoop8Query_Data_PostMatrixItemItem(
    title = (raw["title"] as? String) ?: error("Relay field 'title' was null"),
)

public data class FixturesLoop8Query_Data_Viewer(
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesLoop8User_user_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesLoop8Query_Data_Viewer_parse(raw: Map<String, Any?>): FixturesLoop8Query_Data_Viewer = FixturesLoop8Query_Data_Viewer(
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesLoop8User_user selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesLoop8User_user selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


public object FixturesLoop8Query : RelayQuery<FixturesLoop8Query_Data> {
    public const val hash: String = "89b90ffb5c4f6b323f16e3b4fbcfe06e"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "id"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "show"
      }
    ],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesLoop8Query",
    "selections": [
      {
        "alias": null,
        "args": null,
        "concreteType": "Post",
        "kind": "LinkedField",
        "name": "postMatrix",
        "plural": true,
        "selections": [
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
        "concreteType": "Post",
        "kind": "LinkedField",
        "name": "maybePostMatrix",
        "plural": true,
        "selections": [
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
        "args": [
          {
            "kind": "Variable",
            "name": "id",
            "variableName": "id"
          }
        ],
        "concreteType": null,
        "kind": "LinkedField",
        "name": "node",
        "plural": false,
        "selections": [
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "__typename",
            "storageKey": null
          },
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "FixturesLoop8Child_node"
          },
          {
            "condition": "show",
            "kind": "Condition",
            "passingValue": true,
            "selections": [
              {
                "kind": "InlineFragment",
                "selections": [
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "name",
                    "storageKey": null
                  }
                ],
                "type": "User",
                "abstractKey": null
              }
            ]
          },
          {
            "kind": "InlineFragment",
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "title",
                "storageKey": null
              }
            ],
            "type": "Post",
            "abstractKey": null
          }
        ],
        "storageKey": null
      },
      {
        "alias": null,
        "args": null,
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "viewer",
        "plural": false,
        "selections": [
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "FixturesLoop8User_user"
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
        "name": "show"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "id"
      }
    ],
    "kind": "Operation",
    "name": "FixturesLoop8Query",
    "selections": [
      {
        "alias": null,
        "args": null,
        "concreteType": "Post",
        "kind": "LinkedField",
        "name": "postMatrix",
        "plural": true,
        "selections": [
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
            "name": "id",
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
        "name": "maybePostMatrix",
        "plural": true,
        "selections": [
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
            "name": "id",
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
            "name": "id",
            "variableName": "id"
          }
        ],
        "concreteType": null,
        "kind": "LinkedField",
        "name": "node",
        "plural": false,
        "selections": [
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "__typename",
            "storageKey": null
          },
          {
            "kind": "TypeDiscriminator",
            "abstractKey": "__isNode"
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "id",
            "storageKey": null
          },
          {
            "condition": "show",
            "kind": "Condition",
            "passingValue": true,
            "selections": [
              {
                "kind": "InlineFragment",
                "selections": [
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "name",
                    "storageKey": null
                  }
                ],
                "type": "User",
                "abstractKey": null
              }
            ]
          },
          {
            "kind": "InlineFragment",
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "title",
                "storageKey": null
              }
            ],
            "type": "Post",
            "abstractKey": null
          }
        ],
        "storageKey": null
      },
      {
        "alias": null,
        "args": null,
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "viewer",
        "plural": false,
        "selections": [
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "__typename",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "name",
            "storageKey": null
          },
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
    ]
  },
  "params": {
    "cacheID": "393dc990df4e61aea9fc62bb812cd7ec",
    "id": null,
    "metadata": {},
    "name": "FixturesLoop8Query",
    "operationKind": "query",
    "text": "query FixturesLoop8Query(\n  ${'$'}show: Boolean!\n  ${'$'}id: ID!\n) {\n  postMatrix {\n    title\n    id\n  }\n  maybePostMatrix {\n    title\n    id\n  }\n  node(id: ${'$'}id) {\n    __typename\n    ...FixturesLoop8Child_node\n    ... on User @include(if: ${'$'}show) {\n      name\n    }\n    ... on Post {\n      title\n    }\n    id\n  }\n  viewer {\n    ...FixturesLoop8User_user\n    id\n  }\n}\n\nfragment FixturesLoop8Child_node on Node {\n  __isNode: __typename\n  id\n}\n\nfragment FixturesLoop8User_user on User {\n  __typename\n  name\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesLoop8Query_Data = FixturesLoop8Query_Data_parse(raw)
}
