/**
 * @generated SignedSource<<a69c64207a786761867d42440abeff87>>
 * @lightSyntaxTransform
 */

/* eslint-disable */

'use strict';

var node = (function(){
var v0 = {
  "alias": null,
  "args": null,
  "kind": "ScalarField",
  "name": "id",
  "storageKey": null
},
v1 = {
  "alias": null,
  "args": null,
  "kind": "ScalarField",
  "name": "nickname",
  "storageKey": null
},
v2 = {
  "alias": null,
  "args": null,
  "kind": "ScalarField",
  "name": "labels",
  "storageKey": null
},
v3 = {
  "alias": null,
  "args": null,
  "kind": "ScalarField",
  "name": "bio",
  "storageKey": null
},
v4 = {
  "alias": null,
  "args": null,
  "kind": "ScalarField",
  "name": "avatarUrl",
  "storageKey": null
},
v5 = {
  "alias": null,
  "args": null,
  "kind": "ScalarField",
  "name": "riskyBio",
  "storageKey": null
};
return {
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
          (v0/*:: as any*/),
          (v1/*:: as any*/),
          (v2/*:: as any*/),
          {
            "kind": "RequiredField",
            "field": (v3/*:: as any*/),
            "action": "LOG"
          },
          {
            "kind": "RequiredField",
            "field": (v4/*:: as any*/),
            "action": "NONE"
          },
          {
            "kind": "RequiredField",
            "field": (v5/*:: as any*/),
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
          (v0/*:: as any*/),
          (v1/*:: as any*/),
          (v2/*:: as any*/),
          (v3/*:: as any*/),
          (v4/*:: as any*/),
          (v5/*:: as any*/),
          {
            "alias": null,
            "args": null,
            "concreteType": "User",
            "kind": "LinkedField",
            "name": "semanticBestFriend",
            "plural": false,
            "selections": [
              (v0/*:: as any*/),
              (v1/*:: as any*/)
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
};
})();

node.hash = "5f4b93216c031d477698fe9c9a81c2eb";

module.exports = node;
