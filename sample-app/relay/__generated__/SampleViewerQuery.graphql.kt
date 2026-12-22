/**
 * @generated SignedSource<<0c73febc981fef4bcae0088225d818a1>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.sample.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public class SampleViewerQuery_Variables : RelayVariables<SampleViewerQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}

public data class SampleViewerQuery_Data(
    public val viewer: SampleViewerQuery_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun SampleViewerQuery_Data_parse(raw: Map<String, Any?>): SampleViewerQuery_Data = SampleViewerQuery_Data(
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { SampleViewerQuery_Data_Viewer_parse(it) },
)

public data class SampleViewerQuery_Data_Viewer(
    public val id: String,
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : SampleViewer_user_Key

@Suppress("UNCHECKED_CAST")
public fun SampleViewerQuery_Data_Viewer_parse(raw: Map<String, Any?>): SampleViewerQuery_Data_Viewer = SampleViewerQuery_Data_Viewer(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) SampleViewer_user selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) SampleViewer_user selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


public object SampleViewerQuery : RelayQuery<SampleViewerQuery_Data> {
    public const val hash: String = "4372543fc02250bc42d98207a03c23fd"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": null,
    "name": "SampleViewerQuery",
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
            "args": null,
            "kind": "FragmentSpread",
            "name": "SampleViewer_user"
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
    "name": "SampleViewerQuery",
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
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "postCount",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "joinedAt",
            "storageKey": null,
            "concreteType": "DateTime"
          }
        ],
        "storageKey": null
      }
    ]
  },
  "params": {
    "cacheID": "74aca5d1f2f1ded42b30e3e2fe8a352f",
    "id": null,
    "metadata": {},
    "name": "SampleViewerQuery",
    "operationKind": "query",
    "text": "query SampleViewerQuery {\n  viewer {\n    id\n    ...SampleViewer_user\n  }\n}\n\nfragment SampleViewer_user on User {\n  id\n  name\n  postCount\n  joinedAt\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): SampleViewerQuery_Data = SampleViewerQuery_Data_parse(raw)
}
