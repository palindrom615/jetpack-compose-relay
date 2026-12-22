/**
 * @generated SignedSource<<1ac48b919613bc58116eecef232d491e>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayRefetchableFragment


public typealias RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_FragmentType = RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Key

public data class RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data(
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data_parse(raw: Map<String, Any?>): RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data = RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public interface RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Key : FragmentRef<RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data>


public object RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner : RelayRefetchableFragment<RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Key, RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data> {
    public const val hash: String = "6426d73b7b1656c30bb02493af55ae27"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": {
    "refetch": {
      "connection": null,
      "fragmentPathInResult": [
        "node"
      ],
      "operation": {"__graphqlModule": "ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner"},
      "identifierInfo": {
        "identifierField": "id",
        "identifierQueryVariableName": "id"
      }
    }
  },
  "name": "RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner",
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
    public override val refetchQuery: RelayQuery<*> = ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data = RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner_Data_parse(raw)
}
