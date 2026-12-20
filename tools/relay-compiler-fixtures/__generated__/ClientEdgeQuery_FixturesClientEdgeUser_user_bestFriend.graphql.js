/**
 * @generated SignedSource<<598b697b85d531dc266abdd58173676d>>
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
    "name": "ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend",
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
            "name": "RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend"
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
    "name": "ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend",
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
    "cacheID": "2f884c4d9041323a8c5cab92b597e35c",
    "id": null,
    "metadata": {},
    "name": "ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend",
    "operationKind": "query",
    "text": "query ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend(\n  $id: ID!\n) {\n  node(id: $id) {\n    __typename\n    ...RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend\n    id\n  }\n}\n\nfragment FixturesClientEdgeFriend_user on User {\n  id\n  name\n}\n\nfragment RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend on User {\n  ...FixturesClientEdgeFriend_user\n  id\n}\n"
  }
};
})();

node.hash = "53e654c55e690e166dfb319b89113fb6";

module.exports = node;
