/**
 * @generated SignedSource<<e8b1ca1d127d001bd0e3ed5b5d319440>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment


public typealias FixturesLoop8Node_node_FragmentType = FixturesLoop8Node_node_Key

public data class FixturesLoop8Node_node_Data(
    public val name: String? = null,
    public val title: String? = null,
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesLoop8Child_node_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesLoop8Node_node_Data_parse(raw: Map<String, Any?>): FixturesLoop8Node_node_Data = FixturesLoop8Node_node_Data(
    name = raw["name"] as? String,
    title = raw["title"] as? String,
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesLoop8Child_node selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesLoop8Child_node selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)

public interface FixturesLoop8Node_node_Key : FragmentRef<FixturesLoop8Node_node_Data>


public object FixturesLoop8Node_node : RelayFragment<FixturesLoop8Node_node_Key, FixturesLoop8Node_node_Data> {
    public const val hash: String = "dfe75e82c0c463c3015553ff23dcb5c3"
    public val nodeJson: String = """{
  "argumentDefinitions": [
    {
      "defaultValue": false,
      "kind": "LocalArgument",
      "name": "show"
    }
  ],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesLoop8Node_node",
  "selections": [
    {
      "args": null,
      "kind": "FragmentSpread",
      "name": "FixturesLoop8Child_node"
    },
    {
      "condition": "show",
      "kind": "Condition",
      "passingValue": true,
      "selections": [
        {
          "kind": "InlineFragment",
          "selections": [
            {
              "alias": null,
              "args": null,
              "kind": "ScalarField",
              "name": "name",
              "storageKey": null
            }
          ],
          "type": "User",
          "abstractKey": null
        }
      ]
    },
    {
      "kind": "InlineFragment",
      "selections": [
        {
          "alias": null,
          "args": null,
          "kind": "ScalarField",
          "name": "title",
          "storageKey": null
        }
      ],
      "type": "Post",
      "abstractKey": null
    }
  ],
  "type": "Node",
  "abstractKey": "__isNode"
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesLoop8Node_node_Data = FixturesLoop8Node_node_Data_parse(raw)
}
