# Specification 17: Persistent Offline Cache (`RelayStorePersistence`)

## 1. JSON Serialization (`commonMain`)

- `RelayStorePersistence.serialize(source: RecordSource): String`
- `RelayStorePersistence.deserialize(jsonText: String): RecordSource`
- Current format is **version 2**: `{"version":2,"records":{...}}`
  (`RelayStorePersistence.CURRENT_VERSION = 2`). Each field is tagged
  `{"k":"s"|"r"|"l","v":...}` (scalar / linked ref / linked ref list);
  scalars carry an explicit type tag and numbers are encoded as strings,
  so `Int` vs `Long` (including > 2^53), `Float` vs `Double`, `Boolean`,
  `String`, null, and nested lists/maps round-trip with fidelity.
  Custom-scalar values of other types are stored via `toString()` and
  restore as `String` (documented lossy case).
- `deserialize` also reads the legacy unversioned v1 format (bare records
  map, untyped scalars: integers restore as `Int`, decimals as `Double`).
  An unknown future version fails fast; malformed input throws
  `IllegalArgumentException` with context.
- Preserves `Record.id`, `Record.typename`, linked refs (`r`/`l` kinds;
  v1 used `__ref`/`__refs`), and explicit deleted-record tombstones (`null`).
- Hydration API: `RelayStore.exportSnapshot()` / `importSnapshot(json)` and
  `RelayEnvironment.exportStoreSnapshot()` / `importStoreSnapshot(json)`.

## 2. File Storage (`jvmMain` + `androidMain`)

- `FileRecordSourceStorage(file: File)`:
  - `save(store: RelayStore)`: serializes the store snapshot to a temp file
    and atomically renames it over the target (`Files.move(ATOMIC_MOVE)` on
    JVM; POSIX `renameTo` on Android, where `ATOMIC_MOVE` needs API 26).
  - `load(): RecordSource`: restores `RecordSource` from disk (empty
    `RecordSource` if the file does not exist).
