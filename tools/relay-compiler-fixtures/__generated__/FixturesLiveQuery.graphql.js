/**
 * @generated SignedSource<<350d1c352ab2277d763e2398296e76a2>>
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
        "name": "name",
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
    "name": "FixturesLiveQuery",
    "selections": (v0/*:: as any*/),
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [],
    "kind": "Operation",
    "name": "FixturesLiveQuery",
    "selections": (v0/*:: as any*/)
  },
  "params": {
    "cacheID": "39bd11581557076edebf394fcd29a320",
    "id": null,
    "metadata": {},
    "name": "FixturesLiveQuery",
    "operationKind": "query",
    "text": "query FixturesLiveQuery @live {\n  viewer {\n    id\n    name\n  }\n}\n"
  }
};
})();

node.hash = "e4be8ddf58de515ce10d16de775093b9";

module.exports = node;
