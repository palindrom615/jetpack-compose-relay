'use strict';

// relay-runtime is not a dependency of this fixture package (only the
// compiler is); the golden-trace harness executes this module for the
// resolver function, so the graphql tag must not require it at load time.
// The compiler extracts the literals statically either way. In application
// code this is `const {graphql, readFragment} = require('relay-runtime')`
// and the compiler rewrites the fragment literal below to the generated
// artifact; the shim here loads that artifact directly.
const graphql = (strings) => strings;
function readFragment(_fragmentLiteral, user) {
  const {readFragment: read} = require('../../golden-traces/node_modules/relay-runtime');
  const fragment = require('../__generated__/FixturesUserGreeting_user.graphql');
  return read(fragment, user);
}

/**
 * Relay Resolver (parity item 16): the compiler reads this docblock, adds
 * `greeting` to the client schema, and emits a RelayResolver reader
 * selection whose resolverModule is `require('../src/FixturesClient').greeting`
 * plus a normalization RelayResolver carrying the root-fragment selections.
 * The resolver receives a fragment ref for the root fragment and reads it
 * synchronously via readFragment. The Kotlin side registers an equivalent
 * function in RelayResolverRegistry, where the dep argument is the root
 * fragment's typed Data instead of an opaque ref.
 *
 * @relayField User.greeting: String
 * @rootFragment FixturesUserGreeting_user
 */
function greeting(user) {
  const data = readFragment(
    graphql`
      fragment FixturesUserGreeting_user on User {
        name
      }
    `,
    user,
  );
  return data && data.name ? 'Hello, ' + data.name : null;
}

graphql`
fragment FixturesClientUser_user on User {
  id
  name
  isSelected
  draftNote
  greeting
}

query FixturesClientQuery {
  viewer {
    ...FixturesClientUser_user
  }
  localCounter
}

fragment FixturesInlineUser_user on User @inline {
  id
  name
}

query FixturesInlineQuery {
  viewer {
    ...FixturesInlineUser_user
  }
}
`;

module.exports = {greeting};
