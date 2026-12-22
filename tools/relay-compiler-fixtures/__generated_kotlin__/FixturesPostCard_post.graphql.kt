/**
 * @generated SignedSource<<72446de640a07f9f26d05f89a6252cbb>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment


public typealias FixturesPostCard_post_FragmentType = FixturesPostCard_post_Key

public data class FixturesPostCard_post_Data(
    public val author: FixturesPostCard_post_Data_Author?,
    public val createdAt: Any?,
    public val id: String,
    public val status: PostStatus,
    public val tags: List<String>,
    public val title: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesPostCard_post_Data_parse(raw: Map<String, Any?>): FixturesPostCard_post_Data = FixturesPostCard_post_Data(
    author = (raw["author"] as? Map<String, Any?>)?.let { FixturesPostCard_post_Data_Author_parse(it) },
    createdAt = raw["createdAt"],
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    status = (raw["status"] as? String)?.let { PostStatus.safeValueOf(it) } ?: error("Relay field 'status' was null"),
    tags = ((raw["tags"] as? List<*>)?.map { item0 -> (item0 as? String) ?: error("Relay field 'tags' was null") }) ?: error("Relay field 'tags' was null"),
    title = (raw["title"] as? String) ?: error("Relay field 'title' was null"),
)

public data class FixturesPostCard_post_Data_Author(
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesPostCard_post_Data_Author_parse(raw: Map<String, Any?>): FixturesPostCard_post_Data_Author = FixturesPostCard_post_Data_Author(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public interface FixturesPostCard_post_Key : FragmentRef<FixturesPostCard_post_Data>


public object FixturesPostCard_post : RelayFragment<FixturesPostCard_post_Key, FixturesPostCard_post_Data> {
    public const val hash: String = "34585537dbaa27bef41a886865bb83fb"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesPostCard_post",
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
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "status",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "createdAt",
      "storageKey": null,
      "concreteType": "DateTime"
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "tags",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "concreteType": "User",
      "kind": "LinkedField",
      "name": "author",
      "plural": false,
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
      "storageKey": null
    }
  ],
  "type": "Post",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesPostCard_post_Data = FixturesPostCard_post_Data_parse(raw)
}
