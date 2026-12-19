'use strict';

const graphql = require('relay-runtime').graphql;

graphql`
  subscription FixturesPostAddedSubscription {
    postAdded {
      id
      title
      status
      ...FixturesPostCard_post
    }
  }
`;
