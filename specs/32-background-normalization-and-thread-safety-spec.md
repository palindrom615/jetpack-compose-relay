# Specification 32: Background Normalization & Concurrent `RelayStore` Access

> Scope note: the store lock makes store operations safe to call concurrently; it does not make arbitrary user callbacks (updaters, handlers, logger) thread-safe or non-blocking.

## Contract

- `RelayEnvironment.execute` and `executeMutation` run `RelayResponseNormalizer.normalize()` on `Dispatchers.Default` so large payload normalization never blocks the Compose Main UI thread.
- `RelayStore` guards concurrent `publish`, `commitUpdate`, `lookup`, `subscribe`, `retain`, `gc`, and `applyOptimisticUpdate` with a reentrant `StoreLock` (`ReentrantLock` on JVM/Android).
