/**
 * @generated SignedSource<<b4425bbc79154e78547ae31679b5fdb9>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public class FixturesInlineQuery_Variables : RelayVariables<FixturesInlineQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}

public data class FixturesInlineQuery_Data(
    public val viewer: FixturesInlineQuery_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesInlineQuery_Data_parse(raw: Map<String, Any?>): FixturesInlineQuery_Data = FixturesInlineQuery_Data(
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { FixturesInlineQuery_Data_Viewer_parse(it) },
)

public data class FixturesInlineQuery_Data_Viewer(
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesInlineUser_user_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesInlineQuery_Data_Viewer_parse(raw: Map<String, Any?>): FixturesInlineQuery_Data_Viewer = FixturesInlineQuery_Data_Viewer(
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesInlineUser_user selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesInlineUser_user selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


public object FixturesInlineQuery : RelayQuery<FixturesInlineQuery_Data> {
    public const val hash: String = "9dcf96397f3c7dd6fd82b7c3fafed7fb"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesInlineQuery",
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
            "kind": "InlineDataFragmentSpread",
            "name": "FixturesInlineUser_user",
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
            "args": null,
            "argumentDefinitions": []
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
    "argumentDefinitions": [],
    "kind": "Operation",
    "name": "FixturesInlineQuery",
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
          }
        ],
        "storageKey": null
      }
    ]
  },
  "params": {
    "cacheID": "575202c9b984a68612a7637056d9095e",
    "id": null,
    "metadata": {},
    "name": "FixturesInlineQuery",
    "operationKind": "query",
    "text": "query FixturesInlineQuery {\n  viewer {\n    ...FixturesInlineUser_user\n    id\n  }\n}\n\nfragment FixturesInlineUser_user on User {\n  id\n  name\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesInlineQuery_Data = FixturesInlineQuery_Data_parse(raw)
}
