'use strict';

// Client edges / weak + strong Relay Resolver types (loop6 L6-1).
// Object-returning resolvers with sub-selections lower to
// ClientEdgeToServerObject (edge to a server Node type; the resolver
// returns {id} and consuming selections need @waterfall) and
// ClientEdgeToClientObject (edge to a client type: weak LocalProfile,
// defined in FixturesLocalProfile.js, or strong SavedFilter below).
// Like FixturesClient.js, the graphql tag is a shim (relay-runtime is
// not a dependency of this fixture package); readFragment lazily loads
// the real runtime + generated root fragment, as the golden-trace
// harness executes these resolver functions.
const graphql = (strings) => strings;
function readFragment(fragmentLiteral, ref) {
  const {readFragment: read} = require('../../golden-traces/node_modules/relay-runtime');
  const text = Array.isArray(fragmentLiteral) ? fragmentLiteral.join('') : String(fragmentLiteral);
  const name = /fragment\s+([A-Za-z_][A-Za-z0-9_]*)/.exec(text)[1];
  return read(require('../__generated__/' + name + '.graphql'), ref);
}

/**
 * @relayField User.bestFriend: User
 * @rootFragment FixturesUserBestFriend_user
 */
function bestFriend(user) {
  const data = readFragment(
    graphql`
      fragment FixturesUserBestFriend_user on User {
        id
      }
    `,
    user,
  );
  return data && data.id ? {id: 'u2'} : null;
}

/**
 * @relayField User.profile: LocalProfile
 * @rootFragment FixturesUserProfile_user
 */
function profile(user) {
  const data = readFragment(
    graphql`
      fragment FixturesUserProfile_user on User {
        name
      }
    `,
    user,
  );
  return data && data.name
    ? {displayName: data.name, score: 7, friend: {id: 'u2'}}
    : null;
}

/**
 * @relayField LocalProfile.displayName: String
 */
function displayName(model) {
  return model.displayName;
}

/**
 * @relayField LocalProfile.score: Int
 */
function score(model) {
  return model.score;
}

/**
 * @relayField LocalProfile.friend: User
 */
function friend(model) {
  return model.friend;
}

/**
 * @relayType SavedFilter
 */
function SavedFilter(id) {
  return {id, label: 'Filter ' + id};
}

/**
 * @relayField SavedFilter.label: String
 */
function label(model) {
  return model.label;
}

/**
 * @relayField SavedFilter.owner: User
 */
function owner(model) {
  return model && model.id ? {id: 'u1'} : null;
}

/**
 * @relayField Query.savedFilter: SavedFilter
 */
function savedFilter() {
  return {id: 'f1'};
}

/**
 * @relayField Query.profiles: [LocalProfile]
 */
function profiles() {
  return [
    {displayName: 'P1', score: 1, friend: null},
    null,
    {displayName: 'P2', score: 2, friend: null},
  ];
}

graphql`
fragment FixturesClientEdgeFriend_user on User {
  id
  name
}

fragment FixturesClientEdgeUser_user on User {
  id
  name
  bestFriend @waterfall {
    ...FixturesClientEdgeFriend_user
  }
  profile {
    displayName
    score
    friend @waterfall {
      id
      name
    }
  }
}

query FixturesClientEdgeQuery {
  viewer {
    ...FixturesClientEdgeUser_user
  }
  savedFilter {
    label
    owner @waterfall {
      id
      name
    }
  }
  profiles {
    displayName
    score
  }
}
`;

module.exports = {
  bestFriend,
  profile,
  displayName,
  score,
  friend,
  SavedFilter,
  label,
  owner,
  savedFilter,
  profiles,
};
