/**
 * @generated SignedSource<<b3968567bf8fa078dba3fd1cd8bf6b97>>
 * @lightSyntaxTransform
 */

/* eslint-disable */

'use strict';

var node = (function(){
var v0 = {
  "args": null,
  "kind": "FragmentSpread",
  "name": "SavedFilter____relay_model_instance"
},
v1 = {
  "alias": null,
  "args": null,
  "kind": "ScalarField",
  "name": "id",
  "storageKey": null
},
v2 = {
  "alias": null,
  "args": null,
  "kind": "ScalarField",
  "name": "name",
  "storageKey": null
},
v3 = {
  "args": null,
  "kind": "FragmentSpread",
  "name": "LocalProfile____relay_model_instance"
},
v4 = [
  (v1/*:: as any*/)
],
v5 = {
  "kind": "InlineFragment",
  "selections": [
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "__relay_model_instance",
      "storageKey": null
    }
  ],
  "type": "LocalProfile",
  "abstractKey": null
},
v6 = {
  "name": "displayName",
  "args": null,
  "fragment": (v5/*:: as any*/),
  "kind": "RelayResolver",
  "storageKey": null,
  "isOutputType": true
},
v7 = {
  "name": "score",
  "args": null,
  "fragment": (v5/*:: as any*/),
  "kind": "RelayResolver",
  "storageKey": null,
  "isOutputType": true
},
v8 = {
  "kind": "InlineFragment",
  "selections": [
    {
      "name": "__relay_model_instance",
      "args": null,
      "fragment": {
        "kind": "InlineFragment",
        "selections": (v4/*:: as any*/),
        "type": "SavedFilter",
        "abstractKey": null
      },
      "kind": "RelayResolver",
      "storageKey": null,
      "isOutputType": false
    }
  ],
  "type": "SavedFilter",
  "abstractKey": null
};
return {
  "fragment": {
    "argumentDefinitions": [],
    "kind": "Fragment",
    "metadata": {
      "hasClientEdges": true
    },
    "name": "FixturesClientEdgeQuery",
    "selections": [
      {
        "alias": null,
        "args": null,
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "viewer",
        "plural": false,
        "selections": [
          {
            "args": null,
            "kind": "FragmentSpread",
            "name": "FixturesClientEdgeUser_user"
          }
        ],
        "storageKey": null
      },
      {
        "kind": "ClientEdgeToClientObject",
        "concreteType": "SavedFilter",
        "modelResolvers": {
          "SavedFilter": {
            "alias": null,
            "args": null,
            "fragment": {
              "args": null,
              "kind": "FragmentSpread",
              "name": "SavedFilter__id"
            },
            "kind": "RelayResolver",
            "name": "__relay_model_instance",
            "resolverModule": require('relay-runtime/experimental').resolverDataInjector(require('./SavedFilter__id.graphql'), require('../src/FixturesClientEdges').SavedFilter, 'id', true),
            "path": "savedFilter.__relay_model_instance"
          }
        },
        "serverObjectOperations": null,
        "backingField": {
          "alias": null,
          "args": null,
          "fragment": null,
          "kind": "RelayResolver",
          "name": "savedFilter",
          "resolverModule": require('../src/FixturesClientEdges').savedFilter,
          "path": "savedFilter"
        },
        "linkedField": {
          "alias": null,
          "args": null,
          "concreteType": "SavedFilter",
          "kind": "LinkedField",
          "name": "savedFilter",
          "plural": false,
          "selections": [
            {
              "alias": null,
              "args": null,
              "fragment": (v0/*:: as any*/),
              "kind": "RelayResolver",
              "name": "label",
              "resolverModule": require('relay-runtime/experimental').resolverDataInjector(require('./SavedFilter____relay_model_instance.graphql'), require('../src/FixturesClientEdges').label, '__relay_model_instance', true),
              "path": "savedFilter.label"
            },
            {
              "kind": "ClientEdgeToServerObject",
              "operation": require('./ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner.graphql'),
              "backingField": {
                "alias": null,
                "args": null,
                "fragment": (v0/*:: as any*/),
                "kind": "RelayResolver",
                "name": "owner",
                "resolverModule": require('relay-runtime/experimental').resolverDataInjector(require('./SavedFilter____relay_model_instance.graphql'), require('../src/FixturesClientEdges').owner, '__relay_model_instance', true),
                "path": "savedFilter.owner"
              },
              "linkedField": {
                "alias": null,
                "args": null,
                "concreteType": "User",
                "kind": "LinkedField",
                "name": "owner",
                "plural": false,
                "selections": [
                  (v1/*:: as any*/),
                  (v2/*:: as any*/)
                ],
                "storageKey": null
              }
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
          "fragment": null,
          "kind": "RelayResolver",
          "name": "profiles",
          "resolverModule": require('../src/FixturesClientEdges').profiles,
          "path": "profiles",
          "normalizationInfo": {
            "kind": "WeakModel",
            "concreteType": "LocalProfile",
            "plural": true
          }
        },
        "linkedField": {
          "alias": null,
          "args": null,
          "concreteType": "LocalProfile",
          "kind": "LinkedField",
          "name": "profiles",
          "plural": true,
          "selections": [
            {
              "alias": null,
              "args": null,
              "fragment": (v3/*:: as any*/),
              "kind": "RelayResolver",
              "name": "displayName",
              "resolverModule": require('relay-runtime/experimental').resolverDataInjector(require('./LocalProfile____relay_model_instance.graphql'), require('../src/FixturesClientEdges').displayName, '__relay_model_instance', true),
              "path": "profiles.displayName"
            },
            {
              "alias": null,
              "args": null,
              "fragment": (v3/*:: as any*/),
              "kind": "RelayResolver",
              "name": "score",
              "resolverModule": require('relay-runtime/experimental').resolverDataInjector(require('./LocalProfile____relay_model_instance.graphql'), require('../src/FixturesClientEdges').score, '__relay_model_instance', true),
              "path": "profiles.score"
            }
          ],
          "storageKey": null
        }
      }
    ],
    "type": "Query",
    "abstractKey": null
  },
  "kind": "Request",
  "operation": {
    "argumentDefinitions": [],
    "kind": "Operation",
    "name": "FixturesClientEdgeQuery",
    "selections": [
      {
        "alias": null,
        "args": null,
        "concreteType": "User",
        "kind": "LinkedField",
        "name": "viewer",
        "plural": false,
        "selections": [
          (v1/*:: as any*/),
          (v2/*:: as any*/),
          {
            "name": "bestFriend",
            "args": null,
            "fragment": {
              "kind": "InlineFragment",
              "selections": (v4/*:: as any*/),
              "type": "User",
              "abstractKey": null
            },
            "kind": "RelayResolver",
            "storageKey": null,
            "isOutputType": false
          },
          {
            "kind": "ClientEdgeToClientObject",
            "backingField": {
              "name": "profile",
              "args": null,
              "fragment": {
                "kind": "InlineFragment",
                "selections": [
                  (v2/*:: as any*/)
                ],
                "type": "User",
                "abstractKey": null
              },
              "kind": "RelayResolver",
              "storageKey": null,
              "isOutputType": true
            },
            "linkedField": {
              "alias": null,
              "args": null,
              "concreteType": "LocalProfile",
              "kind": "LinkedField",
              "name": "profile",
              "plural": false,
              "selections": [
                (v6/*:: as any*/),
                (v7/*:: as any*/),
                {
                  "name": "friend",
                  "args": null,
                  "fragment": (v5/*:: as any*/),
                  "kind": "RelayResolver",
                  "storageKey": null,
                  "isOutputType": false
                }
              ],
              "storageKey": null
            }
          }
        ],
        "storageKey": null
      },
      {
        "kind": "ClientEdgeToClientObject",
        "backingField": {
          "name": "savedFilter",
          "args": null,
          "fragment": null,
          "kind": "RelayResolver",
          "storageKey": null,
          "isOutputType": false
        },
        "linkedField": {
          "alias": null,
          "args": null,
          "concreteType": "SavedFilter",
          "kind": "LinkedField",
          "name": "savedFilter",
          "plural": false,
          "selections": [
            {
              "name": "label",
              "args": null,
              "fragment": (v8/*:: as any*/),
              "kind": "RelayResolver",
              "storageKey": null,
              "isOutputType": true
            },
            {
              "name": "owner",
              "args": null,
              "fragment": (v8/*:: as any*/),
              "kind": "RelayResolver",
              "storageKey": null,
              "isOutputType": false
            },
            (v1/*:: as any*/)
          ],
          "storageKey": null
        }
      },
      {
        "kind": "ClientEdgeToClientObject",
        "backingField": {
          "name": "profiles",
          "args": null,
          "fragment": null,
          "kind": "RelayResolver",
          "storageKey": null,
          "isOutputType": true
        },
        "linkedField": {
          "alias": null,
          "args": null,
          "concreteType": "LocalProfile",
          "kind": "LinkedField",
          "name": "profiles",
          "plural": true,
          "selections": [
            (v6/*:: as any*/),
            (v7/*:: as any*/)
          ],
          "storageKey": null
        }
      }
    ]
  },
  "params": {
    "cacheID": "50e515f4caac1dff2b067c78b8bc2696",
    "id": null,
    "metadata": {},
    "name": "FixturesClientEdgeQuery",
    "operationKind": "query",
    "text": "query FixturesClientEdgeQuery {\n  viewer {\n    ...FixturesClientEdgeUser_user\n    id\n  }\n}\n\nfragment FixturesClientEdgeUser_user on User {\n  id\n  name\n  ...FixturesUserBestFriend_user\n  ...FixturesUserProfile_user\n}\n\nfragment FixturesUserBestFriend_user on User {\n  id\n}\n\nfragment FixturesUserProfile_user on User {\n  name\n}\n"
  }
};
})();

node.hash = "6426d73b7b1656c30bb02493af55ae27";

module.exports = node;
