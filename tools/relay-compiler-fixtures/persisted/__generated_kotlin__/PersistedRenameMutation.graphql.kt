/**
 * @generated SignedSource<<0dd3bfbcbeeb3721df4ceb945926d5b9>>
 * @relayHash 99ed4a023adc670f7fd87e957224709b
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.persisted

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayMutation
import io.github.palindrom615.relay.runtime.query.RelayVariables


public data class PersistedRenameMutation_Variables(
    public val name: String,
) : RelayVariables<PersistedRenameMutation> {
    public override fun toVariablesMap(): Map<String, Any?> = buildMap {
        put("name", name)
    }
}

public data class PersistedRenameMutation_Data(
    public val renameViewer: PersistedRenameMutation_Data_RenameViewer?,
)

@Suppress("UNCHECKED_CAST")
public fun PersistedRenameMutation_Data_parse(raw: Map<String, Any?>): PersistedRenameMutation_Data = PersistedRenameMutation_Data(
    renameViewer = (raw["renameViewer"] as? Map<String, Any?>)?.let { PersistedRenameMutation_Data_RenameViewer_parse(it) },
)

public data class PersistedRenameMutation_Data_RenameViewer(
    public val id: String,
    public val name: String?,
)

@Suppress("UNCHECKED_CAST")
public fun PersistedRenameMutation_Data_RenameViewer_parse(raw: Map<String, Any?>): PersistedRenameMutation_Data_RenameViewer = PersistedRenameMutation_Data_RenameViewer(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = raw["name"] as? String,
)


public object PersistedRenameMutation : RelayMutation<PersistedRenameMutation_Data> {
    public const val hash: String = "16fa640373e71979af6e001c6090ab22"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "name"
      }
    ],
    "kind": "Fragment",
    "metadata": null,
    "name": "PersistedRenameMutation",
    "selections": [
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "name",
            "variableName": "name"
          }
        ],
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "renameViewer",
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
    "type": "Mutation",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "name"
      }
    ],
    "kind": "Operation",
    "name": "PersistedRenameMutation",
    "selections": [
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "name",
            "variableName": "name"
          }
        ],
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "renameViewer",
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
    "id": "13bfad9891c61c57980e5c6a8c7e758e7a29920fb2a3d7fe75d40089b80b019f",
    "metadata": {},
    "name": "PersistedRenameMutation",
    "operationKind": "mutation",
    "text": null
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): PersistedRenameMutation_Data = PersistedRenameMutation_Data_parse(raw)
}
