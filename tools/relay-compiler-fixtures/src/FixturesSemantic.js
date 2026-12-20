'use strict';

const graphql = require('relay-runtime').graphql;

graphql`
# Semantic nullability + @required actions (loop6 L6-4/L6-5):
# @throwOnFieldError on the query/fragment lowers to fragment metadata
# {throwOnFieldError: true}; @semanticNonNull SDL levels are honored by
# Kotlin codegen only under it. @required covers LOG, NONE, and
# DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD (THROW is already in
# FixturesQuery.js).

fragment FixturesSemantic_user on User @throwOnFieldError {
  id
  nickname
  labels
  semanticBestFriend {
    id
    nickname
  }
  riskyBio @catch(to: RESULT)
}

query FixturesSemanticQuery @throwOnFieldError {
  viewer {
    id
    nickname
    labels
    bio @required(action: LOG)
    avatarUrl @required(action: NONE)
    riskyBio @required(action: DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD)
    ...FixturesSemantic_user
  }
}

query FixturesPlainSemanticQuery {
  viewer {
    id
    nickname
    labels
  }
}
`;
