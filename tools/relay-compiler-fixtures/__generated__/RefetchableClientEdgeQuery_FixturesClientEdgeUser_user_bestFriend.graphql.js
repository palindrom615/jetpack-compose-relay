/**
 * @generated SignedSource<<c04052ba681d733c288b2ed0003afb36>>
 * @lightSyntaxTransform
 */

/* eslint-disable */

'use strict';

var node = {
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": {
    "refetch": {
      "connection": null,
      "fragmentPathInResult": [
        "node"
      ],
      "operation": require('./ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend.graphql'),
      "identifierInfo": {
        "identifierField": "id",
        "identifierQueryVariableName": "id"
      }
    }
  },
  "name": "RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend",
  "selections": [
    {
      "args": null,
      "kind": "FragmentSpread",
      "name": "FixturesClientEdgeFriend_user"
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "id",
      "storageKey": null
    }
  ],
  "type": "User",
  "abstractKey": null
};

node.hash = "53e654c55e690e166dfb319b89113fb6";

module.exports = node;
