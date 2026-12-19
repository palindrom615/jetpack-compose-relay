/**
 * @generated SignedSource<<75daad24678d93f3d790594fe6248087>>
 * @lightSyntaxTransform
 */

/* eslint-disable */

'use strict';

var node = (function(){
var v0 = {
  "defaultValue": 7,
  "kind": "LocalArgument",
  "name": "count"
},
v1 = {
  "defaultValue": {
    "nested": {
      "limit": 5,
      "search": "s",
      "status": "DRAFT"
    },
    "object": "a$b\"c",
    "status": "PUBLISHED",
    "tags": [
      "x$y",
      "q\"z"
    ],
    "when": 3
  },
  "kind": "LocalArgument",
  "name": "filter"
},
v2 = {
  "defaultValue": [
    "a",
    "b"
  ],
  "kind": "LocalArgument",
  "name": "ids"
},
v3 = {
  "defaultValue": null,
  "kind": "LocalArgument",
  "name": "maybeStatus"
},
v4 = {
  "defaultValue": null,
  "kind": "LocalArgument",
  "name": "requiredTerm"
},
v5 = {
  "defaultValue": "ARCHIVED",
  "kind": "LocalArgument",
  "name": "status"
},
v6 = {
  "defaultValue": "cost $5 \"quoted\" \\ path",
  "kind": "LocalArgument",
  "name": "term"
},
v7 = [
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
v8 = {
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
},
v9 = {
  "alias": null,
  "args": null,
  "kind": "ScalarField",
  "name": "id",
  "storageKey": null
},
v10 = {
  "alias": null,
  "args": null,
  "kind": "ScalarField",
  "name": "object",
  "storageKey": null
},
v11 = [
  (v9/*:: as any*/),
  (v10/*:: as any*/)
],
v12 = {
  "alias": "literal",
  "args": [
    {
      "kind": "Literal",
      "name": "filter",
      "value": {
        "object": "lit$eral",
        "tags": ([]/*:: as any*/)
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
      "value": "a\"b$c"
    }
  ],
  "concreteType": "Hardening",
  "kind": "LinkedField",
  "name": "hardening",
  "plural": false,
  "selections": (v11/*:: as any*/),
  "storageKey": "hardening(filter:{\"object\":\"lit$eral\",\"tags\":[]},ids:[\"x\"],term:\"a\"b$c\")"
},
v13 = [
  (v9/*:: as any*/)
];
return {
  "fragment": {
    "argumentDefinitions": [
      (v0/*:: as any*/),
      (v1/*:: as any*/),
      (v2/*:: as any*/),
      (v3/*:: as any*/),
      (v4/*:: as any*/),
      (v5/*:: as any*/),
      (v6/*:: as any*/)
    ],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesHardeningQuery",
    "selections": [
      {
        "alias": null,
        "args": (v7/*:: as any*/),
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
          (v8/*:: as any*/)
        ],
        "storageKey": null
      },
      (v12/*:: as any*/)
    ],
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [
      (v1/*:: as any*/),
      (v2/*:: as any*/),
      (v5/*:: as any*/),
      (v3/*:: as any*/),
      (v6/*:: as any*/),
      (v0/*:: as any*/),
      (v4/*:: as any*/)
    ],
    "kind": "Operation",
    "name": "FixturesHardeningQuery",
    "selections": [
      {
        "alias": null,
        "args": (v7/*:: as any*/),
        "concreteType": "Hardening",
        "kind": "LinkedField",
        "name": "hardening",
        "plural": false,
        "selections": [
          (v9/*:: as any*/),
          (v10/*:: as any*/),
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
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "kind": "ScalarField",
            "name": "mirror",
            "storageKey": null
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
            "selections": (v11/*:: as any*/),
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "concreteType": "Hardening",
            "kind": "LinkedField",
            "name": "maybeChild",
            "plural": false,
            "selections": (v13/*:: as any*/),
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "concreteType": "Hardening",
            "kind": "LinkedField",
            "name": "children",
            "plural": true,
            "selections": (v13/*:: as any*/),
            "storageKey": null
          },
          {
            "alias": null,
            "args": null,
            "concreteType": "Hardening",
            "kind": "LinkedField",
            "name": "maybeChildren",
            "plural": true,
            "selections": (v13/*:: as any*/),
            "storageKey": null
          },
          (v8/*:: as any*/)
        ],
        "storageKey": null
      },
      (v12/*:: as any*/)
    ]
  },
  "params": {
    "cacheID": "9160aeb468250274ee3c8fdf5d55e058",
    "id": null,
    "metadata": {},
    "name": "FixturesHardeningQuery",
    "operationKind": "query",
    "text": "query FixturesHardeningQuery(\n  $filter: HardeningFilter = {object: \"a$b\\\"c\", when: 3, status: PUBLISHED, tags: [\"x$y\", \"q\\\"z\"], nested: {status: DRAFT, search: \"s\", limit: 5}}\n  $ids: [ID!] = [\"a\", \"b\"]\n  $status: PostStatus = ARCHIVED\n  $maybeStatus: PostStatus\n  $term: String = \"cost $5 \\\"quoted\\\" \\\\ path\"\n  $count: Int = 7\n  $requiredTerm: String!\n) {\n  hardening(filter: $filter, ids: $ids, term: $term) {\n    ...FixturesHardening_hardening\n    echo(status: $status, maybeStatus: $maybeStatus, count: $count, term: $requiredTerm)\n    id\n  }\n  literal: hardening(filter: {object: \"lit$eral\", tags: []}, ids: [\"x\"], term: \"a\\\"b$c\") {\n    id\n    object\n  }\n}\n\nfragment FixturesHardening_hardening on Hardening {\n  id\n  object\n  when\n  data\n  val\n  class: object\n  status\n  requiredStatus\n  keywordStatus\n  homepage\n  mirror\n  scores\n  maybeScores\n  statuses\n  maybeStatuses\n  child {\n    id\n    object\n  }\n  maybeChild {\n    id\n  }\n  children {\n    id\n  }\n  maybeChildren {\n    id\n  }\n}\n"
  }
};
})();

node.hash = "b66b96173628cc240543b659fa26f50f";

module.exports = node;
