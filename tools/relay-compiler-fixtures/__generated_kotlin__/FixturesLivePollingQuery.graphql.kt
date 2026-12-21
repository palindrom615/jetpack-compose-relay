/**
 * @generated SignedSource<<ee3df2af965ac4b2d90ec9607bd8505c>>
 * @lightSyntaxTransform
 */

package io.relaykotlin.fixtures.generated

import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.RelayArtifactJson
import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.query.RelayVariables


public class FixturesLivePollingQuery_Variables : RelayVariables<FixturesLivePollingQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}

public data class FixturesLivePollingQuery_Data(
    public val viewer: FixturesLivePollingQuery_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesLivePollingQuery_Data_parse(raw: Map<String, Any?>): FixturesLivePollingQuery_Data = FixturesLivePollingQuery_Data(
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { FixturesLivePollingQuery_Data_Viewer_parse(it) },
)

public data class FixturesLivePollingQuery_Data_Viewer(
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesLivePollingQuery_Data_Viewer_parse(raw: Map<String, Any?>): FixturesLivePollingQuery_Data_Viewer = FixturesLivePollingQuery_Data_Viewer(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)


public object FixturesLivePollingQuery : RelayQuery<FixturesLivePollingQuery_Data> {
    public const val hash: String = "9fbb7d7407330ba47fe1988725d66ff9"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesLivePollingQuery",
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
    "name": "FixturesLivePollingQuery",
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
    "cacheID": "441474468c1e5382e01986c60f6b1589",
    "id": null,
    "metadata": {
      "live": {
        "polling_interval": 2000
      }
    },
    "name": "FixturesLivePollingQuery",
    "operationKind": "query",
    "text": "query FixturesLivePollingQuery @live @client_polling(interval: 2000) {\n  viewer {\n    id\n    name\n  }\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesLivePollingQuery_Data = FixturesLivePollingQuery_Data_parse(raw)
}
