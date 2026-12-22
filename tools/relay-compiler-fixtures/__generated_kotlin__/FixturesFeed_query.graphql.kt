/**
 * @generated SignedSource<<c419392496ad707acadc3f06ba7bd44a>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.PaginationMetadata
import io.github.palindrom615.relay.runtime.query.RelayPaginationFragment


public typealias FixturesFeed_query_FragmentType = FixturesFeed_query_Key

public data class FixturesFeed_query_Data(
    public val feed: FixturesFeed_query_Data_Feed?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesFeed_query_Data_parse(raw: Map<String, Any?>): FixturesFeed_query_Data = FixturesFeed_query_Data(
    feed = (raw["feed"] as? Map<String, Any?>)?.let { FixturesFeed_query_Data_Feed_parse(it) },
)

public data class FixturesFeed_query_Data_Feed(
    public val edges: List<FixturesFeed_query_Data_Feed_EdgesItem?>?,
    public val pageInfo: FixturesFeed_query_Data_Feed_PageInfo,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesFeed_query_Data_Feed_parse(raw: Map<String, Any?>): FixturesFeed_query_Data_Feed = FixturesFeed_query_Data_Feed(
    edges = (raw["edges"] as? List<*>)?.map { item0 -> (item0 as? Map<String, Any?>)?.let { FixturesFeed_query_Data_Feed_EdgesItem_parse(it) } },
    pageInfo = ((raw["pageInfo"] as? Map<String, Any?>)?.let { FixturesFeed_query_Data_Feed_PageInfo_parse(it) }) ?: error("Relay field 'pageInfo' was null"),
)

public data class FixturesFeed_query_Data_Feed_EdgesItem(
    public val cursor: String?,
    public val node: FixturesFeed_query_Data_Feed_EdgesItem_Node?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesFeed_query_Data_Feed_EdgesItem_parse(raw: Map<String, Any?>): FixturesFeed_query_Data_Feed_EdgesItem = FixturesFeed_query_Data_Feed_EdgesItem(
    cursor = raw["cursor"] as? String,
    node = (raw["node"] as? Map<String, Any?>)?.let { FixturesFeed_query_Data_Feed_EdgesItem_Node_parse(it) },
)

public data class FixturesFeed_query_Data_Feed_EdgesItem_Node(
    public val id: String,
    public val title: String,
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesPostCard_post_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesFeed_query_Data_Feed_EdgesItem_Node_parse(raw: Map<String, Any?>): FixturesFeed_query_Data_Feed_EdgesItem_Node = FixturesFeed_query_Data_Feed_EdgesItem_Node(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    title = (raw["title"] as? String) ?: error("Relay field 'title' was null"),
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesPostCard_post selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesPostCard_post selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)

public data class FixturesFeed_query_Data_Feed_PageInfo(
    public val endCursor: String?,
    public val hasNextPage: Boolean,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesFeed_query_Data_Feed_PageInfo_parse(raw: Map<String, Any?>): FixturesFeed_query_Data_Feed_PageInfo = FixturesFeed_query_Data_Feed_PageInfo(
    endCursor = raw["endCursor"] as? String,
    hasNextPage = (raw["hasNextPage"] as? Boolean) ?: error("Relay field 'hasNextPage' was null"),
)

public interface FixturesFeed_query_Key : FragmentRef<FixturesFeed_query_Data>


public object FixturesFeed_query : RelayPaginationFragment<FixturesFeed_query_Key, FixturesFeed_query_Data> {
    public const val hash: String = "a46d8f07f21ca359d5a14fd98d730282"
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
          "feed"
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
          "feed"
        ]
      },
      "fragmentPathInResult": [],
      "operation": {"__graphqlModule": "FixturesFeedPaginationQuery"}
    }
  },
  "name": "FixturesFeed_query",
  "selections": [
    {
      "alias": "feed",
      "args": null,
      "concreteType": "PostConnection",
      "kind": "LinkedField",
      "name": "__FixturesFeed_feed_connection",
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
                  "args": null,
                  "kind": "FragmentSpread",
                  "name": "FixturesPostCard_post"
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
    }
  ],
  "type": "Query",
  "abstractKey": null
}"""
    public override val refetchQuery: RelayQuery<*> = FixturesFeedPaginationQuery
    public override val paginationMetadata: PaginationMetadata by lazy { RelayArtifactJson.parseFragmentArtifact(nodeJson).refetchMetadata!!.pagination!! }
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesFeed_query_Data = FixturesFeed_query_Data_parse(raw)
}
