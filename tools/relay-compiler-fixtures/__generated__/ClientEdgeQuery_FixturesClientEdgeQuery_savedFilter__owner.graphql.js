/**
 * @generated SignedSource<<3af44b837a9a025ef09cd4f57975278c>>
 * @lightSyntaxTransform
 */

/* eslint-disable */

'use strict';

var node = (function(){
var v0 = [
  {
    "defaultValue": null,
    "kind": "LocalArgument",
    "name": "id"
  }
],
v1 = [
  {
    "kind": "Variable",
    "name": "id",
    "variableName": "id"
  }
];
return {
  "fragment": {
    "argumentDefinitions": (v0/*:: as any*/),
    "kind": "Fragment",
    "metadata": null,
    "name": "ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner",
    "selections": [
      {
        "alias": null,
        "args": (v1/*:: as any*/),
        "concreteType": null,
        "kind": "LinkedField",
        "name": "node",
        "plural": false,
        "selections": [
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner"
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
    "argumentDefinitions": (v0/*:: as any*/),
    "kind": "Operation",
    "name": "ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner",
    "selections": [
      {
        "alias": null,
        "args": (v1/*:: as any*/),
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
              }
            ],
            "type": "User",
            "abstractKey": null
          }
        ],
        "storageKey": null
      }
    ]
  },
  "params": {
    "cacheID": "d3491e051931b8878a45aa9fde477e35",
    "id": null,
    "metadata": {},
    "name": "ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner",
    "operationKind": "query",
    "text": "query ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner(\n  $id: ID!\n) {\n  node(id: $id) {\n    __typename\n    ...RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner\n    id\n  }\n}\n\nfragment RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner on User {\n  id\n  name\n}\n"
  }
};
})();

node.hash = "6426d73b7b1656c30bb02493af55ae27";

module.exports = node;
