/**
 * @generated SignedSource<<828404aef835b3c0f6ecd9aad898da30>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayRefetchableFragment


public typealias RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_FragmentType = RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Key

public data class RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data(
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data_parse(raw: Map<String, Any?>): RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data = RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public interface RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Key : FragmentRef<RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data>


public object RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend : RelayRefetchableFragment<RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Key, RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data> {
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
      "operation": {"__graphqlModule": "ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend"},
      "identifierInfo": {
        "identifierField": "id",
        "identifierQueryVariableName": "id"
      }
    }
  },
  "name": "RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend",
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
  "type": "User",
  "abstractKey": null
}"""
    public override val refetchQuery: RelayQuery<*> = ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data = RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend_Data_parse(raw)
}
