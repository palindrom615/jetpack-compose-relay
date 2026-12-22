/**
 * @generated SignedSource<<e0fb6c5a3609b32755b32f3cdb904700>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public class FixturesPollingQuery_Variables : RelayVariables<FixturesPollingQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}

public data class FixturesPollingQuery_Data(
    public val viewer: FixturesPollingQuery_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesPollingQuery_Data_parse(raw: Map<String, Any?>): FixturesPollingQuery_Data = FixturesPollingQuery_Data(
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { FixturesPollingQuery_Data_Viewer_parse(it) },
)

public data class FixturesPollingQuery_Data_Viewer(
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesPollingQuery_Data_Viewer_parse(raw: Map<String, Any?>): FixturesPollingQuery_Data_Viewer = FixturesPollingQuery_Data_Viewer(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)


public object FixturesPollingQuery : RelayQuery<FixturesPollingQuery_Data> {
    public const val hash: String = "157ca3be337f73c113d4e6e68f124f94"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesPollingQuery",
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
    "name": "FixturesPollingQuery",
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
    "cacheID": "8f353d8b75288581b3f816f4c0f0eb4f",
    "id": null,
    "metadata": {
      "live": {
        "polling_interval": 5000
      }
    },
    "name": "FixturesPollingQuery",
    "operationKind": "query",
    "text": "query FixturesPollingQuery @client_polling(interval: 5000) {\n  viewer {\n    id\n    name\n  }\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesPollingQuery_Data = FixturesPollingQuery_Data_parse(raw)
}
