/**
 * @generated SignedSource<<873a758d11331f7c4de6edc2e3617098>>
 * @lightSyntaxTransform
 */

package io.relaykotlin.fixtures.generated

import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayArtifactJson
import io.relaykotlin.runtime.query.RelayFragment


public typealias FixturesLoop8User_user_FragmentType = FixturesLoop8User_user_Key

public data class FixturesLoop8User_user_Data(
    public val __typename: String = "User",
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesLoop8User_user_Data_parse(raw: Map<String, Any?>): FixturesLoop8User_user_Data = FixturesLoop8User_user_Data(
    __typename = (raw["__typename"] as? String) ?: "User",
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public interface FixturesLoop8User_user_Key : FragmentRef<FixturesLoop8User_user_Data>


public object FixturesLoop8User_user : RelayFragment<FixturesLoop8User_user_Key, FixturesLoop8User_user_Data> {
    public const val hash: String = "5abeaf2aa0f205c3fcb71823bedfea7b"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesLoop8User_user",
  "selections": [
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "__typename",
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
    public override fun parseData(raw: Map<String, Any?>): FixturesLoop8User_user_Data = FixturesLoop8User_user_Data_parse(raw)
}
