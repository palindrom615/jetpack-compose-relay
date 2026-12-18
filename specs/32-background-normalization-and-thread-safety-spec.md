# Specification 32: Background Normalization & Thread-Safe `RelayStore`

## Contract

- `RelayEnvironment.execute` and `executeMutation` run `RelayResponseNormalizer.normalize()` on `Dispatchers.Default` so large payload normalization never blocks the Compose Main UI thread.
- `RelayStore` guards concurrent `publish`, `commitUpdate`, `lookup`, `subscribe`, `retain`, `gc`, and `applyOptimisticUpdate` with a reentrant `StoreLock` (`ReentrantLock` on JVM/Android).
