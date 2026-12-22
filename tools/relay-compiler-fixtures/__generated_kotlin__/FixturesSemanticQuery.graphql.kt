/**
 * @generated SignedSource<<59d8f0db0393be697cf156a443c98652>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public class FixturesSemanticQuery_Variables : RelayVariables<FixturesSemanticQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}

public data class FixturesSemanticQuery_Data(
    public val viewer: FixturesSemanticQuery_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesSemanticQuery_Data_parse(raw: Map<String, Any?>): FixturesSemanticQuery_Data = FixturesSemanticQuery_Data(
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { FixturesSemanticQuery_Data_Viewer_parse(it) },
)

public data class FixturesSemanticQuery_Data_Viewer(
    public val avatarUrl: String,
    public val bio: String,
    public val id: String,
    public val labels: List<String>,
    public val nickname: String,
    public val riskyBio: String,
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesSemantic_user_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesSemanticQuery_Data_Viewer_parse(raw: Map<String, Any?>): FixturesSemanticQuery_Data_Viewer = FixturesSemanticQuery_Data_Viewer(
    avatarUrl = (raw["avatarUrl"] as? String) ?: error("Relay field 'avatarUrl' was null"),
    bio = (raw["bio"] as? String) ?: error("Relay field 'bio' was null"),
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    labels = ((raw["labels"] as? List<*>)?.map { item0 -> (item0 as? String) ?: error("Relay field 'labels' was null") }) ?: error("Relay field 'labels' was null"),
    nickname = (raw["nickname"] as? String) ?: error("Relay field 'nickname' was null"),
    riskyBio = (raw["riskyBio"] as? String) ?: error("Relay field 'riskyBio' was null"),
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesSemantic_user selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesSemantic_user selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


public object FixturesSemanticQuery : RelayQuery<FixturesSemanticQuery_Data> {
    public const val hash: String = "5f4b93216c031d477698fe9c9a81c2eb"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": {
      "throwOnFieldError": true
    },
    "name": "FixturesSemanticQuery",
    "selections": [
      {
        "alias": null,
        "args": null,
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "viewer",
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
            "name": "nickname",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "labels",
            "storageKey": null
          },
          {
            "kind": "RequiredField",
            "field": {
              "alias": null,
              "args": null,
              "kind": "ScalarField",
              "name": "bio",
              "storageKey": null
            },
            "action": "LOG"
          },
          {
            "kind": "RequiredField",
            "field": {
              "alias": null,
              "args": null,
              "kind": "ScalarField",
              "name": "avatarUrl",
              "storageKey": null
            },
            "action": "NONE"
          },
          {
            "kind": "RequiredField",
            "field": {
              "alias": null,
              "args": null,
              "kind": "ScalarField",
              "name": "riskyBio",
              "storageKey": null
            },
            "action": "THROW"
          },
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "FixturesSemantic_user"
          }
        ],
        "storageKey": null
      }
    ],
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [],
    "kind": "Operation",
    "name": "FixturesSemanticQuery",
    "selections": [
      {
        "alias": null,
        "args": null,
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "viewer",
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
            "name": "nickname",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "labels",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "bio",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "avatarUrl",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "riskyBio",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "concreteType": "User",
            "kind": "LinkedField",
            "name": "semanticBestFriend",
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
                "name": "nickname",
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
    "cacheID": "9e4e9679c27f431366ff59220493fe9a",
    "id": null,
    "metadata": {},
    "name": "FixturesSemanticQuery",
    "operationKind": "query",
    "text": "query FixturesSemanticQuery {\n  viewer {\n    id\n    nickname\n    labels\n    bio\n    avatarUrl\n    riskyBio\n    ...FixturesSemantic_user\n  }\n}\n\nfragment FixturesSemantic_user on User {\n  id\n  nickname\n  labels\n  semanticBestFriend {\n    id\n    nickname\n  }\n  riskyBio\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesSemanticQuery_Data = FixturesSemanticQuery_Data_parse(raw)
}
