/**
 * @generated SignedSource<<f291575317462e755362348bf3275d02>>
 * @relayHash 82e9c37d86d57ca3b3a8acb2218d7ad0
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.persisted

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public class PersistedViewerQuery_Variables : RelayVariables<PersistedViewerQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}

public data class PersistedViewerQuery_Data(
    public val viewer: PersistedViewerQuery_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun PersistedViewerQuery_Data_parse(raw: Map<String, Any?>): PersistedViewerQuery_Data = PersistedViewerQuery_Data(
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { PersistedViewerQuery_Data_Viewer_parse(it) },
)

public data class PersistedViewerQuery_Data_Viewer(
    public val id: String,
    public val name: String?,
)

@Suppress("UNCHECKED_CAST")
public fun PersistedViewerQuery_Data_Viewer_parse(raw: Map<String, Any?>): PersistedViewerQuery_Data_Viewer = PersistedViewerQuery_Data_Viewer(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = raw["name"] as? String,
)


public object PersistedViewerQuery : RelayQuery<PersistedViewerQuery_Data> {
    public const val hash: String = "f2da4a16341ebb264149e21ef5662f62"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": null,
    "name": "PersistedViewerQuery",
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
    ],
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [],
    "kind": "Operation",
    "name": "PersistedViewerQuery",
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
    "id": "8116ef629fa9a8956cc6410a32b436c8bbe2d2b59a892748df84d190f1fa8366",
    "metadata": {},
    "name": "PersistedViewerQuery",
    "operationKind": "query",
    "text": null
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): PersistedViewerQuery_Data = PersistedViewerQuery_Data_parse(raw)
}
