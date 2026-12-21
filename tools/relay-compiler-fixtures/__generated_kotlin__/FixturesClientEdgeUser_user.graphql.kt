/**
 * @generated SignedSource<<1ead1725578450d2caec7110a9d8e855>>
 * @lightSyntaxTransform
 */

package io.relaykotlin.fixtures.generated

import io.relaykotlin.runtime.store.DataID
import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayArtifactJson
import io.relaykotlin.runtime.query.RelayFragment


public typealias FixturesClientEdgeUser_user_FragmentType = FixturesClientEdgeUser_user_Key

public data class FixturesClientEdgeUser_user_Data(
    public val bestFriend: FixturesClientEdgeUser_user_Data_BestFriend?,
    public val id: String,
    public val name: String,
    public val profile: FixturesClientEdgeUser_user_Data_Profile?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesClientEdgeUser_user_Data_parse(raw: Map<String, Any?>): FixturesClientEdgeUser_user_Data = FixturesClientEdgeUser_user_Data(
    bestFriend = (raw["bestFriend"] as? Map<String, Any?>)?.let { FixturesClientEdgeUser_user_Data_BestFriend_parse(it) },
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
    profile = (raw["profile"] as? Map<String, Any?>)?.let { FixturesClientEdgeUser_user_Data_Profile_parse(it) },
)

public data class FixturesClientEdgeUser_user_Data_BestFriend(
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesClientEdgeFriend_user_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesClientEdgeUser_user_Data_BestFriend_parse(raw: Map<String, Any?>): FixturesClientEdgeUser_user_Data_BestFriend = FixturesClientEdgeUser_user_Data_BestFriend(
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesClientEdgeFriend_user selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesClientEdgeFriend_user selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)

public data class FixturesClientEdgeUser_user_Data_Profile(
    public val displayName: String?,
    public val friend: FixturesClientEdgeUser_user_Data_Profile_Friend?,
    public val score: Int?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesClientEdgeUser_user_Data_Profile_parse(raw: Map<String, Any?>): FixturesClientEdgeUser_user_Data_Profile = FixturesClientEdgeUser_user_Data_Profile(
    displayName = raw["displayName"] as? String,
    friend = (raw["friend"] as? Map<String, Any?>)?.let { FixturesClientEdgeUser_user_Data_Profile_Friend_parse(it) },
    score = (raw["score"] as? Number)?.toInt(),
)

public data class FixturesClientEdgeUser_user_Data_Profile_Friend(
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesClientEdgeUser_user_Data_Profile_Friend_parse(raw: Map<String, Any?>): FixturesClientEdgeUser_user_Data_Profile_Friend = FixturesClientEdgeUser_user_Data_Profile_Friend(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public interface FixturesClientEdgeUser_user_Key : FragmentRef<FixturesClientEdgeUser_user_Data>


public object FixturesClientEdgeUser_user : RelayFragment<FixturesClientEdgeUser_user_Key, FixturesClientEdgeUser_user_Data> {
    public const val hash: String = "53e654c55e690e166dfb319b89113fb6"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": {
    "hasClientEdges": true
  },
  "name": "FixturesClientEdgeUser_user",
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
    },
    {
      "kind": "ClientEdgeToServerObject",
      "operation": {"__graphqlModule": "ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend"},
      "backingField": {
        "alias": null,
        "args": null,
        "fragment": {
          "args": null,
          "kind": "FragmentSpread",
          "name": "FixturesUserBestFriend_user"
        },
        "kind": "RelayResolver",
        "name": "bestFriend",
        "resolverModule": {"__jsModule": "../src/FixturesClientEdges.js", "importName": "bestFriend"},
        "path": "bestFriend"
      },
      "linkedField": {
        "alias": null,
        "args": null,
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "bestFriend",
        "plural": false,
        "selections": [
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "FixturesClientEdgeFriend_user"
          }
        ],
        "storageKey": null
      }
    },
    {
      "kind": "ClientEdgeToClientObject",
      "concreteType": "LocalProfile",
      "modelResolvers": null,
      "serverObjectOperations": null,
      "backingField": {
        "alias": null,
        "args": null,
        "fragment": {
          "args": null,
          "kind": "FragmentSpread",
          "name": "FixturesUserProfile_user"
        },
        "kind": "RelayResolver",
        "name": "profile",
        "resolverModule": {"__jsModule": "../src/FixturesClientEdges.js", "importName": "profile"},
        "path": "profile",
        "normalizationInfo": {
          "kind": "WeakModel",
          "concreteType": "LocalProfile",
          "plural": false
        }
      },
      "linkedField": {
        "alias": null,
        "args": null,
        "concreteType": "LocalProfile",
        "kind": "LinkedField",
        "name": "profile",
        "plural": false,
        "selections": [
          {
            "alias": null,
            "args": null,
            "fragment": {
              "args": null,
              "kind": "FragmentSpread",
              "name": "LocalProfile____relay_model_instance"
            },
            "kind": "RelayResolver",
            "name": "displayName",
            "resolverModule": {"__relayResolverModel": {"graphqlModuleName": "LocalProfile____relay_model_instance", "graphqlModulePath": "LocalProfile____relay_model_instance", "resolverFn": {"__jsModule": "../src/FixturesClientEdges.js", "importName": "displayName"}, "injectedFieldName": "__relay_model_instance", "injectedFieldIsPlural": true}},
            "path": "profile.displayName"
          },
          {
            "alias": null,
            "args": null,
            "fragment": {
              "args": null,
              "kind": "FragmentSpread",
              "name": "LocalProfile____relay_model_instance"
            },
            "kind": "RelayResolver",
            "name": "score",
            "resolverModule": {"__relayResolverModel": {"graphqlModuleName": "LocalProfile____relay_model_instance", "graphqlModulePath": "LocalProfile____relay_model_instance", "resolverFn": {"__jsModule": "../src/FixturesClientEdges.js", "importName": "score"}, "injectedFieldName": "__relay_model_instance", "injectedFieldIsPlural": true}},
            "path": "profile.score"
          },
          {
            "kind": "ClientEdgeToServerObject",
            "operation": {"__graphqlModule": "ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend"},
            "backingField": {
              "alias": null,
              "args": null,
              "fragment": {
                "args": null,
                "kind": "FragmentSpread",
                "name": "LocalProfile____relay_model_instance"
              },
              "kind": "RelayResolver",
              "name": "friend",
              "resolverModule": {"__relayResolverModel": {"graphqlModuleName": "LocalProfile____relay_model_instance", "graphqlModulePath": "LocalProfile____relay_model_instance", "resolverFn": {"__jsModule": "../src/FixturesClientEdges.js", "importName": "friend"}, "injectedFieldName": "__relay_model_instance", "injectedFieldIsPlural": true}},
              "path": "profile.friend"
            },
            "linkedField": {
              "alias": null,
              "args": null,
              "concreteType": "User",
              "kind": "LinkedField",
              "name": "friend",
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
          }
        ],
        "storageKey": null
      }
    }
  ],
  "type": "User",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesClientEdgeUser_user_Data = FixturesClientEdgeUser_user_Data_parse(raw)
}
