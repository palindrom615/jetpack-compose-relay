/**
 * @generated SignedSource<<8ec488a1dd5fecdb2bf0de64dee2ed1d>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayResult
import io.github.palindrom615.relay.runtime.query.RelayVariables


public data class FixturesQuery_Variables(
    public val searchText: String,
    public val showBio: Boolean,
    public val userId: String,
) : RelayVariables<FixturesQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = buildMap {
        put("searchText", searchText)
        put("showBio", showBio)
        put("userId", userId)
    }
}

public data class FixturesQuery_Data(
    public val featuredPosts: List<FixturesQuery_Data_FeaturedPostsItem>,
    public val node: FixturesQuery_Data_Node?,
    public val post: FixturesQuery_Data_Post?,
    public val search: List<FixturesQuery_Data_SearchItem?>?,
    public val viewer: FixturesQuery_Data_Viewer?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesQuery_Data_parse(raw: Map<String, Any?>): FixturesQuery_Data = FixturesQuery_Data(
    featuredPosts = ((raw["featuredPosts"] as? List<*>)?.map { item0 -> ((item0 as? Map<String, Any?>)?.let { FixturesQuery_Data_FeaturedPostsItem_parse(it) }) ?: error("Relay field 'featuredPosts' was null") }) ?: error("Relay field 'featuredPosts' was null"),
    node = (raw["node"] as? Map<String, Any?>)?.let { FixturesQuery_Data_Node_parse(it) },
    post = (raw["post"] as? Map<String, Any?>)?.let { FixturesQuery_Data_Post_parse(it) },
    search = (raw["search"] as? List<*>)?.map { item0 -> (item0 as? Map<String, Any?>)?.let { FixturesQuery_Data_SearchItem_parse(it) } },
    viewer = (raw["viewer"] as? Map<String, Any?>)?.let { FixturesQuery_Data_Viewer_parse(it) },
)

public data class FixturesQuery_Data_FeaturedPostsItem(
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesFeatured_posts_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesQuery_Data_FeaturedPostsItem_parse(raw: Map<String, Any?>): FixturesQuery_Data_FeaturedPostsItem = FixturesQuery_Data_FeaturedPostsItem(
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesFeatured_posts selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesFeatured_posts selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)

public data class FixturesQuery_Data_Node(
    public val author: RelayResult<FixturesQuery_Data_Node_Author?>? = null,
    public val bio: String? = null,
    public val id: String,
    public val name: String? = null,
    public val title: String? = null,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesQuery_Data_Node_parse(raw: Map<String, Any?>): FixturesQuery_Data_Node = FixturesQuery_Data_Node(
    author = if (raw.containsKey("author")) (raw["author"] as? RelayResult<*>)?.let { result -> when (result) { is RelayResult.Ok -> RelayResult.Ok((result.value as? Map<String, Any?>)?.let { FixturesQuery_Data_Node_Author_parse(it) }); is RelayResult.Err -> result } } ?: runCatching { RelayResult.Ok((raw["author"] as? Map<String, Any?>)?.let { FixturesQuery_Data_Node_Author_parse(it) }) }.getOrElse { RelayResult.Err(listOf(it)) } else null,
    bio = raw["bio"] as? String,
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = raw["name"] as? String,
    title = raw["title"] as? String,
)

public data class FixturesQuery_Data_Node_Author(
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesQuery_Data_Node_Author_parse(raw: Map<String, Any?>): FixturesQuery_Data_Node_Author = FixturesQuery_Data_Node_Author(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public data class FixturesQuery_Data_Post(
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesPostCard_post_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesQuery_Data_Post_parse(raw: Map<String, Any?>): FixturesQuery_Data_Post = FixturesQuery_Data_Post(
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesPostCard_post selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesPostCard_post selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)

public sealed interface FixturesQuery_Data_SearchItem {
    public val __typename: String
}

public data class FixturesQuery_Data_SearchItem_AsComment(
    public override val __typename: String = "Comment",
    public val body: String,
    public val id: String,
) : FixturesQuery_Data_SearchItem

@Suppress("UNCHECKED_CAST")
public fun FixturesQuery_Data_SearchItem_AsComment_parse(raw: Map<String, Any?>): FixturesQuery_Data_SearchItem_AsComment = FixturesQuery_Data_SearchItem_AsComment(
    __typename = (raw["__typename"] as? String) ?: "Comment",
    body = (raw["body"] as? String) ?: error("Relay field 'body' was null"),
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
)

public data class FixturesQuery_Data_SearchItem_AsPost(
    public override val __typename: String = "Post",
    public val id: String,
    public val title: String,
) : FixturesQuery_Data_SearchItem

@Suppress("UNCHECKED_CAST")
public fun FixturesQuery_Data_SearchItem_AsPost_parse(raw: Map<String, Any?>): FixturesQuery_Data_SearchItem_AsPost = FixturesQuery_Data_SearchItem_AsPost(
    __typename = (raw["__typename"] as? String) ?: "Post",
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    title = (raw["title"] as? String) ?: error("Relay field 'title' was null"),
)

public data class FixturesQuery_Data_SearchItem_AsUser(
    public override val __typename: String = "User",
    public val id: String,
    public val name: String,
) : FixturesQuery_Data_SearchItem

@Suppress("UNCHECKED_CAST")
public fun FixturesQuery_Data_SearchItem_AsUser_parse(raw: Map<String, Any?>): FixturesQuery_Data_SearchItem_AsUser = FixturesQuery_Data_SearchItem_AsUser(
    __typename = (raw["__typename"] as? String) ?: "User",
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public data class FixturesQuery_Data_SearchItem_Unknown(
    public override val __typename: String,
) : FixturesQuery_Data_SearchItem

@Suppress("UNCHECKED_CAST")
public fun FixturesQuery_Data_SearchItem_Unknown_parse(raw: Map<String, Any?>): FixturesQuery_Data_SearchItem_Unknown = FixturesQuery_Data_SearchItem_Unknown(
    __typename = (raw["__typename"] as? String) ?: error("Relay field '__typename' was null"),
)

@Suppress("UNCHECKED_CAST")
public fun FixturesQuery_Data_SearchItem_parse(raw: Map<String, Any?>): FixturesQuery_Data_SearchItem = when {
    raw["__typename"] == "Comment" || (raw["__typename"] == null && (raw.containsKey("body"))) -> FixturesQuery_Data_SearchItem_AsComment_parse(raw)
    raw["__typename"] == "Post" || (raw["__typename"] == null && (raw.containsKey("title"))) -> FixturesQuery_Data_SearchItem_AsPost_parse(raw)
    raw["__typename"] == "User" || (raw["__typename"] == null && (raw.containsKey("name"))) -> FixturesQuery_Data_SearchItem_AsUser_parse(raw)
    else -> FixturesQuery_Data_SearchItem_Unknown_parse(raw)
}

public data class FixturesQuery_Data_Viewer(
    public val id: String,
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesUserCard_user_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesQuery_Data_Viewer_parse(raw: Map<String, Any?>): FixturesQuery_Data_Viewer = FixturesQuery_Data_Viewer(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesUserCard_user selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesUserCard_user selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)


public object FixturesQuery : RelayQuery<FixturesQuery_Data> {
    public const val hash: String = "95e7f99fe41d92e046c621c0dc1bcf13"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "searchText"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "showBio"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "userId"
      }
    ],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesQuery",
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
            "args": [
              {
                "kind": "Literal",
                "name": "avatarSize",
                "value": 128
              },
              {
                "kind": "Variable",
                "name": "showBio",
                "variableName": "showBio"
              }
            ],
            "kind": "FragmentSpread",
            "name": "FixturesUserCard_user"
          }
        ],
        "storageKey": null
      },
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "id",
            "variableName": "userId"
          }
        ],
        "concreteType": null,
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
            "kind": "InlineFragment",
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "name",
                "storageKey": null
              },
              {
                "condition": "showBio",
                "kind": "Condition",
                "passingValue": false,
                "selections": [
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "bio",
                    "storageKey": null
                  }
                ]
              }
            ],
            "type": "User",
            "abstractKey": null
          },
          {
            "kind": "InlineFragment",
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "title",
                "storageKey": null
              },
              {
                "kind": "CatchField",
                "field": {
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
                },
                "to": "RESULT"
              }
            ],
            "type": "Post",
            "abstractKey": null
          },
          {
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
            "type": "Actor",
            "abstractKey": "__isActor",
            "possibleTypes": [
              "User"
            ]
          }
        ],
        "storageKey": null
      },
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "text",
            "variableName": "searchText"
          }
        ],
        "concreteType": null,
        "kind": "LinkedField",
        "name": "search",
        "plural": true,
        "selections": [
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "__typename",
            "storageKey": null
          },
          {
            "kind": "InlineFragment",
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
          },
          {
            "kind": "InlineFragment",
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
              }
            ],
            "type": "Post",
            "abstractKey": null
          },
          {
            "kind": "InlineFragment",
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
                "name": "body",
                "storageKey": null
              }
            ],
            "type": "Comment",
            "abstractKey": null
          }
        ],
        "storageKey": null
      },
      {
        "alias": null,
        "args": null,
        "concreteType": "Post",
        "kind": "LinkedField",
        "name": "featuredPosts",
        "plural": true,
        "selections": [
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "FixturesFeatured_posts"
          }
        ],
        "storageKey": null
      },
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "id",
            "variableName": "userId"
          }
        ],
        "concreteType": "Post",
        "kind": "LinkedField",
        "name": "post",
        "plural": false,
        "selections": [
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "FixturesPostCard_post"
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
    "argumentDefinitions": [
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "userId"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "showBio"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "searchText"
      }
    ],
    "kind": "Operation",
    "name": "FixturesQuery",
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
            "condition": "showBio",
            "kind": "Condition",
            "passingValue": true,
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "bio",
                "storageKey": null
              }
            ]
          },
          {
            "alias": null,
            "args": [
              {
                "kind": "Literal",
                "name": "size",
                "value": 128
              }
            ],
            "kind": "ScalarField",
            "name": "avatarUrl",
            "storageKey": "avatarUrl(size:128)"
          }
        ],
        "storageKey": null
      },
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "id",
            "variableName": "userId"
          }
        ],
        "concreteType": null,
        "kind": "LinkedField",
        "name": "node",
        "plural": false,
        "selections": [
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "__typename",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "id",
            "storageKey": null
          },
          {
            "kind": "InlineFragment",
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "name",
                "storageKey": null
              },
              {
                "condition": "showBio",
                "kind": "Condition",
                "passingValue": false,
                "selections": [
                  {
                    "alias": null,
                    "args": null,
                    "kind": "ScalarField",
                    "name": "bio",
                    "storageKey": null
                  }
                ]
              }
            ],
            "type": "User",
            "abstractKey": null
          },
          {
            "kind": "InlineFragment",
            "selections": [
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
            "type": "Post",
            "abstractKey": null
          },
          {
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
            "type": "Actor",
            "abstractKey": "__isActor",
            "possibleTypes": [
              "User"
            ]
          }
        ],
        "storageKey": null
      },
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "text",
            "variableName": "searchText"
          }
        ],
        "concreteType": null,
        "kind": "LinkedField",
        "name": "search",
        "plural": true,
        "selections": [
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "__typename",
            "storageKey": null
          },
          {
            "kind": "InlineFragment",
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
          },
          {
            "kind": "InlineFragment",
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
              }
            ],
            "type": "Post",
            "abstractKey": null
          },
          {
            "kind": "InlineFragment",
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
                "name": "body",
                "storageKey": null
              }
            ],
            "type": "Comment",
            "abstractKey": null
          },
          {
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
            "type": "Node",
            "abstractKey": "__isNode",
            "possibleTypes": [
              "Comment",
              "Post",
              "User"
            ]
          }
        ],
        "storageKey": null
      },
      {
        "alias": null,
        "args": null,
        "concreteType": "Post",
        "kind": "LinkedField",
        "name": "featuredPosts",
        "plural": true,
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
          }
        ],
        "storageKey": null
      },
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "id",
            "variableName": "userId"
          }
        ],
        "concreteType": "Post",
        "kind": "LinkedField",
        "name": "post",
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
    "cacheID": "0ed553e6e877f75f41fdfb820d2e9e9d",
    "id": null,
    "metadata": {},
    "name": "FixturesQuery",
    "operationKind": "query",
    "text": "query FixturesQuery(\n  ${'$'}userId: ID!\n  ${'$'}showBio: Boolean!\n  ${'$'}searchText: String!\n) {\n  viewer {\n    id\n    ...FixturesUserCard_user_1rJd1i\n  }\n  node(id: ${'$'}userId) {\n    __typename\n    id\n    ... on User {\n      name\n      bio @skip(if: ${'$'}showBio)\n    }\n    ... on Post {\n      title\n      author {\n        id\n        name\n      }\n    }\n    ... on Actor {\n      __isActor: __typename\n      name\n    }\n  }\n  search(text: ${'$'}searchText) {\n    __typename\n    ... on User {\n      id\n      name\n    }\n    ... on Post {\n      id\n      title\n    }\n    ... on Comment {\n      id\n      body\n    }\n    ... on Node {\n      __isNode: __typename\n      id\n    }\n  }\n  featuredPosts {\n    ...FixturesFeatured_posts\n    id\n  }\n  post(id: ${'$'}userId) {\n    ...FixturesPostCard_post\n    id\n  }\n}\n\nfragment FixturesFeatured_posts on Post {\n  id\n  title\n}\n\nfragment FixturesPostCard_post on Post {\n  id\n  title\n  status\n  createdAt\n  tags\n  author {\n    id\n    name\n  }\n}\n\nfragment FixturesUserCard_user_1rJd1i on User {\n  id\n  name\n  bio @include(if: ${'$'}showBio)\n  avatarUrl(size: 128)\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesQuery_Data = FixturesQuery_Data_parse(raw)
}
