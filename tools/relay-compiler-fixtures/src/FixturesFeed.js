'use strict';

const graphql = require('relay-runtime').graphql;

graphql`
# Pagination: @refetchable + @connection on the root Query type and on User.
# The compiler generates FixturesFeed_query refetch query
# (FixturesFeedPaginationQuery) plus connection metadata.

fragment FixturesFeed_query on Query
  @argumentDefinitions(count: {type: "Int", defaultValue: 2}, cursor: {type: "String"})
  @refetchable(queryName: "FixturesFeedPaginationQuery") {
  feed(first: $count, after: $cursor) @connection(key: "FixturesFeed_feed") {
    edges {
      node {
        id
        title
        ...FixturesPostCard_post
      }
      cursor
    }
    pageInfo {
      hasNextPage
      endCursor
    }
  }
}

query FixturesFeedQuery($count: Int, $cursor: String) {
  ...FixturesFeed_query @arguments(count: $count, cursor: $cursor)
}

fragment FixturesUserPosts_user on User
  @argumentDefinitions(count: {type: "Int", defaultValue: 2}, cursor: {type: "String"})
  @refetchable(queryName: "FixturesUserPostsPaginationQuery") {
  posts(first: $count, after: $cursor) @connection(key: "FixturesUserPosts_posts") {
    edges {
      node {
        id
        title
      }
      cursor
    }
    pageInfo {
      hasNextPage
      endCursor
    }
  }
}

query FixturesUserPostsQuery($id: ID!, $count: Int, $cursor: String) {
  user(id: $id) {
    id
    ...FixturesUserPosts_user @arguments(count: $count, cursor: $cursor)
  }
}
`;
