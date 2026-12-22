/**
 * @generated SignedSource<<bf530f2ab2b6114c286c1f6eaf0e3bcd>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment


public typealias FixturesLoop8Client_node_FragmentType = FixturesLoop8Client_node_Key

public data class FixturesLoop8Client_node_Data(
    public val id: String,
    public val isSelected: Boolean? = null,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesLoop8Client_node_Data_parse(raw: Map<String, Any?>): FixturesLoop8Client_node_Data = FixturesLoop8Client_node_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    isSelected = raw["isSelected"] as? Boolean,
)

public interface FixturesLoop8Client_node_Key : FragmentRef<FixturesLoop8Client_node_Data>


public object FixturesLoop8Client_node : RelayFragment<FixturesLoop8Client_node_Key, FixturesLoop8Client_node_Data> {
    public const val hash: String = "98e1ad9e5e3ab9318a827d3555dd8716"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesLoop8Client_node",
  "selections": [
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "id",
      "storageKey": null
    },
    {
      "kind": "InlineFragment",
      "selections": [
        {
          "kind": "ClientExtension",
          "selections": [
            {
              "alias": null,
              "args": null,
              "kind": "ScalarField",
              "name": "isSelected",
              "storageKey": null
            }
          ]
        }
      ],
      "type": "User",
      "abstractKey": null
    }
  ],
  "type": "Node",
  "abstractKey": "__isNode"
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesLoop8Client_node_Data = FixturesLoop8Client_node_Data_parse(raw)
}
