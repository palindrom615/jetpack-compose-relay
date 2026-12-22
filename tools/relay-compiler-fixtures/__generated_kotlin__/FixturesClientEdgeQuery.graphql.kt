/**
 * @generated SignedSource<<5734f4b76adb961cb43fcee868a4e0d4>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables
import io.github.palindrom615.relay.runtime.store.RelayResolverRegistry


public class FixturesClientEdgeQuery_Variables : RelayVariables<FixturesClientEdgeQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}

public data class FixturesClientEdgeQuery_Data(
    public val profiles: List<FixturesClientEdgeQuery_Data_ProfilesItem?>?,
    public val savedFilter: FixturesClientEdgeQuery_Data_SavedFilter?,
    public val viewer: FixturesClientEdgeQuery_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesClientEdgeQuery_Data_parse(raw: Map<String, Any?>): FixturesClientEdgeQuery_Data = FixturesClientEdgeQuery_Data(
    profiles = (raw["profiles"] as? List<*>)?.map { item0 -> (item0 as? Map<String, Any?>)?.let { FixturesClientEdgeQuery_Data_ProfilesItem_parse(it) } },
    savedFilter = (raw["savedFilter"] as? Map<String, Any?>)?.let { FixturesClientEdgeQuery_Data_SavedFilter_parse(it) },
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { FixturesClientEdgeQuery_Data_Viewer_parse(it) },
)

public data class FixturesClientEdgeQuery_Data_ProfilesItem(
    public val displayName: String?,
    public val score: Int?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesClientEdgeQuery_Data_ProfilesItem_parse(raw: Map<String, Any?>): FixturesClientEdgeQuery_Data_ProfilesItem = FixturesClientEdgeQuery_Data_ProfilesItem(
    displayName = raw["displayName"] as? String,
    score = (raw["score"] as? Number)?.toInt(),
)

public data class FixturesClientEdgeQuery_Data_SavedFilter(
    public val label: String?,
    public val owner: FixturesClientEdgeQuery_Data_SavedFilter_Owner?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesClientEdgeQuery_Data_SavedFilter_parse(raw: Map<String, Any?>): FixturesClientEdgeQuery_Data_SavedFilter = FixturesClientEdgeQuery_Data_SavedFilter(
    label = raw["label"] as? String,
    owner = (raw["owner"] as? Map<String, Any?>)?.let { FixturesClientEdgeQuery_Data_SavedFilter_Owner_parse(it) },
)

public data class FixturesClientEdgeQuery_Data_SavedFilter_Owner(
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesClientEdgeQuery_Data_SavedFilter_Owner_parse(raw: Map<String, Any?>): FixturesClientEdgeQuery_Data_SavedFilter_Owner = FixturesClientEdgeQuery_Data_SavedFilter_Owner(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public data class FixturesClientEdgeQuery_Data_Viewer(
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesClientEdgeUser_user_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesClientEdgeQuery_Data_Viewer_parse(raw: Map<String, Any?>): FixturesClientEdgeQuery_Data_Viewer = FixturesClientEdgeQuery_Data_Viewer(
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesClientEdgeUser_user selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesClientEdgeUser_user selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


/** Typed Relay Resolver data for GraphQL type `SavedFilter`. Limited to fields selected in this artifact. */
public data class FixturesClientEdgeQuery_SavedFilter_ResolverData(
    public val id: String,
    public val label: String? = null,
    public val owner: FixturesClientEdgeQuery_User_ResolverData? = null,
) {
    public fun toMap(): Map<String, Any?> = buildMap {
        put("id", id)
        label?.let { v -> put("label", v) }
        owner?.let { v -> put("owner", (v).toMap()) }
    }
    public companion object {
        @Suppress("UNCHECKED_CAST")
        public fun fromMap(raw: Map<String, Any?>): FixturesClientEdgeQuery_SavedFilter_ResolverData = FixturesClientEdgeQuery_SavedFilter_ResolverData(
            id = (raw["id"] as? String) ?: error("Relay resolver field 'id' was null"),
            label = raw["label"] as? String,
            owner = (raw["owner"] as? FixturesClientEdgeQuery_User_ResolverData) ?: (raw["owner"] as? Map<String, Any?>)?.let { FixturesClientEdgeQuery_User_ResolverData.fromMap(it) },
        )
    }
}

/** Typed Relay Resolver data for GraphQL type `User`. Limited to fields selected in this artifact. */
public data class FixturesClientEdgeQuery_User_ResolverData(
    public val id: String,
) {
    public fun toMap(): Map<String, Any?> = buildMap {
        put("id", id)
    }
    public companion object {
        @Suppress("UNCHECKED_CAST")
        public fun fromMap(raw: Map<String, Any?>): FixturesClientEdgeQuery_User_ResolverData = FixturesClientEdgeQuery_User_ResolverData(
            id = (raw["id"] as? String) ?: error("Relay resolver field 'id' was null"),
        )
    }
}

/** Typed Relay Resolver data for GraphQL type `LocalProfile`. Limited to fields selected in this artifact. */
public data class FixturesClientEdgeQuery_LocalProfile_ResolverData(
    public val displayName: String? = null,
    public val score: Int? = null,
) {
    public fun toMap(): Map<String, Any?> = buildMap {
        displayName?.let { v -> put("displayName", v) }
        score?.let { v -> put("score", v) }
    }
    public companion object {
        @Suppress("UNCHECKED_CAST")
        public fun fromMap(raw: Map<String, Any?>): FixturesClientEdgeQuery_LocalProfile_ResolverData = FixturesClientEdgeQuery_LocalProfile_ResolverData(
            displayName = raw["displayName"] as? String,
            score = (raw["score"] as? Number)?.toInt(),
        )
    }
}


public object FixturesClientEdgeQuery : RelayQuery<FixturesClientEdgeQuery_Data> {
    public const val hash: String = "6426d73b7b1656c30bb02493af55ae27"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": {
      "hasClientEdges": true
    },
    "name": "FixturesClientEdgeQuery",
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
            "args": null,
            "kind": "FragmentSpread",
            "name": "FixturesClientEdgeUser_user"
          }
        ],
        "storageKey": null
      },
      {
        "kind": "ClientEdgeToClientObject",
        "concreteType": "SavedFilter",
        "modelResolvers": {
          "SavedFilter": {
            "alias": null,
            "args": null,
            "fragment": {
              "args": null,
              "kind": "FragmentSpread",
              "name": "SavedFilter__id"
            },
            "kind": "RelayResolver",
            "name": "__relay_model_instance",
            "resolverModule": {"__relayResolverModel": {"graphqlModuleName": "SavedFilter__id", "graphqlModulePath": "SavedFilter__id", "resolverFn": {"__jsModule": "../src/FixturesClientEdges.js", "importName": "SavedFilter"}, "injectedFieldName": "id", "injectedFieldIsPlural": true}},
            "path": "savedFilter.__relay_model_instance"
          }
        },
        "serverObjectOperations": null,
        "backingField": {
          "alias": null,
          "args": null,
          "fragment": null,
          "kind": "RelayResolver",
          "name": "savedFilter",
          "resolverModule": {"__jsModule": "../src/FixturesClientEdges.js", "importName": "savedFilter"},
          "path": "savedFilter"
        },
        "linkedField": {
          "alias": null,
          "args": null,
          "concreteType": "SavedFilter",
          "kind": "LinkedField",
          "name": "savedFilter",
          "plural": false,
          "selections": [
            {
              "alias": null,
              "args": null,
              "fragment": {
                "args": null,
                "kind": "FragmentSpread",
                "name": "SavedFilter____relay_model_instance"
              },
              "kind": "RelayResolver",
              "name": "label",
              "resolverModule": {"__relayResolverModel": {"graphqlModuleName": "SavedFilter____relay_model_instance", "graphqlModulePath": "SavedFilter____relay_model_instance", "resolverFn": {"__jsModule": "../src/FixturesClientEdges.js", "importName": "label"}, "injectedFieldName": "__relay_model_instance", "injectedFieldIsPlural": true}},
              "path": "savedFilter.label"
            },
            {
              "kind": "ClientEdgeToServerObject",
              "operation": {"__graphqlModule": "ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner"},
              "backingField": {
                "alias": null,
                "args": null,
                "fragment": {
                  "args": null,
                  "kind": "FragmentSpread",
                  "name": "SavedFilter____relay_model_instance"
                },
                "kind": "RelayResolver",
                "name": "owner",
                "resolverModule": {"__relayResolverModel": {"graphqlModuleName": "SavedFilter____relay_model_instance", "graphqlModulePath": "SavedFilter____relay_model_instance", "resolverFn": {"__jsModule": "../src/FixturesClientEdges.js", "importName": "owner"}, "injectedFieldName": "__relay_model_instance", "injectedFieldIsPlural": true}},
                "path": "savedFilter.owner"
              },
              "linkedField": {
                "alias": null,
                "args": null,
                "concreteType": "User",
                "kind": "LinkedField",
                "name": "owner",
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
      },
      {
        "kind": "ClientEdgeToClientObject",
        "concreteType": "LocalProfile",
        "modelResolvers": null,
        "serverObjectOperations": null,
        "backingField": {
          "alias": null,
          "args": null,
          "fragment": null,
          "kind": "RelayResolver",
          "name": "profiles",
          "resolverModule": {"__jsModule": "../src/FixturesClientEdges.js", "importName": "profiles"},
          "path": "profiles",
          "normalizationInfo": {
            "kind": "WeakModel",
            "concreteType": "LocalProfile",
            "plural": true
          }
        },
        "linkedField": {
          "alias": null,
          "args": null,
          "concreteType": "LocalProfile",
          "kind": "LinkedField",
          "name": "profiles",
          "plural": true,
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
              "path": "profiles.displayName"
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
              "path": "profiles.score"
            }
          ],
          "storageKey": null
        }
      }
    ],
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [],
    "kind": "Operation",
    "name": "FixturesClientEdgeQuery",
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
            "name": "name",
            "storageKey": null
          },
          {
            "name": "bestFriend",
            "args": null,
            "fragment": {
              "kind": "InlineFragment",
              "selections": [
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
            },
            "kind": "RelayResolver",
            "storageKey": null,
            "isOutputType": false
          },
          {
            "kind": "ClientEdgeToClientObject",
            "backingField": {
              "name": "profile",
              "args": null,
              "fragment": {
                "kind": "InlineFragment",
                "selections": [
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
              },
              "kind": "RelayResolver",
              "storageKey": null,
              "isOutputType": true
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
                  "name": "displayName",
                  "args": null,
                  "fragment": {
                    "kind": "InlineFragment",
                    "selections": [
                      {
                        "alias": null,
                        "args": null,
                        "kind": "ScalarField",
                        "name": "__relay_model_instance",
                        "storageKey": null,
                        "concreteType": "LocalProfileModel"
                      }
                    ],
                    "type": "LocalProfile",
                    "abstractKey": null
                  },
                  "kind": "RelayResolver",
                  "storageKey": null,
                  "isOutputType": true
                },
                {
                  "name": "score",
                  "args": null,
                  "fragment": {
                    "kind": "InlineFragment",
                    "selections": [
                      {
                        "alias": null,
                        "args": null,
                        "kind": "ScalarField",
                        "name": "__relay_model_instance",
                        "storageKey": null,
                        "concreteType": "LocalProfileModel"
                      }
                    ],
                    "type": "LocalProfile",
                    "abstractKey": null
                  },
                  "kind": "RelayResolver",
                  "storageKey": null,
                  "isOutputType": true
                },
                {
                  "name": "friend",
                  "args": null,
                  "fragment": {
                    "kind": "InlineFragment",
                    "selections": [
                      {
                        "alias": null,
                        "args": null,
                        "kind": "ScalarField",
                        "name": "__relay_model_instance",
                        "storageKey": null,
                        "concreteType": "LocalProfileModel"
                      }
                    ],
                    "type": "LocalProfile",
                    "abstractKey": null
                  },
                  "kind": "RelayResolver",
                  "storageKey": null,
                  "isOutputType": false
                }
              ],
              "storageKey": null
            }
          }
        ],
        "storageKey": null
      },
      {
        "kind": "ClientEdgeToClientObject",
        "backingField": {
          "name": "savedFilter",
          "args": null,
          "fragment": null,
          "kind": "RelayResolver",
          "storageKey": null,
          "isOutputType": false
        },
        "linkedField": {
          "alias": null,
          "args": null,
          "concreteType": "SavedFilter",
          "kind": "LinkedField",
          "name": "savedFilter",
          "plural": false,
          "selections": [
            {
              "name": "label",
              "args": null,
              "fragment": {
                "kind": "InlineFragment",
                "selections": [
                  {
                    "name": "__relay_model_instance",
                    "args": null,
                    "fragment": {
                      "kind": "InlineFragment",
                      "selections": [
                        {
                          "alias": null,
                          "args": null,
                          "kind": "ScalarField",
                          "name": "id",
                          "storageKey": null
                        }
                      ],
                      "type": "SavedFilter",
                      "abstractKey": null
                    },
                    "kind": "RelayResolver",
                    "storageKey": null,
                    "isOutputType": false
                  }
                ],
                "type": "SavedFilter",
                "abstractKey": null
              },
              "kind": "RelayResolver",
              "storageKey": null,
              "isOutputType": true
            },
            {
              "name": "owner",
              "args": null,
              "fragment": {
                "kind": "InlineFragment",
                "selections": [
                  {
                    "name": "__relay_model_instance",
                    "args": null,
                    "fragment": {
                      "kind": "InlineFragment",
                      "selections": [
                        {
                          "alias": null,
                          "args": null,
                          "kind": "ScalarField",
                          "name": "id",
                          "storageKey": null
                        }
                      ],
                      "type": "SavedFilter",
                      "abstractKey": null
                    },
                    "kind": "RelayResolver",
                    "storageKey": null,
                    "isOutputType": false
                  }
                ],
                "type": "SavedFilter",
                "abstractKey": null
              },
              "kind": "RelayResolver",
              "storageKey": null,
              "isOutputType": false
            },
            {
              "alias": null,
              "args": null,
              "kind": "ScalarField",
              "name": "id",
              "storageKey": null
            }
          ],
          "storageKey": null
        }
      },
      {
        "kind": "ClientEdgeToClientObject",
        "backingField": {
          "name": "profiles",
          "args": null,
          "fragment": null,
          "kind": "RelayResolver",
          "storageKey": null,
          "isOutputType": true
        },
        "linkedField": {
          "alias": null,
          "args": null,
          "concreteType": "LocalProfile",
          "kind": "LinkedField",
          "name": "profiles",
          "plural": true,
          "selections": [
            {
              "name": "displayName",
              "args": null,
              "fragment": {
                "kind": "InlineFragment",
                "selections": [
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "__relay_model_instance",
                    "storageKey": null,
                    "concreteType": "LocalProfileModel"
                  }
                ],
                "type": "LocalProfile",
                "abstractKey": null
              },
              "kind": "RelayResolver",
              "storageKey": null,
              "isOutputType": true
            },
            {
              "name": "score",
              "args": null,
              "fragment": {
                "kind": "InlineFragment",
                "selections": [
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "__relay_model_instance",
                    "storageKey": null,
                    "concreteType": "LocalProfileModel"
                  }
                ],
                "type": "LocalProfile",
                "abstractKey": null
              },
              "kind": "RelayResolver",
              "storageKey": null,
              "isOutputType": true
            }
          ],
          "storageKey": null
        }
      }
    ]
  },
  "params": {
    "cacheID": "50e515f4caac1dff2b067c78b8bc2696",
    "id": null,
    "metadata": {},
    "name": "FixturesClientEdgeQuery",
    "operationKind": "query",
    "text": "query FixturesClientEdgeQuery {\n  viewer {\n    ...FixturesClientEdgeUser_user\n    id\n  }\n}\n\nfragment FixturesClientEdgeUser_user on User {\n  id\n  name\n  ...FixturesUserBestFriend_user\n  ...FixturesUserProfile_user\n}\n\nfragment FixturesUserBestFriend_user on User {\n  id\n}\n\nfragment FixturesUserProfile_user on User {\n  name\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesClientEdgeQuery_Data = FixturesClientEdgeQuery_Data_parse(raw)

    /** Registers the `Query.savedFilter` Relay Resolver implementation. */
    public fun registerSavedFilterResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: Map<String, Any?>?, args: Map<String, Any?>) -> FixturesClientEdgeQuery_SavedFilter_ResolverData?,
    ) {
        registry.register("Query", "savedFilter") { dep, args ->
            (resolver(dep, args))?.let { mapOf("id" to it.id) }
        }
    }

    /** Registers the `SavedFilter` model resolver (strong client type). */
    public fun registerSavedFilterModelResolver(
        registry: RelayResolverRegistry,
        resolver: (id: String) -> FixturesClientEdgeQuery_SavedFilter_ResolverData,
    ) {
        registry.register("SavedFilter", "__relay_model_instance") { dep, _ ->
            resolver(dep?.get("id") as? String ?: error("Model resolver for 'SavedFilter' requires an id"))
        }
    }

    /** Registers the `SavedFilter.label` Relay Resolver implementation. */
    @Suppress("UNCHECKED_CAST")
    public fun registerLabelResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: FixturesClientEdgeQuery_SavedFilter_ResolverData?, args: Map<String, Any?>) -> String?,
    ) {
        registry.register("SavedFilter", "label") { dep, args ->
            resolver((dep?.get("__relay_model_instance") as? FixturesClientEdgeQuery_SavedFilter_ResolverData) ?: (dep?.get("__relay_model_instance") as? Map<String, Any?>)?.let { FixturesClientEdgeQuery_SavedFilter_ResolverData.fromMap(it) }, args)
        }
    }

    /** Registers the `SavedFilter.owner` Relay Resolver implementation. */
    @Suppress("UNCHECKED_CAST")
    public fun registerOwnerResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: FixturesClientEdgeQuery_SavedFilter_ResolverData?, args: Map<String, Any?>) -> FixturesClientEdgeQuery_User_ResolverData?,
    ) {
        registry.register("SavedFilter", "owner") { dep, args ->
            (resolver((dep?.get("__relay_model_instance") as? FixturesClientEdgeQuery_SavedFilter_ResolverData) ?: (dep?.get("__relay_model_instance") as? Map<String, Any?>)?.let { FixturesClientEdgeQuery_SavedFilter_ResolverData.fromMap(it) }, args))?.let { mapOf("id" to it.id) }
        }
    }

    /** Registers the `Query.profiles` Relay Resolver implementation. */
    public fun registerProfilesResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: Map<String, Any?>?, args: Map<String, Any?>) -> List<FixturesClientEdgeQuery_LocalProfile_ResolverData?>?,
    ) {
        registry.register("Query", "profiles") { dep, args ->
            resolver(dep, args)
        }
    }

    /** Registers the `LocalProfile.displayName` Relay Resolver implementation. */
    @Suppress("UNCHECKED_CAST")
    public fun registerDisplayNameResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: FixturesClientEdgeQuery_LocalProfile_ResolverData?, args: Map<String, Any?>) -> String?,
    ) {
        registry.register("LocalProfile", "displayName") { dep, args ->
            resolver((dep?.get("__relay_model_instance") as? FixturesClientEdgeQuery_LocalProfile_ResolverData) ?: (dep?.get("__relay_model_instance") as? Map<String, Any?>)?.let { FixturesClientEdgeQuery_LocalProfile_ResolverData.fromMap(it) }, args)
        }
    }

    /** Registers the `LocalProfile.score` Relay Resolver implementation. */
    @Suppress("UNCHECKED_CAST")
    public fun registerScoreResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: FixturesClientEdgeQuery_LocalProfile_ResolverData?, args: Map<String, Any?>) -> Int?,
    ) {
        registry.register("LocalProfile", "score") { dep, args ->
            resolver((dep?.get("__relay_model_instance") as? FixturesClientEdgeQuery_LocalProfile_ResolverData) ?: (dep?.get("__relay_model_instance") as? Map<String, Any?>)?.let { FixturesClientEdgeQuery_LocalProfile_ResolverData.fromMap(it) }, args)
        }
    }
}
