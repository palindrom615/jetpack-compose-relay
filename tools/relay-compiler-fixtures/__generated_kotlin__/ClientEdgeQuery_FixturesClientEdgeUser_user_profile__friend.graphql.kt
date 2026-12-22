/**
 * @generated SignedSource<<dbc8f6fc230caf152ca5206172d1004b>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public data class ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Variables(
    public val id: String,
) : RelayVariables<ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend> {
    public override fun toVariablesMap(): Map<String, Any?> = buildMap {
        put("id", id)
    }
}

public data class ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data(
    public val node: ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data_Node?,
)

@Suppress("UNCHECKED_CAST")
public fun ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data_parse(raw: Map<String, Any?>): ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data = ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data(
    node = (raw["node"] as? Map<String, Any?>)?.let { ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data_Node_parse(it) },
)

public data class ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data_Node(
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Key

@Suppress("UNCHECKED_CAST")
public fun ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data_Node_parse(raw: Map<String, Any?>): ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data_Node = ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data_Node(
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


public object ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend : RelayQuery<ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data> {
    public const val hash: String = "53e654c55e690e166dfb319b89113fb6"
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
    "name": "ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend",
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
            "name": "RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend"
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
    "name": "ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend",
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
    "cacheID": "4d69e5c44867cde83bbb67072b110e22",
    "id": null,
    "metadata": {},
    "name": "ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend",
    "operationKind": "query",
    "text": "query ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend(\n  ${'$'}id: ID!\n) {\n  node(id: ${'$'}id) {\n    __typename\n    ...RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend\n    id\n  }\n}\n\nfragment RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend on User {\n  id\n  name\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data = ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data_parse(raw)
}
