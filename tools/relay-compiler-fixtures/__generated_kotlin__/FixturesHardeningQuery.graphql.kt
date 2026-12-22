/**
 * @generated SignedSource<<ca81bd7834e7ee4cf9a2ebec1cff45ae>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables


public data class FixturesHardeningQuery_Variables(
    public val count: Int? = null,
    public val filter: HardeningFilter? = null,
    public val ids: List<String>? = null,
    public val maybeStatus: PostStatus? = null,
    public val requiredTerm: String,
    public val status: PostStatus? = null,
    public val term: String? = null,
) : RelayVariables<FixturesHardeningQuery> {
    public override fun toVariablesMap(): Map<String, Any?> = buildMap {
        (count)?.let { put("count", it) }
        (filter?.toVariablesMap())?.let { put("filter", it) }
        (ids?.map { item0 -> item0 })?.let { put("ids", it) }
        (maybeStatus?.takeUnless { it == PostStatus.UNKNOWN__ }?.let { PostStatus.wireNameOf(it) })?.let { put("maybeStatus", it) }
        put("requiredTerm", requiredTerm)
        (status?.takeUnless { it == PostStatus.UNKNOWN__ }?.let { PostStatus.wireNameOf(it) })?.let { put("status", it) }
        (term)?.let { put("term", it) }
    }
}

public data class FixturesHardeningQuery_Data(
    public val hardening: FixturesHardeningQuery_Data_Hardening?,
    public val literal: FixturesHardeningQuery_Data_Literal?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesHardeningQuery_Data_parse(raw: Map<String, Any?>): FixturesHardeningQuery_Data = FixturesHardeningQuery_Data(
    hardening = (raw["hardening"] as? Map<String, Any?>)?.let { FixturesHardeningQuery_Data_Hardening_parse(it) },
    literal = (raw["literal"] as? Map<String, Any?>)?.let { FixturesHardeningQuery_Data_Literal_parse(it) },
)

public data class FixturesHardeningQuery_Data_Hardening(
    public val echo: String?,
    public override val __id: DataID,
    public override val __fragments: Map<String, Map<String, Any?>>,
) : FixturesHardening_hardening_Key

@Suppress("UNCHECKED_CAST")
public fun FixturesHardeningQuery_Data_Hardening_parse(raw: Map<String, Any?>): FixturesHardeningQuery_Data_Hardening = FixturesHardeningQuery_Data_Hardening(
    echo = raw["echo"] as? String,
    __id = (raw["__id"] as? String) ?: error("Relay fragment spread(s) FixturesHardening_hardening selected but __id is missing in parseData input; pass a reader snapshot (useFragment/useLazyLoadQuery data), not a raw GraphQL response"),
    __fragments = (raw["__fragments"] as? Map<String, Map<String, Any?>>) ?: error("Relay fragment spread(s) FixturesHardening_hardening selected but __fragments is missing in parseData input; pass a reader snapshot, not a raw GraphQL response"),
)

public data class FixturesHardeningQuery_Data_Literal(
    public val id: String,
    public val `object`: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesHardeningQuery_Data_Literal_parse(raw: Map<String, Any?>): FixturesHardeningQuery_Data_Literal = FixturesHardeningQuery_Data_Literal(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    `object` = (raw["object"] as? String) ?: error("Relay field 'object' was null"),
)


public object FixturesHardeningQuery : RelayQuery<FixturesHardeningQuery_Data> {
    public const val hash: String = "b66b96173628cc240543b659fa26f50f"
    public val nodeJson: String = """{
  "fragment": {
    "argumentDefinitions": [
      {
        "defaultValue": 7,
        "kind": "LocalArgument",
        "name": "count"
      },
      {
        "defaultValue": {
          "nested": {
            "limit": 5,
            "search": "s",
            "status": "DRAFT"
          },
          "object": "a${'$'}b\\\"c",
          "status": "PUBLISHED",
          "tags": [
            "x${'$'}y",
            "q\\\"z"
          ],
          "when": 3
        },
        "kind": "LocalArgument",
        "name": "filter"
      },
      {
        "defaultValue": [
          "a",
          "b"
        ],
        "kind": "LocalArgument",
        "name": "ids"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "maybeStatus"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "requiredTerm"
      },
      {
        "defaultValue": "ARCHIVED",
        "kind": "LocalArgument",
        "name": "status"
      },
      {
        "defaultValue": "cost ${'$'}5 \\\"quoted\\\" \\\\ path",
        "kind": "LocalArgument",
        "name": "term"
      }
    ],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesHardeningQuery",
    "selections": [
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "filter",
            "variableName": "filter"
          },
          {
            "kind": "Variable",
            "name": "ids",
            "variableName": "ids"
          },
          {
            "kind": "Variable",
            "name": "term",
            "variableName": "term"
          }
        ],
        "concreteType": "Hardening",
        "kind": "LinkedField",
        "name": "hardening",
        "plural": false,
        "selections": [
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "FixturesHardening_hardening"
          },
          {
            "alias": null,
            "args": [
              {
                "kind": "Variable",
                "name": "count",
                "variableName": "count"
              },
              {
                "kind": "Variable",
                "name": "maybeStatus",
                "variableName": "maybeStatus"
              },
              {
                "kind": "Variable",
                "name": "status",
                "variableName": "status"
              },
              {
                "kind": "Variable",
                "name": "term",
                "variableName": "requiredTerm"
              }
            ],
            "kind": "ScalarField",
            "name": "echo",
            "storageKey": null
          }
        ],
        "storageKey": null
      },
      {
        "alias": "literal",
        "args": [
          {
            "kind": "Literal",
            "name": "filter",
            "value": {
              "object": "lit${'$'}eral",
              "tags": []
            }
          },
          {
            "kind": "Literal",
            "name": "ids",
            "value": [
              "x"
            ]
          },
          {
            "kind": "Literal",
            "name": "term",
            "value": "a\\\"b${'$'}c"
          }
        ],
        "concreteType": "Hardening",
        "kind": "LinkedField",
        "name": "hardening",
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
            "name": "object",
            "storageKey": null
          }
        ],
        "storageKey": "hardening(filter:{\\\"object\\\":\\\"lit${'$'}eral\\\",\\\"tags\\\":[]},ids:[\\\"x\\\"],term:\\\"a\\\"b${'$'}c\\\")"
      }
    ],
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [
      {
        "defaultValue": {
          "nested": {
            "limit": 5,
            "search": "s",
            "status": "DRAFT"
          },
          "object": "a${'$'}b\\\"c",
          "status": "PUBLISHED",
          "tags": [
            "x${'$'}y",
            "q\\\"z"
          ],
          "when": 3
        },
        "kind": "LocalArgument",
        "name": "filter"
      },
      {
        "defaultValue": [
          "a",
          "b"
        ],
        "kind": "LocalArgument",
        "name": "ids"
      },
      {
        "defaultValue": "ARCHIVED",
        "kind": "LocalArgument",
        "name": "status"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "maybeStatus"
      },
      {
        "defaultValue": "cost ${'$'}5 \\\"quoted\\\" \\\\ path",
        "kind": "LocalArgument",
        "name": "term"
      },
      {
        "defaultValue": 7,
        "kind": "LocalArgument",
        "name": "count"
      },
      {
        "defaultValue": null,
        "kind": "LocalArgument",
        "name": "requiredTerm"
      }
    ],
    "kind": "Operation",
    "name": "FixturesHardeningQuery",
    "selections": [
      {
        "alias": null,
        "args": [
          {
            "kind": "Variable",
            "name": "filter",
            "variableName": "filter"
          },
          {
            "kind": "Variable",
            "name": "ids",
            "variableName": "ids"
          },
          {
            "kind": "Variable",
            "name": "term",
            "variableName": "term"
          }
        ],
        "concreteType": "Hardening",
        "kind": "LinkedField",
        "name": "hardening",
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
            "name": "object",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "when",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "data",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "val",
            "storageKey": null
          },
          {
            "alias": "class",
            "args": null,
            "kind": "ScalarField",
            "name": "object",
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
            "name": "requiredStatus",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "keywordStatus",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "homepage",
            "storageKey": null,
            "concreteType": "URL"
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "mirror",
            "storageKey": null,
            "concreteType": "URL"
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "scores",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "maybeScores",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "statuses",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "maybeStatuses",
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "concreteType": "Hardening",
            "kind": "LinkedField",
            "name": "child",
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
                "name": "object",
                "storageKey": null
              }
            ],
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "concreteType": "Hardening",
            "kind": "LinkedField",
            "name": "maybeChild",
            "plural": false,
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "id",
                "storageKey": null
              }
            ],
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "concreteType": "Hardening",
            "kind": "LinkedField",
            "name": "children",
            "plural": true,
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "id",
                "storageKey": null
              }
            ],
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "concreteType": "Hardening",
            "kind": "LinkedField",
            "name": "maybeChildren",
            "plural": true,
            "selections": [
              {
                "alias": null,
                "args": null,
                "kind": "ScalarField",
                "name": "id",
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
                "name": "count",
                "variableName": "count"
              },
              {
                "kind": "Variable",
                "name": "maybeStatus",
                "variableName": "maybeStatus"
              },
              {
                "kind": "Variable",
                "name": "status",
                "variableName": "status"
              },
              {
                "kind": "Variable",
                "name": "term",
                "variableName": "requiredTerm"
              }
            ],
            "kind": "ScalarField",
            "name": "echo",
            "storageKey": null
          }
        ],
        "storageKey": null
      },
      {
        "alias": "literal",
        "args": [
          {
            "kind": "Literal",
            "name": "filter",
            "value": {
              "object": "lit${'$'}eral",
              "tags": []
            }
          },
          {
            "kind": "Literal",
            "name": "ids",
            "value": [
              "x"
            ]
          },
          {
            "kind": "Literal",
            "name": "term",
            "value": "a\\\"b${'$'}c"
          }
        ],
        "concreteType": "Hardening",
        "kind": "LinkedField",
        "name": "hardening",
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
            "name": "object",
            "storageKey": null
          }
        ],
        "storageKey": "hardening(filter:{\\\"object\\\":\\\"lit${'$'}eral\\\",\\\"tags\\\":[]},ids:[\\\"x\\\"],term:\\\"a\\\"b${'$'}c\\\")"
      }
    ]
  },
  "params": {
    "cacheID": "9160aeb468250274ee3c8fdf5d55e058",
    "id": null,
    "metadata": {},
    "name": "FixturesHardeningQuery",
    "operationKind": "query",
    "text": "query FixturesHardeningQuery(\n  ${'$'}filter: HardeningFilter = {object: \"a${'$'}b\\\"c\", when: 3, status: PUBLISHED, tags: [\"x${'$'}y\", \"q\\\"z\"], nested: {status: DRAFT, search: \"s\", limit: 5}}\n  ${'$'}ids: [ID!] = [\"a\", \"b\"]\n  ${'$'}status: PostStatus = ARCHIVED\n  ${'$'}maybeStatus: PostStatus\n  ${'$'}term: String = \"cost ${'$'}5 \\\"quoted\\\" \\\\ path\"\n  ${'$'}count: Int = 7\n  ${'$'}requiredTerm: String!\n) {\n  hardening(filter: ${'$'}filter, ids: ${'$'}ids, term: ${'$'}term) {\n    ...FixturesHardening_hardening\n    echo(status: ${'$'}status, maybeStatus: ${'$'}maybeStatus, count: ${'$'}count, term: ${'$'}requiredTerm)\n    id\n  }\n  literal: hardening(filter: {object: \"lit${'$'}eral\", tags: []}, ids: [\"x\"], term: \"a\\\"b${'$'}c\") {\n    id\n    object\n  }\n}\n\nfragment FixturesHardening_hardening on Hardening {\n  id\n  object\n  when\n  data\n  val\n  class: object\n  status\n  requiredStatus\n  keywordStatus\n  homepage\n  mirror\n  scores\n  maybeScores\n  statuses\n  maybeStatuses\n  child {\n    id\n    object\n  }\n  maybeChild {\n    id\n  }\n  children {\n    id\n  }\n  maybeChildren {\n    id\n  }\n}\n"
  }
}"""
    public override val request: ConcreteRequest by lazy { RelayArtifactJson.parseRequest(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesHardeningQuery_Data = FixturesHardeningQuery_Data_parse(raw)
}
