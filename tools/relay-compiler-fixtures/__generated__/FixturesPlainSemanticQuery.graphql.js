/**
 * @generated SignedSource<<238e9edabc14082e8ae0f0216aaea604>>
 * @lightSyntaxTransform
 */

/* eslint-disable */

'use strict';

var node = (function(){
var v0 = [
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
      }
    ],
    "storageKey": null
  }
];
return {
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": null,
    "name": "FixturesPlainSemanticQuery",
    "selections": (v0/*:: as any*/),
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [],
    "kind": "Operation",
    "name": "FixturesPlainSemanticQuery",
    "selections": (v0/*:: as any*/)
  },
  "params": {
    "cacheID": "3f04792dd51ecbb386bdba9df467113f",
    "id": null,
    "metadata": {},
    "name": "FixturesPlainSemanticQuery",
    "operationKind": "query",
    "text": "query FixturesPlainSemanticQuery {\n  viewer {\n    id\n    nickname\n    labels\n  }\n}\n"
  }
};
})();

node.hash = "1270422485ae56e0f8112e6f1ee44b5e";

module.exports = node;
