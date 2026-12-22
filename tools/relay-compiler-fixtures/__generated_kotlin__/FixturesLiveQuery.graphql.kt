/**
 * @generated SignedSource<<c8d0482fd88f0f586c188ece88477555>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public class FixturesLiveQuery_Variables : RelayVariables<FixturesLiveQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}

public data class FixturesLiveQuery_Data(
    public val viewer: FixturesLiveQuery_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesLiveQuery_Data_parse(raw: Map<String, Any?>): FixturesLiveQuery_Data = FixturesLiveQuery_Data(
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { FixturesLiveQuery_Data_Viewer_parse(it) },
)

public data class FixturesLiveQuery_Data_Viewer(
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesLiveQuery_Data_Viewer_parse(raw: Map<String, Any?>): FixturesLiveQuery_Data_Viewer = FixturesLiveQuery_Data_Viewer(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)


public object FixturesLiveQuery : RelayQuery<FixturesLiveQuery_Data> {
    public const val hash: String = "e4be8ddf58de515ce10d16de775093b9"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesLiveQuery",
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
    "name": "FixturesLiveQuery",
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
    "cacheID": "39bd11581557076edebf394fcd29a320",
    "id": null,
    "metadata": {},
    "name": "FixturesLiveQuery",
    "operationKind": "query",
    "text": "query FixturesLiveQuery @live {\n  viewer {\n    id\n    name\n  }\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesLiveQuery_Data = FixturesLiveQuery_Data_parse(raw)
}
