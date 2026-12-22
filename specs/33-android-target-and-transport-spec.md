# Specification 33: Official Android Library (`androidTarget()`) & `androidMain`

## 1. Android Library Targets (AAR)

- `:relay-runtime` (`namespace = "io.github.palindrom615.relay.runtime"`, `compileSdk = 35`, `minSdk = 24`, `publishLibraryVariants("release")`)
- `:relay-compose` (`namespace = "io.github.palindrom615.relay.compose"`, `compileSdk = 35`, `minSdk = 24`, `publishLibraryVariants("release")`)

## 2. `androidMain` Native Implementations (Zero `java.net.http` Dependency)

- **`AndroidHttpTransport`**: `HttpTransport` backed by `java.net.HttpURLConnection` (available on Android API 24+, zero external dependencies; compile-checked, not device-verified).
- **`StoreLock`**: `actual class StoreLock` backed by `java.util.concurrent.locks.ReentrantLock`.
- **`FileRecordSourceStorage`**: File-backed offline persistence for `RelayStore` on Android (`context.filesDir` / `context.cacheDir`).
