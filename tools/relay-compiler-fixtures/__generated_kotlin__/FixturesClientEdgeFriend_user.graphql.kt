/**
 * @generated SignedSource<<2b0e46c5e908b001726ba3b13f1a2ada>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment


public typealias FixturesClientEdgeFriend_user_FragmentType = FixturesClientEdgeFriend_user_Key

public data class FixturesClientEdgeFriend_user_Data(
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesClientEdgeFriend_user_Data_parse(raw: Map<String, Any?>): FixturesClientEdgeFriend_user_Data = FixturesClientEdgeFriend_user_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public interface FixturesClientEdgeFriend_user_Key : FragmentRef<FixturesClientEdgeFriend_user_Data>


public object FixturesClientEdgeFriend_user : RelayFragment<FixturesClientEdgeFriend_user_Key, FixturesClientEdgeFriend_user_Data> {
    public const val hash: String = "0a0bf56f6f917910d1437ff401a201f3"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesClientEdgeFriend_user",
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
  "type": "User",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesClientEdgeFriend_user_Data = FixturesClientEdgeFriend_user_Data_parse(raw)
}
