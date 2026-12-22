/**
 * @generated SignedSource<<18ee97c5867dcb4f762079ba3e5facb1>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public data class ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Variables(
    public val id: String,
) : RelayVariables<ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner> {
    public override fun toVariablesMap(): Map<String, Any?> = buildMap {
        put("id", id)
    }
}

public data class ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data(
    public val node: ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data_Node?,
)

@Suppress("UNCHECKED_CAST")
public fun ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data_parse(raw: Map<String, Any?>): ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data = ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data(
    node = (raw["node"] as? Map<String, Any?>)?.let { ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data_Node_parse(it) },
)

public data class ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data_Node(
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Key

@Suppress("UNCHECKED_CAST")
public fun ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data_Node_parse(raw: Map<String, Any?>): ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data_Node = ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data_Node(
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


public object ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner : RelayQuery<ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data> {
    public const val hash: String = "6426d73b7b1656c30bb02493af55ae27"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "id"
      }
    ],
    "kind": "Fragment",
    "metadata": null,
    "name": "ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner",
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
        "concreteType": null,
        "kind": "LinkedField",
        "name": "node",
        "plural": false,
        "selections": [
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner"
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
      }
    ],
    "kind": "Operation",
    "name": "ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner",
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
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "id",
            "storageKey": null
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
              }
            ],
            "type": "User",
            "abstractKey": null
          }
        ],
        "storageKey": null
      }
    ]
  },
  "params": {
    "cacheID": "d3491e051931b8878a45aa9fde477e35",
    "id": null,
    "metadata": {},
    "name": "ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner",
    "operationKind": "query",
    "text": "query ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner(\n  ${'$'}id: ID!\n) {\n  node(id: ${'$'}id) {\n    __typename\n    ...RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner\n    id\n  }\n}\n\nfragment RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner on User {\n  id\n  name\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data = ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data_parse(raw)
}
