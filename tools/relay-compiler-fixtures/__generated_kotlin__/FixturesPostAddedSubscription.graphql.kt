/**
 * @generated SignedSource<<15eb1e518d100e6da6ddefef1e1cea1a>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelaySubscription
import io.github.palindrom615.relay.runtime.query.RelayVariables


public class FixturesPostAddedSubscription_Variables : RelayVariables<FixturesPostAddedSubscription> {
    public override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}

public data class FixturesPostAddedSubscription_Data(
    public val postAdded: FixturesPostAddedSubscription_Data_PostAdded?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesPostAddedSubscription_Data_parse(raw: Map<String, Any?>): FixturesPostAddedSubscription_Data = FixturesPostAddedSubscription_Data(
    postAdded = (raw["postAdded"] as? Map<String, Any?>)?.let { FixturesPostAddedSubscription_Data_PostAdded_parse(it) },
)

public data class FixturesPostAddedSubscription_Data_PostAdded(
    public val id: String,
    public val status: PostStatus,
    public val title: String,
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesPostCard_post_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesPostAddedSubscription_Data_PostAdded_parse(raw: Map<String, Any?>): FixturesPostAddedSubscription_Data_PostAdded = FixturesPostAddedSubscription_Data_PostAdded(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    status = (raw["status"] as? String)?.let { PostStatus.safeValueOf(it) } ?: error("Relay field 'status' was null"),
    title = (raw["title"] as? String) ?: error("Relay field 'title' was null"),
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesPostCard_post selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesPostCard_post selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


public object FixturesPostAddedSubscription : RelaySubscription<FixturesPostAddedSubscription_Data> {
    public const val hash: String = "9ff6efc9b2898d92a44e7dd8c6bd554c"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesPostAddedSubscription",
    "selections": [
      {
        "alias": null,
        "args": null,
        "concreteType": "Post",
        "kind": "LinkedField",
        "name": "postAdded",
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
            "name": "status",
            "storageKey": null
          },
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "FixturesPostCard_post"
          }
        ],
        "storageKey": null
      }
    ],
    "type": "Subscription",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [],
    "kind": "Operation",
    "name": "FixturesPostAddedSubscription",
    "selections": [
      {
        "alias": null,
        "args": null,
        "concreteType": "Post",
        "kind": "LinkedField",
        "name": "postAdded",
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
        "storageKey": null
      }
    ]
  },
  "params": {
    "cacheID": "b8f031da5fbe25ad70b366b67fc72f0c",
    "id": null,
    "metadata": {},
    "name": "FixturesPostAddedSubscription",
    "operationKind": "subscription",
    "text": "subscription FixturesPostAddedSubscription {\n  postAdded {\n    id\n    title\n    status\n    ...FixturesPostCard_post\n  }\n}\n\nfragment FixturesPostCard_post on Post {\n  id\n  title\n  status\n  createdAt\n  tags\n  author {\n    id\n    name\n  }\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesPostAddedSubscription_Data = FixturesPostAddedSubscription_Data_parse(raw)
}
