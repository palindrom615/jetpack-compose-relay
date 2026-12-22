/**
 * @generated SignedSource<<45669e073d260bc0acdcfbf137a30a70>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public class FixturesPlainSemanticQuery_Variables : RelayVariables<FixturesPlainSemanticQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}

public data class FixturesPlainSemanticQuery_Data(
    public val viewer: FixturesPlainSemanticQuery_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesPlainSemanticQuery_Data_parse(raw: Map<String, Any?>): FixturesPlainSemanticQuery_Data = FixturesPlainSemanticQuery_Data(
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { FixturesPlainSemanticQuery_Data_Viewer_parse(it) },
)

public data class FixturesPlainSemanticQuery_Data_Viewer(
    public val id: String,
    public val labels: List<String?>?,
    public val nickname: String?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesPlainSemanticQuery_Data_Viewer_parse(raw: Map<String, Any?>): FixturesPlainSemanticQuery_Data_Viewer = FixturesPlainSemanticQuery_Data_Viewer(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    labels = (raw["labels"] as? List<*>)?.map { item0 -> item0 as? String },
    nickname = raw["nickname"] as? String,
)


public object FixturesPlainSemanticQuery : RelayQuery<FixturesPlainSemanticQuery_Data> {
    public const val hash: String = "1270422485ae56e0f8112e6f1ee44b5e"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesPlainSemanticQuery",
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
            "name": "nickname",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "labels",
            "storageKey": null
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
    "name": "FixturesPlainSemanticQuery",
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
            "name": "nickname",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "labels",
            "storageKey": null
          }
        ],
        "storageKey": null
      }
    ]
  },
  "params": {
    "cacheID": "3f04792dd51ecbb386bdba9df467113f",
    "id": null,
    "metadata": {},
    "name": "FixturesPlainSemanticQuery",
    "operationKind": "query",
    "text": "query FixturesPlainSemanticQuery {\n  viewer {\n    id\n    nickname\n    labels\n  }\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesPlainSemanticQuery_Data = FixturesPlainSemanticQuery_Data_parse(raw)
}
