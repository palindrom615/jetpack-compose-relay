'use strict';

const graphql = require('relay-runtime').graphql;

graphql`
# Query + fragments covering: @include/@skip, @arguments/@argumentDefinitions,
# @required, @catch, inline fragments on interface (Node, Actor) and union
# (SearchResult), plural fragment, fragment spreads with arguments.

fragment FixturesUserCard_user on User
  @argumentDefinitions(showBio: {type: "Boolean", defaultValue: false}, avatarSize: {type: "Int", defaultValue: 64}) {
  id
  name @required(action: THROW)
  bio @include(if: $showBio)
  avatarUrl(size: $avatarSize)
}

fragment FixturesPostCard_post on Post {
  id
  title
  status
  createdAt
  tags
  author {
    id
    name
  }
}

fragment FixturesFeatured_posts on Post @relay(plural: true) {
  id
  title
}

query FixturesQuery($userId: ID!, $showBio: Boolean!, $searchText: String!) {
  viewer {
    id
    ...FixturesUserCard_user @arguments(showBio: $showBio, avatarSize: 128)
  }
  node(id: $userId) {
    id
    ... on User {
      name
      bio @skip(if: $showBio)
    }
    ... on Post {
      title
      author @catch(to: RESULT) {
        id
        name
      }
    }
    ... on Actor {
      name
    }
  }
  search(text: $searchText) {
    __typename
    ... on User {
      id
      name
    }
    ... on Post {
      id
      title
    }
    ... on Comment {
      id
      body
    }
  }
  featuredPosts {
    ...FixturesFeatured_posts
  }
  post(id: $userId) {
    ...FixturesPostCard_post
  }
}
`;
