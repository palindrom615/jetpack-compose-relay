/**
 * @generated SignedSource<<d3363298c32d50f1b5aabab9c9c84d57>>
 * @lightSyntaxTransform
 */

package io.relaykotlin.sample.generated

import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayArtifactJson
import io.relaykotlin.runtime.query.RelayFragment


public typealias SampleViewer_user_FragmentType = SampleViewer_user_Key

public data class SampleViewer_user_Data(
    public val id: String,
    public val joinedAt: kotlin.String?,
    public val name: String,
    public val postCount: Int,
)

@Suppress("UNCHECKED_CAST")
public fun SampleViewer_user_Data_parse(raw: Map<String, Any?>): SampleViewer_user_Data = SampleViewer_user_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    joinedAt = raw["joinedAt"]?.let { rawValue -> (rawValue as? kotlin.String) ?: error("Relay field of custom scalar 'DateTime' (mapped to kotlin.String) held an undecodable value; register a ScalarCodec for 'DateTime' on RelayStore.scalarCodecs so it is decoded before parseData") },
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
    postCount = (raw["postCount"] as? Number)?.toInt() ?: error("Relay field 'postCount' was null"),
)

public interface SampleViewer_user_Key : FragmentRef<SampleViewer_user_Data>


public object SampleViewer_user : RelayFragment<SampleViewer_user_Key, SampleViewer_user_Data> {
    public const val hash: String = "b57718dcbd2a3a92d2d2869f4c227114"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "SampleViewer_user",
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
  "type": "User",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): SampleViewer_user_Data = SampleViewer_user_Data_parse(raw)
}
