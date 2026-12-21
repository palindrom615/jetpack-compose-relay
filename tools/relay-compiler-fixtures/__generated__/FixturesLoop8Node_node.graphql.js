/**
 * @generated SignedSource<<f1899b2b83018d490e642ed6c3a69c68>>
 * @lightSyntaxTransform
 */

/* eslint-disable */

'use strict';

var node = {
  "argumentDefinitions": [
    {
      "defaultValue": false,
      "kind": "LocalArgument",
      "name": "show"
    }
  ],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesLoop8Node_node",
  "selections": [
    {
      "args": null,
      "kind": "FragmentSpread",
      "name": "FixturesLoop8Child_node"
    },
    {
      "condition": "show",
      "kind": "Condition",
      "passingValue": true,
      "selections": [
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
      ]
    },
    {
      "kind": "InlineFragment",
      "selections": [
        {
          "alias": null,
          "args": null,
          "kind": "ScalarField",
          "name": "title",
          "storageKey": null
        }
      ],
      "type": "Post",
      "abstractKey": null
    }
  ],
  "type": "Node",
  "abstractKey": "__isNode"
};

node.hash = "dfe75e82c0c463c3015553ff23dcb5c3";

module.exports = node;
