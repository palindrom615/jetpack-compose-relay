/**
 * @generated SignedSource<<ecdf74b245aaaac443962cbc75e622a0>>
 * @lightSyntaxTransform
 */

/* eslint-disable */

'use strict';

var node = {
  "argumentDefinitions": [
    {
      "defaultValue": 64,
      "kind": "LocalArgument",
      "name": "avatarSize"
    },
    {
      "defaultValue": false,
      "kind": "LocalArgument",
      "name": "showBio"
    }
  ],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesUserCard_user",
  "selections": [
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "id",
      "storageKey": null
    },
    {
      "kind": "RequiredField",
      "field": {
        "alias": null,
        "args": null,
        "kind": "ScalarField",
        "name": "name",
        "storageKey": null
      },
      "action": "THROW"
    },
    {
      "condition": "showBio",
      "kind": "Condition",
      "passingValue": true,
      "selections": [
        {
          "alias": null,
          "args": null,
          "kind": "ScalarField",
          "name": "bio",
          "storageKey": null
        }
      ]
    },
    {
      "alias": null,
      "args": [
        {
          "kind": "Variable",
          "name": "size",
          "variableName": "avatarSize"
        }
      ],
      "kind": "ScalarField",
      "name": "avatarUrl",
      "storageKey": null
    }
  ],
  "type": "User",
  "abstractKey": null
};

node.hash = "93ad5dddadf133fff721047d97e2fab3";

module.exports = node;
