/**
 * @generated SignedSource<<8cd4bb98ad612fabe966173aaafda97e>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment


public typealias FixturesInlineUser_user_FragmentType = FixturesInlineUser_user_Key

public data class FixturesInlineUser_user_Data(
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesInlineUser_user_Data_parse(raw: Map<String, Any?>): FixturesInlineUser_user_Data = FixturesInlineUser_user_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public interface FixturesInlineUser_user_Key : FragmentRef<FixturesInlineUser_user_Data>


public object FixturesInlineUser_user : RelayFragment<FixturesInlineUser_user_Key, FixturesInlineUser_user_Data> {
    public const val hash: String = "0cb8551046138b5bf29f2fe67a416911"
    public val nodeJson: String = """{
  "kind": "InlineDataFragment",
  "name": "FixturesInlineUser_user"
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesInlineUser_user_Data = FixturesInlineUser_user_Data_parse(raw)
}
