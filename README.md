# jetpack-compose-relay

A **Relay-compatible GraphQL client library** for **Kotlin Multiplatform (JVM / Android) + Jetpack Compose / Compose Multiplatform**, built with **Spec-Driven Development (SDD)**.

## Modules

- `relay-runtime`: Normalized GraphQL Store, Mark-and-Sweep GC, Data Masking (`RelayReader`), `RelayResponseNormalizer`, `ConnectionHandler` (`@connection`), Optimistic Updates, `RelayEnvironment`.
- `relay-compose`: Compose hooks (`RelayEnvironmentProvider`, `useLazyLoadQuery`, `useFragment`, `usePaginationFragment`, `useMutation`, `useSubscription`).
- `relay-compiler-adapter`: Meta `relay-compiler` (Rust) artifact parser & Kotlin code generator with compile-time Data Masking (`FragmentRef`).

## Specifications

All architecture and API contracts live in [`specs/`](./specs):
- `specs/00-architecture.md`
- `specs/01-relay-runtime-spec.md`
- `specs/02-relay-compose-spec.md`
- `specs/03-relay-compiler-adapter-spec.md`
- `specs/04-test-plan.md`

## Build & Test

```bash
./gradlew check
```
