/**
 * @generated SignedSource<<4149f281f1df2b82396acd8e9e563e62>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment


public typealias FixturesLoop8Child_node_FragmentType = FixturesLoop8Child_node_Key

public data class FixturesLoop8Child_node_Data(
    public val id: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesLoop8Child_node_Data_parse(raw: Map<String, Any?>): FixturesLoop8Child_node_Data = FixturesLoop8Child_node_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
)

public interface FixturesLoop8Child_node_Key : FragmentRef<FixturesLoop8Child_node_Data>


public object FixturesLoop8Child_node : RelayFragment<FixturesLoop8Child_node_Key, FixturesLoop8Child_node_Data> {
    public const val hash: String = "5d0a428030e9899450480e230878ce09"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesLoop8Child_node",
  "selections": [
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "id",
      "storageKey": null
    }
  ],
  "type": "Node",
  "abstractKey": "__isNode"
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesLoop8Child_node_Data = FixturesLoop8Child_node_Data_parse(raw)
}
