# Specification 12: End-to-End Integration Verification

## Scope

Verifies the full `jetpack-compose-relay` stack end-to-end without mocks in the pipeline:

1. **Meta `relay-compiler` JS Artifacts** (`FeedQuery.graphql.js` + `PostCard_post.graphql.js`)
2. **`RelayArtifactParser`** parses both into `ConcreteRequest` and `ReaderFragment`
3. **`HttpGraphQLNetwork` + `JdkHttpTransport`** sends a real HTTP POST to a local GraphQL `HttpServer`
4. **`RelayEnvironment`** normalizes the HTTP JSON response into `RelayStore`
5. **`RelayStore.lookup`** returns masked parent data (child fragment fields hidden, `__id`/`__fragments` pointers present)
6. **Child Fragment Unmasking** reads `PostCard_post` from `RelayStore` and reacts to subsequent store mutations
7. **`RelayCompilerRunner.generateKotlinFromArtifacts`** batch-generates Kotlin files from an artifact directory
