# Specification 04: Spec-to-Test Verification Plan

Every requirement in Specs 01–03 must be verified by automated tests:

| Spec ID | Requirement | Test Suite |
| --- | --- | --- |
| S01-1 | `StorageKey` deterministic formatting with sorted arguments | `StorageKeyTest` |
| S01-2 | `RelayResponseNormalizer` normalizes scalars, linked records, lists, synthetic `client:` IDs | `RelayResponseNormalizerTest` |
| S01-3 | `RelayReader` enforces Data Masking (only returns selected fields + `__fragments` pointers) | `RelayReaderTest` |
| S01-4 | `RelayStore` publish, lookup, reactive subscribe (only fires on affected records) | `RelayStoreTest` |
| S01-5 | `RelayStore` retain / dispose & Mark-and-Sweep GC collects unretained records | `RelayStoreGcTest` |
| S01-6 | `RelayStore` optimistic updates apply and revert cleanly | `RelayStoreOptimisticTest` |
| S01-7 | `ConnectionHandler` initial load, forward/backward pagination, dedup, `insertEdgeAfter`, `deleteNode` | `ConnectionHandlerTest` |
| S01-8 | `RelayEnvironment` execute query, mutation (with optimisticResponse + updater), subscription | `RelayEnvironmentTest` |
| S02-1 | `useLazyLoadQuery` respects all 4 `FetchPolicy` modes & reacts to store updates | `UseLazyLoadQueryTest` |
| S02-2 | `useFragment` unmasks `FragmentRef` and updates reactively | `UseFragmentTest` |
| S02-3 | `usePaginationFragment` `loadNext` merges edges and updates `hasNext` | `UsePaginationFragmentTest` |
| S02-4 | `useMutation` tracks `isInFlight` and applies optimistic/store updates | `UseMutationTest` |
| S02-5 | `useSubscription` receives events and cleans up on disposal | `UseSubscriptionTest` |
| S03-1 | `RelayArtifactParser` parses Meta `relay-compiler` JS/JSON `ConcreteRequest` & `ReaderFragment` | `RelayArtifactParserTest` |
| S03-2 | `KotlinCodeGenerator` generates masked Kotlin data classes, `FragmentRef`, and descriptors | `KotlinCodeGeneratorTest` |
