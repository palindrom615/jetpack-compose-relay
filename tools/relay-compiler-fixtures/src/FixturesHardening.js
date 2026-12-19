'use strict';

const graphql = require('relay-runtime').graphql;

graphql`
# Codegen hardening (parity item 11): typed variables with object/list/enum/
# string defaults containing $ and quotes, keyword fields and aliases,
# nullable/non-null enums, custom scalars, list/singular nullability, and
# literal object/list/string field arguments.
fragment FixturesHardening_hardening on Hardening {
  id
  object
  when
  data
  val
  class: object
  status
  requiredStatus
  keywordStatus
  homepage
  mirror
  scores
  maybeScores
  statuses
  maybeStatuses
  child {
    id
    object
  }
  maybeChild {
    id
  }
  children {
    id
  }
  maybeChildren {
    id
  }
}

query FixturesHardeningQuery(
  $filter: HardeningFilter = {
    object: "a$b\"c"
    when: 3
    status: PUBLISHED
    tags: ["x$y", "q\"z"]
    nested: {status: DRAFT, search: "s", limit: 5}
  }
  $ids: [ID!] = ["a", "b"]
  $status: PostStatus = ARCHIVED
  $maybeStatus: PostStatus
  $term: String = "cost $5 \"quoted\" \\ path"
  $count: Int = 7
  $requiredTerm: String!
) {
  hardening(filter: $filter, ids: $ids, term: $term) {
    ...FixturesHardening_hardening
    echo(status: $status, maybeStatus: $maybeStatus, count: $count, term: $requiredTerm)
  }
  literal: hardening(
    filter: {object: "lit$eral", tags: []}
    ids: ["x"]
    term: "a\"b$c"
  ) {
    id
    object
  }
}
`;
