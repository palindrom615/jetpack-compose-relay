'use strict';

const graphql = require('relay-runtime').graphql;

graphql`
# @live / @client_polling (loop5 L5-3): @client_polling lowers to
# params.metadata.live.polling_interval; @live alone emits no metadata
# and is recovered by the adapter from the operation text (the directives
# are declared in schema.graphql, so the printed text retains them).

query FixturesLiveQuery @live {
  viewer {
    id
    name
  }
}

query FixturesPollingQuery @client_polling(interval: 5000) {
  viewer {
    id
    name
  }
}

query FixturesLivePollingQuery @live @client_polling(interval: 2000) {
  viewer {
    id
    name
  }
}
`;
