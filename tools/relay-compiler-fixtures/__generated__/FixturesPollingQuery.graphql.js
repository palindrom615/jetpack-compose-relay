/**
 * @generated SignedSource<<57f9bf9f60c1acd50d57dde1d7e43b22>>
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
    "name": "FixturesPollingQuery",
    "selections": (v0/*:: as any*/),
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [],
    "kind": "Operation",
    "name": "FixturesPollingQuery",
    "selections": (v0/*:: as any*/)
  },
  "params": {
    "cacheID": "8f353d8b75288581b3f816f4c0f0eb4f",
    "id": null,
    "metadata": {
      "live": {
        "polling_interval": 5000
      }
    },
    "name": "FixturesPollingQuery",
    "operationKind": "query",
    "text": "query FixturesPollingQuery @client_polling(interval: 5000) {\n  viewer {\n    id\n    name\n  }\n}\n"
  }
};
})();

node.hash = "157ca3be337f73c113d4e6e68f124f94";

module.exports = node;
