/**
 * @generated SignedSource<<cd1deb66a1e629f4b4513d475cb7ed6b>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment
import io.github.palindrom615.relay.runtime.store.RelayResolverRegistry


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


/** Typed Relay Resolver data for GraphQL type `User`. Limited to fields selected in this artifact. */
public data class FixturesClientEdgeUser_user_User_ResolverData(
    public val id: String,
) {
    public fun toMap(): Map<String, Any?> = buildMap {
        put("id", id)
    }
    public companion object {
        @Suppress("UNCHECKED_CAST")
        public fun fromMap(raw: Map<String, Any?>): FixturesClientEdgeUser_user_User_ResolverData = FixturesClientEdgeUser_user_User_ResolverData(
            id = (raw["id"] as? String) ?: error("Relay resolver field 'id' was null"),
        )
    }
}

/** Typed Relay Resolver data for GraphQL type `LocalProfile`. Limited to fields selected in this artifact. */
public data class FixturesClientEdgeUser_user_LocalProfile_ResolverData(
    public val displayName: String? = null,
    public val score: Int? = null,
    public val friend: FixturesClientEdgeUser_user_User_ResolverData? = null,
) {
    public fun toMap(): Map<String, Any?> = buildMap {
        displayName?.let { v -> put("displayName", v) }
        score?.let { v -> put("score", v) }
        friend?.let { v -> put("friend", (v).toMap()) }
    }
    public companion object {
        @Suppress("UNCHECKED_CAST")
        public fun fromMap(raw: Map<String, Any?>): FixturesClientEdgeUser_user_LocalProfile_ResolverData = FixturesClientEdgeUser_user_LocalProfile_ResolverData(
            displayName = raw["displayName"] as? String,
            score = (raw["score"] as? Number)?.toInt(),
            friend = (raw["friend"] as? FixturesClientEdgeUser_user_User_ResolverData) ?: (raw["friend"] as? Map<String, Any?>)?.let { FixturesClientEdgeUser_user_User_ResolverData.fromMap(it) },
        )
    }
}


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

    /** Registers the `User.bestFriend` Relay Resolver implementation. */
    public fun registerBestFriendResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: FixturesUserBestFriend_user_Data?, args: Map<String, Any?>) -> FixturesClientEdgeUser_user_User_ResolverData?,
    ) {
        registry.register("User", "bestFriend") { dep, args ->
            (resolver(dep?.let { raw -> FixturesUserBestFriend_user.parseData(raw) }, args))?.let { mapOf("id" to it.id) }
        }
    }

    /** Registers the `User.profile` Relay Resolver implementation. */
    public fun registerProfileResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: FixturesUserProfile_user_Data?, args: Map<String, Any?>) -> FixturesClientEdgeUser_user_LocalProfile_ResolverData?,
    ) {
        registry.register("User", "profile") { dep, args ->
            resolver(dep?.let { raw -> FixturesUserProfile_user.parseData(raw) }, args)
        }
    }

    /** Registers the `LocalProfile.displayName` Relay Resolver implementation. */
    @Suppress("UNCHECKED_CAST")
    public fun registerDisplayNameResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: FixturesClientEdgeUser_user_LocalProfile_ResolverData?, args: Map<String, Any?>) -> String?,
    ) {
        registry.register("LocalProfile", "displayName") { dep, args ->
            resolver((dep?.get("__relay_model_instance") as? FixturesClientEdgeUser_user_LocalProfile_ResolverData) ?: (dep?.get("__relay_model_instance") as? Map<String, Any?>)?.let { FixturesClientEdgeUser_user_LocalProfile_ResolverData.fromMap(it) }, args)
        }
    }

    /** Registers the `LocalProfile.score` Relay Resolver implementation. */
    @Suppress("UNCHECKED_CAST")
    public fun registerScoreResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: FixturesClientEdgeUser_user_LocalProfile_ResolverData?, args: Map<String, Any?>) -> Int?,
    ) {
        registry.register("LocalProfile", "score") { dep, args ->
            resolver((dep?.get("__relay_model_instance") as? FixturesClientEdgeUser_user_LocalProfile_ResolverData) ?: (dep?.get("__relay_model_instance") as? Map<String, Any?>)?.let { FixturesClientEdgeUser_user_LocalProfile_ResolverData.fromMap(it) }, args)
        }
    }

    /** Registers the `LocalProfile.friend` Relay Resolver implementation. */
    @Suppress("UNCHECKED_CAST")
    public fun registerFriendResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: FixturesClientEdgeUser_user_LocalProfile_ResolverData?, args: Map<String, Any?>) -> FixturesClientEdgeUser_user_User_ResolverData?,
    ) {
        registry.register("LocalProfile", "friend") { dep, args ->
            (resolver((dep?.get("__relay_model_instance") as? FixturesClientEdgeUser_user_LocalProfile_ResolverData) ?: (dep?.get("__relay_model_instance") as? Map<String, Any?>)?.let { FixturesClientEdgeUser_user_LocalProfile_ResolverData.fromMap(it) }, args))?.let { mapOf("id" to it.id) }
        }
    }
}
