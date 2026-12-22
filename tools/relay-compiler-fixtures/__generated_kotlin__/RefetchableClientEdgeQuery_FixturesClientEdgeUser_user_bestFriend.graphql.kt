/**
 * @generated SignedSource<<1fa65e91a8df9fba37f0aaf370bd40a9>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayRefetchableFragment


public typealias RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_FragmentType = RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_Key

public data class RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_Data(
    public val id: String,
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesClientEdgeFriend_user_Key

@Suppress("UNCHECKED_CAST")
public fun RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_Data_parse(raw: Map<String, Any?>): RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_Data = RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesClientEdgeFriend_user selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesClientEdgeFriend_user selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)

public interface RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_Key : FragmentRef<RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_Data>


public object RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend : RelayRefetchableFragment<RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_Key, RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_Data> {
    public const val hash: String = "53e654c55e690e166dfb319b89113fb6"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": {
    "refetch": {
      "connection": null,
      "fragmentPathInResult": [
        "node"
      ],
      "operation": {"__graphqlModule": "ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend"},
      "identifierInfo": {
        "identifierField": "id",
        "identifierQueryVariableName": "id"
      }
    }
  },
  "name": "RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend",
  "selections": [
    {
      "args": null,
      "kind": "FragmentSpread",
      "name": "FixturesClientEdgeFriend_user"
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
    public override val refetchQuery: RelayQuery<*> = ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_Data = RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend_Data_parse(raw)
}
