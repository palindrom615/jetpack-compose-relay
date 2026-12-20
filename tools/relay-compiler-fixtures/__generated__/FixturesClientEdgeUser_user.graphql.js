/**
 * @generated SignedSource<<97fdbb69cf257a442ac287c6f5ab2e19>>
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
  "name": "name",
  "storageKey": null
},
v2 = {
  "args": null,
  "kind": "FragmentSpread",
  "name": "LocalProfile____relay_model_instance"
};
return {
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": {
    "hasClientEdges": true
  },
  "name": "FixturesClientEdgeUser_user",
  "selections": [
    (v0/*:: as any*/),
    (v1/*:: as any*/),
    {
      "kind": "ClientEdgeToServerObject",
      "operation": require('./ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend.graphql'),
      "backingField": {
        "alias": null,
        "args": null,
        "fragment": {
          "args": null,
          "kind": "FragmentSpread",
          "name": "FixturesUserBestFriend_user"
        },
        "kind": "RelayResolver",
        "name": "bestFriend",
        "resolverModule": require('../src/FixturesClientEdges').bestFriend,
        "path": "bestFriend"
      },
      "linkedField": {
        "alias": null,
        "args": null,
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "bestFriend",
        "plural": false,
        "selections": [
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "FixturesClientEdgeFriend_user"
          }
        ],
        "storageKey": null
      }
    },
    {
      "kind": "ClientEdgeToClientObject",
      "concreteType": "LocalProfile",
      "modelResolvers": null,
      "serverObjectOperations": null,
      "backingField": {
        "alias": null,
        "args": null,
        "fragment": {
          "args": null,
          "kind": "FragmentSpread",
          "name": "FixturesUserProfile_user"
        },
        "kind": "RelayResolver",
        "name": "profile",
        "resolverModule": require('../src/FixturesClientEdges').profile,
        "path": "profile",
        "normalizationInfo": {
          "kind": "WeakModel",
          "concreteType": "LocalProfile",
          "plural": false
        }
      },
      "linkedField": {
        "alias": null,
        "args": null,
        "concreteType": "LocalProfile",
        "kind": "LinkedField",
        "name": "profile",
        "plural": false,
        "selections": [
          {
            "alias": null,
            "args": null,
            "fragment": (v2/*:: as any*/),
            "kind": "RelayResolver",
            "name": "displayName",
            "resolverModule": require('relay-runtime/experimental').resolverDataInjector(require('./LocalProfile____relay_model_instance.graphql'), require('../src/FixturesClientEdges').displayName, '__relay_model_instance', true),
            "path": "profile.displayName"
          },
          {
            "alias": null,
            "args": null,
            "fragment": (v2/*:: as any*/),
            "kind": "RelayResolver",
            "name": "score",
            "resolverModule": require('relay-runtime/experimental').resolverDataInjector(require('./LocalProfile____relay_model_instance.graphql'), require('../src/FixturesClientEdges').score, '__relay_model_instance', true),
            "path": "profile.score"
          },
          {
            "kind": "ClientEdgeToServerObject",
            "operation": require('./ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend.graphql'),
            "backingField": {
              "alias": null,
              "args": null,
              "fragment": (v2/*:: as any*/),
              "kind": "RelayResolver",
              "name": "friend",
              "resolverModule": require('relay-runtime/experimental').resolverDataInjector(require('./LocalProfile____relay_model_instance.graphql'), require('../src/FixturesClientEdges').friend, '__relay_model_instance', true),
              "path": "profile.friend"
            },
            "linkedField": {
              "alias": null,
              "args": null,
              "concreteType": "User",
              "kind": "LinkedField",
              "name": "friend",
              "plural": false,
              "selections": [
                (v0/*:: as any*/),
                (v1/*:: as any*/)
              ],
              "storageKey": null
            }
          }
        ],
        "storageKey": null
      }
    }
  ],
  "type": "User",
  "abstractKey": null
};
})();

node.hash = "53e654c55e690e166dfb319b89113fb6";

module.exports = node;
