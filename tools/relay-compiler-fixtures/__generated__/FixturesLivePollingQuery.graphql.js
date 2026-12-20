/**
 * @generated SignedSource<<04912c119238ec101e31768f0a339564>>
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
    "name": "FixturesLivePollingQuery",
    "selections": (v0/*:: as any*/),
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [],
    "kind": "Operation",
    "name": "FixturesLivePollingQuery",
    "selections": (v0/*:: as any*/)
  },
  "params": {
    "cacheID": "441474468c1e5382e01986c60f6b1589",
    "id": null,
    "metadata": {
      "live": {
        "polling_interval": 2000
      }
    },
    "name": "FixturesLivePollingQuery",
    "operationKind": "query",
    "text": "query FixturesLivePollingQuery @live @client_polling(interval: 2000) {\n  viewer {\n    id\n    name\n  }\n}\n"
  }
};
})();

node.hash = "9fbb7d7407330ba47fe1988725d66ff9";

module.exports = node;
