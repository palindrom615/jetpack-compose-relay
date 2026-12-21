# Relay-Kotlin Architecture Specification

## 1. Goal

Build a GraphQL client library aiming for behavioral parity with React Relay v21.0.1 where the Kotlin/Compose platform allows it (not 100% compatible and not a drop-in replacement; known deviations are documented in the README and `docs/parity-fix-loop.md`) for **Kotlin Multiplatform (JVM / Android) + Jetpack Compose / Compose Multiplatform**, developed via **Spec-Driven Development (SDD)**.

## 2. Core Relay Principles Preserved

1. **Fragment Colocation & Data Masking**: Each `@Composable` declares its data requirements via a GraphQL `fragment`. Parent components cannot read fields selected by child fragments; they only hold an opaque `FragmentRef<T>` token.
2. **Normalized GraphQL Store & Garbage Collection**: All GraphQL responses are normalized into a flat `RecordSource` keyed by `DataID` (`id` or client-generated `client:...`). Unretained records are collected by a mark-and-sweep GC.
3. **Meta `relay-compiler` (Rust) Compatibility**: Uses Meta's official `relay-compiler` to validate queries, resolve `@argumentDefinitions`, generate `@refetchable` queries, and emit Relay AST artifacts (`ConcreteRequest`, `ReaderFragment`, `NormalizationOperation`). A Kotlin codegen adapter translates those artifacts into type-safe Kotlin models and runtime descriptors.
4. **Declarative Compose Hooks**: Mirrors `react-relay` hooks (`useLazyLoadQuery`, `useFragment`, `usePaginationFragment`, `useMutation`, `useSubscription`) with idiomatic Kotlin/Compose state and coroutine integration.

## 3. Module Layout

```text
relay-kotlin/
├── specs/                        # SDD Specifications (Source of Truth)
├── relay-runtime/                # KMP (jvm, android) core Relay runtime
│   ├── store/                    # RecordSource, RelayStore, GC, Normalizer, Reader
│   ├── network/                  # Network, FetchFunction, SubscribeFunction, GraphQLResponse
│   ├── handlers/                 # ConnectionHandler (@connection), HandlerProvider
│   ├── query/                    # ConcreteRequest, ReaderFragment, NormalizationOperation AST
│   └── environment/              # RelayEnvironment, OperationDescriptor, FetchPolicy
├── relay-compose/                # KMP + Compose Multiplatform hooks & CompositionLocal
│   ├── RelayEnvironmentProvider.kt
│   ├── UseLazyLoadQuery.kt
│   ├── UseFragment.kt
│   ├── UsePaginationFragment.kt
│   ├── UseMutation.kt
│   └── UseSubscription.kt
├── relay-compiler-adapter/       # JVM tool + CLI to invoke Meta relay-compiler & emit Kotlin
│   ├── RelayArtifactParser.kt    # Parses relay-compiler JSON/JS artifact AST
│   ├── KotlinCodeGenerator.kt    # Emits type-safe Kotlin ops, fragments, FragmentRef, Data Masking
│   └── RelayCompilerRunner.kt    # Invokes Meta relay-compiler binary/npx
├── relay-gradle-plugin/          # Gradle plugin (id "io.github.palindrom615.relay"), generateRelayKotlin task
├── relay-network-okhttp/         # OkHttp HttpTransport (JVM/Android)
├── sample-app/                   # JVM Compose sample (no Android target yet)
├── benchmarks/                   # JVM benchmarks vs Node relay-runtime (not published)
└── android-benchmark/            # Opt-in (RELAY_ANDROID_BENCHMARK=1) Android benchmark skeleton
```

Seven modules are included by default; `:android-benchmark` is opt-in. 38 specifications (00–37) live in `specs/`.

## 4. Phase 1 (MVP) Compatibility Matrix

| Relay Feature | Phase 1 Status | Spec Reference |
| --- | --- | --- |
| Normalized Store & `RecordSource` | Required | `01-relay-runtime-spec.md` |
| Mark-and-Sweep GC (`retain` / `dispose`) | Required | `01-relay-runtime-spec.md` |
| Data Masking (`FragmentRef<T>`) | Required | `01-relay-runtime-spec.md`, `03-relay-compiler-adapter-spec.md` |
| `FetchPolicy` (`STORE_OR_NETWORK`, `STORE_AND_NETWORK`, `NETWORK_ONLY`, `STORE_ONLY`) | Required | `01-relay-runtime-spec.md`, `02-relay-compose-spec.md` |
| `useLazyLoadQuery` | Required | `02-relay-compose-spec.md` |
| `useFragment` | Required | `02-relay-compose-spec.md` |
| `usePaginationFragment` (`@connection`, `@refetchable`) | Required | `01-relay-runtime-spec.md`, `02-relay-compose-spec.md` |
| `useMutation` (optimisticResponse, optimisticUpdater, updater) | Required | `01-relay-runtime-spec.md`, `02-relay-compose-spec.md` |
| `useSubscription` | Required | `01-relay-runtime-spec.md`, `02-relay-compose-spec.md` |
| `@argumentDefinitions` / `@arguments` | Required | `01-relay-runtime-spec.md`, `03-relay-compiler-adapter-spec.md` |
| Meta `relay-compiler` Artifact Adapter | Required | `03-relay-compiler-adapter-spec.md` |
