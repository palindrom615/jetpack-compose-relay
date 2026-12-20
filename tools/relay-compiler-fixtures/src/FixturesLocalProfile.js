'use strict';

// Weak Relay Resolver type (loop6 L6-1): defined by docblock + exported
// type shape only. This file is never required at runtime (the type
// declaration is not valid executable JS); the compiler scans it, and
// the field resolvers live in FixturesClientEdges.js. Edges to a weak
// type return a fully populated model object; there is no ID and no
// model-resolver function.

/**
 * @relayType LocalProfile
 * @weak
 */
type LocalProfile = {
  displayName: ?string,
  score: ?number,
  friend: ?{id: string},
};
