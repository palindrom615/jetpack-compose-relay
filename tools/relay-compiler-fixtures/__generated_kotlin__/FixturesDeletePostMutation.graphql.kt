/**
 * @generated SignedSource<<81babc58bb06a0427a5ce7e595937ede>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayMutation
import io.github.palindrom615.relay.runtime.query.RelayVariables


public data class FixturesDeletePostMutation_Variables(
    public val input: DeletePostInput,
) : RelayVariables<FixturesDeletePostMutation> {
    public override fun toVariablesMap(): Map<String, Any?> = buildMap {
        put("input", input.toVariablesMap())
    }
}

public data class FixturesDeletePostMutation_Data(
    public val deletePost: FixturesDeletePostMutation_Data_DeletePost?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesDeletePostMutation_Data_parse(raw: Map<String, Any?>): FixturesDeletePostMutation_Data = FixturesDeletePostMutation_Data(
    deletePost = (raw["deletePost"] as? Map<String, Any?>)?.let { FixturesDeletePostMutation_Data_DeletePost_parse(it) },
)

public data class FixturesDeletePostMutation_Data_DeletePost(
    public val clientMutationId: String?,
    public val deletedPostId: String?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesDeletePostMutation_Data_DeletePost_parse(raw: Map<String, Any?>): FixturesDeletePostMutation_Data_DeletePost = FixturesDeletePostMutation_Data_DeletePost(
    clientMutationId = raw["clientMutationId"] as? String,
    deletedPostId = raw["deletedPostId"] as? String,
)


public object FixturesDeletePostMutation : RelayMutation<FixturesDeletePostMutation_Data> {
    public const val hash: String = "3d563ed41d47111f27d9f1d0b67446e5"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "input"
      }
    ],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesDeletePostMutation",
    "selections": [
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "input",
            "variableName": "input"
          }
        ],
        "concreteType": "DeletePostPayload",
        "kind": "LinkedField",
        "name": "deletePost",
        "plural": false,
        "selections": [
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "deletedPostId",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "clientMutationId",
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
        "name": "input"
      }
    ],
    "kind": "Operation",
    "name": "FixturesDeletePostMutation",
    "selections": [
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "input",
            "variableName": "input"
          }
        ],
        "concreteType": "DeletePostPayload",
        "kind": "LinkedField",
        "name": "deletePost",
        "plural": false,
        "selections": [
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "deletedPostId",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "filters": null,
            "handle": "deleteRecord",
            "key": "",
            "kind": "ScalarHandle",
            "name": "deletedPostId"
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "clientMutationId",
            "storageKey": null
          }
        ],
        "storageKey": null
      }
    ]
  },
  "params": {
    "cacheID": "03e054c3f0071b14d62e6839902a6bd1",
    "id": null,
    "metadata": {},
    "name": "FixturesDeletePostMutation",
    "operationKind": "mutation",
    "text": "mutation FixturesDeletePostMutation(\n  ${'$'}input: DeletePostInput!\n) {\n  deletePost(input: ${'$'}input) {\n    deletedPostId\n    clientMutationId\n  }\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesDeletePostMutation_Data = FixturesDeletePostMutation_Data_parse(raw)
}
