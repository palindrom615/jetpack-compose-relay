/**
 * @generated SignedSource<<5e5919be0858e881af95aa2e48c1fe09>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment


public typealias FixturesUserBestFriend_user_FragmentType = FixturesUserBestFriend_user_Key

public data class FixturesUserBestFriend_user_Data(
    public val id: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesUserBestFriend_user_Data_parse(raw: Map<String, Any?>): FixturesUserBestFriend_user_Data = FixturesUserBestFriend_user_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
)

public interface FixturesUserBestFriend_user_Key : FragmentRef<FixturesUserBestFriend_user_Data>


public object FixturesUserBestFriend_user : RelayFragment<FixturesUserBestFriend_user_Key, FixturesUserBestFriend_user_Data> {
    public const val hash: String = "5e8521c05e47e31d25503884a8793cad"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesUserBestFriend_user",
  "selections": [
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "id",
      "storageKey": null
    }
  ],
  "type": "User",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesUserBestFriend_user_Data = FixturesUserBestFriend_user_Data_parse(raw)
}
