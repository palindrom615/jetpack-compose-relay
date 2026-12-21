/**
 * @generated SignedSource<<8c8f31a1cadcfae6f5d3b349e3af2f8b>>
 * @lightSyntaxTransform
 */

package io.relaykotlin.fixtures.generated

import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayArtifactJson
import io.relaykotlin.runtime.query.RelayFragment


public typealias FixturesUserGreeting_user_FragmentType = FixturesUserGreeting_user_Key

public data class FixturesUserGreeting_user_Data(
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesUserGreeting_user_Data_parse(raw: Map<String, Any?>): FixturesUserGreeting_user_Data = FixturesUserGreeting_user_Data(
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public interface FixturesUserGreeting_user_Key : FragmentRef<FixturesUserGreeting_user_Data>


public object FixturesUserGreeting_user : RelayFragment<FixturesUserGreeting_user_Key, FixturesUserGreeting_user_Data> {
    public const val hash: String = "9e778473b9afdca8d7347b172d68b9db"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesUserGreeting_user",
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
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesUserGreeting_user_Data = FixturesUserGreeting_user_Data_parse(raw)
}
