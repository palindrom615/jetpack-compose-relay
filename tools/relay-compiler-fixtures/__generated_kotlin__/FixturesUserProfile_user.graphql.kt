/**
 * @generated SignedSource<<f4ca7adc65df1cf92fbfca21bc062ffd>>
 * @lightSyntaxTransform
 */

package io.relaykotlin.fixtures.generated

import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayArtifactJson
import io.relaykotlin.runtime.query.RelayFragment


public typealias FixturesUserProfile_user_FragmentType = FixturesUserProfile_user_Key

public data class FixturesUserProfile_user_Data(
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesUserProfile_user_Data_parse(raw: Map<String, Any?>): FixturesUserProfile_user_Data = FixturesUserProfile_user_Data(
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public interface FixturesUserProfile_user_Key : FragmentRef<FixturesUserProfile_user_Data>


public object FixturesUserProfile_user : RelayFragment<FixturesUserProfile_user_Key, FixturesUserProfile_user_Data> {
    public const val hash: String = "1b0faf66e8e4f4978052dcba189e360e"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesUserProfile_user",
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
    public override fun parseData(raw: Map<String, Any?>): FixturesUserProfile_user_Data = FixturesUserProfile_user_Data_parse(raw)
}
