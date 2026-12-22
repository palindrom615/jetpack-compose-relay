/**
 * @generated SignedSource<<d6fb6d180bcc876df6974167c749f35e>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment


public typealias FixturesFeatured_posts_FragmentType = FixturesFeatured_posts_Key

public typealias FixturesFeatured_posts_Data = List<FixturesFeatured_posts_DataValueItem>

@Suppress("UNCHECKED_CAST")
public fun FixturesFeatured_posts_Data_parse(raw: Map<String, Any?>): FixturesFeatured_posts_Data = listOf(((raw as? Map<String, Any?>)?.let { FixturesFeatured_posts_DataValueItem_parse(it) }) ?: error("Relay field 'FixturesFeatured_posts_Data' was null"))

public data class FixturesFeatured_posts_DataValueItem(
    public val id: String,
    public val title: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesFeatured_posts_DataValueItem_parse(raw: Map<String, Any?>): FixturesFeatured_posts_DataValueItem = FixturesFeatured_posts_DataValueItem(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    title = (raw["title"] as? String) ?: error("Relay field 'title' was null"),
)

public interface FixturesFeatured_posts_Key : FragmentRef<FixturesFeatured_posts_Data>
public typealias FixturesFeatured_posts_Keys = List<FixturesFeatured_posts_Key>


public object FixturesFeatured_posts : RelayFragment<FixturesFeatured_posts_Key, FixturesFeatured_posts_Data> {
    public const val hash: String = "37e1bf52e44db09ff339b923d6ee6fbc"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": {
    "plural": true
  },
  "name": "FixturesFeatured_posts",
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
      "name": "title",
      "storageKey": null
    }
  ],
  "type": "Post",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesFeatured_posts_Data = FixturesFeatured_posts_Data_parse(raw)
}
