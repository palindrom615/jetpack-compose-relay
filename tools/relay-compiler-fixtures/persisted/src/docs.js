const {graphql} = require('react-relay');
graphql`query PersistedViewerQuery { viewer { id name } }`;
graphql`mutation PersistedRenameMutation($name: String!) { renameViewer(name: $name) { id name } }`;
