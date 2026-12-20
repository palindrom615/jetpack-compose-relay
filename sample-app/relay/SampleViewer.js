// GraphQL documents for the relay plugin end-to-end demo (loop5 L5-9).
// relay-compiler treats .graphql files as schema/extensions only, so
// documents live in graphql literals here, as in a real Relay app.
// Committed artifacts in relay/__generated__/ were produced by the
// official relay-compiler 21.0.1; regenerate from sample-app/ with:
//   npx --yes relay-compiler@21.0.1 relay.config.json
const {graphql} = require('react-relay');

const SampleViewer_user = graphql`
  fragment SampleViewer_user on User {
    id
    name
    postCount
    joinedAt
  }
`;

const SampleViewerQuery = graphql`
  query SampleViewerQuery {
    viewer {
      id
      ...SampleViewer_user
    }
  }
`;

module.exports = {SampleViewer_user, SampleViewerQuery};
