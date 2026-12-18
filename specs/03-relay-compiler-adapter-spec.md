# Specification 03: `relay-compiler-adapter`

## 1. Purpose

Bridge Meta's official Rust **`relay-compiler`** with **Kotlin / Jetpack Compose**.

## 2. Pipeline

1. **`RelayCompilerRunner`**:
   - Invokes Meta `relay-compiler` (via configured binary path or `npx relay-compiler`) against the project's `relay.config.json` and GraphQL schema.
   - Emits standard Relay artifacts (`*.graphql.js` / JSON AST).
2. **`RelayArtifactParser`**:
   - Parses Relay compiler output (`ConcreteRequest`, `ReaderFragment`, `NormalizationOperation`) into strongly-typed Kotlin AST models (`ParsedRelayArtifact`).
   - Supports extracting the JSON AST block from `relay-compiler`'s standard `module.exports = ...` JS/TS output as well as pure JSON artifacts.
3. **`KotlinCodeGenerator`**:
   - Generates idiomatic, type-safe Kotlin files for each artifact:
     - **Operations (`RelayQuery<TData>`, `RelayMutation<TData>`, `RelaySubscription<TData>`)**:
       - `ConcreteRequest` descriptor with full `NormalizationOperation` and `ReaderFragment` trees.
       - Data classes for the operation's masked response shape.
       - Nested opaque `FragmentRef` properties for any spread child fragments (enforcing Relay Data Masking at compile time).
     - **Fragments (`RelayFragment<TKey, TData>`, `RelayPaginationFragment<TKey, TData>`)**:
       - Opaque `FragmentRef` marker interface (`interface UserRow_user_Key : FragmentRef<UserRow_user_Data>`).
       - `ReaderFragment` descriptor including `@argumentDefinitions`.
       - For `@refetchable` + `@connection` fragments, generates `RelayPaginationFragment` wired to the generated refetch query and connection key.

## 3. Data Masking Enforcement in Kotlin

When `FeedQuery` spreads `...PostCard_post`:
- `FeedQuery.Data.Post` **implements** `PostCard_post_Key` (which extends `FragmentRef<PostCard_post_Data>`),
- `FeedQuery.Data.Post` **does NOT expose** fields selected inside `PostCard_post` (e.g., `title`, `author`),
- Only passing `post` to `useFragment(PostCard_post, post)` unmasks and returns `PostCard_post_Data`.
