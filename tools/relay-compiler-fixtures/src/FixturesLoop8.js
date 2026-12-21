/**
 * Loop8 codegen shapes: inline fragments under @include, polymorphic
 * fragment spreads, nested linked lists,
 * plain __typename, and a client-extension field inside an inline
 * fragment.
 */
const {graphql} = require('react-relay');

graphql`
  fragment FixturesLoop8Child_node on Node {
    id
  }
`;

graphql`
  fragment FixturesLoop8User_user on User {
    __typename
    name
  }
`;

graphql`
  fragment FixturesLoop8Node_node on Node
  @argumentDefinitions(show: {type: "Boolean!", defaultValue: false}) {
    ...FixturesLoop8Child_node
    ... on User @include(if: $show) {
      name
    }
    ... on Post {
      title
    }
  }
`;

graphql`
  fragment FixturesLoop8Client_node on Node {
    id
    ... on User {
      isSelected
    }
  }
`;

graphql`
  query FixturesLoop8Query($show: Boolean!, $id: ID!) {
    postMatrix {
      title
    }
    maybePostMatrix {
      title
    }
    node(id: $id) {
      __typename
      ...FixturesLoop8Child_node
      ... on User @include(if: $show) {
        name
      }
      ... on Post {
        title
      }
    }
    viewer {
      ...FixturesLoop8User_user
    }
  }
`;
