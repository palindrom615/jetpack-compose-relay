# Specification 11: HTTP GraphQL Network & Persisted Queries

## 1. `GraphQLJsonCodec` (`commonMain`)

- `encodeRequest(params: RequestParameters, variables: Map<String, Any?>): String`:
  - Emits JSON with `operationName`, `variables`, and either `id` (Persisted Query when `params.id != null`) or `query` (`params.text`).
- `decodeResponse(jsonText: String): GraphQLResponse`:
  - Parses `data`, `errors` (`message`, `path`, `extensions`), `incremental` (`label`, `path`, `data`, `items`), and `hasNext`.

## 2. `HttpGraphQLNetwork` (`commonMain` + `jvmMain`)

- `fun interface HttpTransport { suspend fun post(url: String, headers: Map<String, String>, body: String): String }`
- `HttpGraphQLNetwork.create(url, headers, transport): Network`
- `JdkHttpTransport` (`jvmMain`): zero-dependency `java.net.http.HttpClient` transport for JVM/Android.
