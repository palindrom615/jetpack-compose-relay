/**
 * @generated SignedSource<<a736e67ef77eea497dd7e6be3cc4a428>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public class FixturesClientQuery_Variables : RelayVariables<FixturesClientQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}

public data class FixturesClientQuery_Data(
    public val localCounter: Int?,
    public val viewer: FixturesClientQuery_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesClientQuery_Data_parse(raw: Map<String, Any?>): FixturesClientQuery_Data = FixturesClientQuery_Data(
    localCounter = (raw["localCounter"] as? Number)?.toInt(),
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { FixturesClientQuery_Data_Viewer_parse(it) },
)

public data class FixturesClientQuery_Data_Viewer(
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesClientUser_user_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesClientQuery_Data_Viewer_parse(raw: Map<String, Any?>): FixturesClientQuery_Data_Viewer = FixturesClientQuery_Data_Viewer(
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesClientUser_user selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesClientUser_user selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


public object FixturesClientQuery : RelayQuery<FixturesClientQuery_Data> {
    public const val hash: String = "e843972020816d5eb3565b17bb6273d2"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesClientQuery",
    "selections": [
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
            "name": "FixturesClientUser_user"
          }
        ],
        "storageKey": null
      },
      {
        "kind": "ClientExtension",
        "selections": [
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "localCounter",
            "storageKey": null
          }
        ]
      }
    ],
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [],
    "kind": "Operation",
    "name": "FixturesClientQuery",
    "selections": [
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
            "name": "id",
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
            "name": "greeting",
            "args": null,
            "fragment": {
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
            },
            "kind": "RelayResolver",
            "storageKey": null,
            "isOutputType": true
          },
          {
            "kind": "ClientExtension",
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "isSelected",
                "storageKey": null
              },
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "draftNote",
                "storageKey": null
              }
            ]
          }
        ],
        "storageKey": null
      },
      {
        "kind": "ClientExtension",
        "selections": [
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "localCounter",
            "storageKey": null
          }
        ]
      }
    ]
  },
  "params": {
    "cacheID": "b6d1f3c75280eb318f3b8d81ec3371c9",
    "id": null,
    "metadata": {},
    "name": "FixturesClientQuery",
    "operationKind": "query",
    "text": "query FixturesClientQuery {\n  viewer {\n    ...FixturesClientUser_user\n    id\n  }\n}\n\nfragment FixturesClientUser_user on User {\n  id\n  name\n  ...FixturesUserGreeting_user\n}\n\nfragment FixturesUserGreeting_user on User {\n  name\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesClientQuery_Data = FixturesClientQuery_Data_parse(raw)
}
