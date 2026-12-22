/**
 * @generated SignedSource<<f42328964d2e5acafa6233e190778625>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.PaginationMetadata
import io.github.palindrom615.relay.runtime.query.RelayPaginationFragment


public typealias FixturesUserPosts_user_FragmentType = FixturesUserPosts_user_Key

public data class FixturesUserPosts_user_Data(
    public val id: String,
    public val posts: FixturesUserPosts_user_Data_Posts?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesUserPosts_user_Data_parse(raw: Map<String, Any?>): FixturesUserPosts_user_Data = FixturesUserPosts_user_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    posts = (raw["posts"] as? Map<String, Any?>)?.let { FixturesUserPosts_user_Data_Posts_parse(it) },
)

public data class FixturesUserPosts_user_Data_Posts(
    public val edges: List<FixturesUserPosts_user_Data_Posts_EdgesItem?>?,
    public val pageInfo: FixturesUserPosts_user_Data_Posts_PageInfo,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesUserPosts_user_Data_Posts_parse(raw: Map<String, Any?>): FixturesUserPosts_user_Data_Posts = FixturesUserPosts_user_Data_Posts(
    edges = (raw["edges"] as? List<*>)?.map { item0 -> (item0 as? Map<String, Any?>)?.let { FixturesUserPosts_user_Data_Posts_EdgesItem_parse(it) } },
    pageInfo = ((raw["pageInfo"] as? Map<String, Any?>)?.let { FixturesUserPosts_user_Data_Posts_PageInfo_parse(it) }) ?: error("Relay field 'pageInfo' was null"),
)

public data class FixturesUserPosts_user_Data_Posts_EdgesItem(
    public val cursor: String?,
    public val node: FixturesUserPosts_user_Data_Posts_EdgesItem_Node?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesUserPosts_user_Data_Posts_EdgesItem_parse(raw: Map<String, Any?>): FixturesUserPosts_user_Data_Posts_EdgesItem = FixturesUserPosts_user_Data_Posts_EdgesItem(
    cursor = raw["cursor"] as? String,
    node = (raw["node"] as? Map<String, Any?>)?.let { FixturesUserPosts_user_Data_Posts_EdgesItem_Node_parse(it) },
)

public data class FixturesUserPosts_user_Data_Posts_EdgesItem_Node(
    public val id: String,
    public val title: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesUserPosts_user_Data_Posts_EdgesItem_Node_parse(raw: Map<String, Any?>): FixturesUserPosts_user_Data_Posts_EdgesItem_Node = FixturesUserPosts_user_Data_Posts_EdgesItem_Node(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    title = (raw["title"] as? String) ?: error("Relay field 'title' was null"),
)

public data class FixturesUserPosts_user_Data_Posts_PageInfo(
    public val endCursor: String?,
    public val hasNextPage: Boolean,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesUserPosts_user_Data_Posts_PageInfo_parse(raw: Map<String, Any?>): FixturesUserPosts_user_Data_Posts_PageInfo = FixturesUserPosts_user_Data_Posts_PageInfo(
    endCursor = raw["endCursor"] as? String,
    hasNextPage = (raw["hasNextPage"] as? Boolean) ?: error("Relay field 'hasNextPage' was null"),
)

public interface FixturesUserPosts_user_Key : FragmentRef<FixturesUserPosts_user_Data>


public object FixturesUserPosts_user : RelayPaginationFragment<FixturesUserPosts_user_Key, FixturesUserPosts_user_Data> {
    public const val hash: String = "4d4d051d823ae54865f2f1616ca88d8c"
    public val nodeJson: String = """{
  "argumentDefinitions": [
    {
      "defaultValue": 2,
      "kind": "LocalArgument",
      "name": "count"
    },
    {
      "defaultValue": null,
      "kind": "LocalArgument",
      "name": "cursor"
    }
  ],
  "kind": "Fragment",
  "metadata": {
    "connection": [
      {
        "count": "count",
        "cursor": "cursor",
        "direction": "forward",
        "path": [
          "posts"
        ]
      }
    ],
    "refetch": {
      "connection": {
        "forward": {
          "count": "count",
          "cursor": "cursor"
        },
        "backward": null,
        "path": [
          "posts"
        ]
      },
      "fragmentPathInResult": [
        "node"
      ],
      "operation": {"__graphqlModule": "FixturesUserPostsPaginationQuery"},
      "identifierInfo": {
        "identifierField": "id",
        "identifierQueryVariableName": "id"
      }
    }
  },
  "name": "FixturesUserPosts_user",
  "selections": [
    {
      "alias": "posts",
      "args": null,
      "concreteType": "PostConnection",
      "kind": "LinkedField",
      "name": "__FixturesUserPosts_posts_connection",
      "plural": false,
      "selections": [
        {
          "alias": null,
          "args": null,
          "concreteType": "PostEdge",
          "kind": "LinkedField",
          "name": "edges",
          "plural": true,
          "selections": [
            {
              "alias": null,
              "args": null,
              "concreteType": "Post",
              "kind": "LinkedField",
              "name": "node",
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
                  "name": "title",
                  "storageKey": null
                },
                {
                  "alias": null,
                  "args": null,
                  "kind": "ScalarField",
                  "name": "__typename",
                  "storageKey": null
                }
              ],
              "storageKey": null
            },
            {
              "alias": null,
              "args": null,
              "kind": "ScalarField",
              "name": "cursor",
              "storageKey": null
            }
          ],
          "storageKey": null
        },
        {
          "alias": null,
          "args": null,
          "concreteType": "PageInfo",
          "kind": "LinkedField",
          "name": "pageInfo",
          "plural": false,
          "selections": [
            {
              "alias": null,
              "args": null,
              "kind": "ScalarField",
              "name": "hasNextPage",
              "storageKey": null
            },
            {
              "alias": null,
              "args": null,
              "kind": "ScalarField",
              "name": "endCursor",
              "storageKey": null
            }
          ],
          "storageKey": null
        }
      ],
      "storageKey": null
    },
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
    public override val refetchQuery: RelayQuery<*> = FixturesUserPostsPaginationQuery
    public override val paginationMetadata: PaginationMetadata by lazy { RelayArtifactJson.parseFragmentArtifact(nodeJson).refetchMetadata!!.pagination!! }
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesUserPosts_user_Data = FixturesUserPosts_user_Data_parse(raw)
}
