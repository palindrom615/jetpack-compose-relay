'use strict';

const graphql = require('relay-runtime').graphql;

graphql`
# Mutations with declarative connection directives:
# @appendEdge (create) and @deleteRecord (delete).

mutation FixturesCreatePostMutation($input: CreatePostInput!, $connections: [ID!]!) {
  createPost(input: $input) {
    postEdge @appendEdge(connections: $connections) {
      node {
        id
        title
        status
      }
      cursor
    }
    post {
      id
      title
    }
    clientMutationId
  }
}

mutation FixturesDeletePostMutation($input: DeletePostInput!) {
  deletePost(input: $input) {
    deletedPostId @deleteRecord
    clientMutationId
  }
}
`;
