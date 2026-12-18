# Specification 17: Persistent Offline Cache (`RelayStorePersistence`)

## 1. JSON Serialization (`commonMain`)

- `RelayStorePersistence.serialize(source: RecordSource): String`
- `RelayStorePersistence.deserialize(jsonText: String): RecordSource`
- Preserves:
  - `Record.id`, `Record.typename`
  - `RecordValue.ScalarValue` (String, Int, Double, Boolean, null)
  - `RecordValue.LinkedRecordRef` (`__ref`)
  - `RecordValue.LinkedRecordListRef` (`__refs`)
  - Explicit deleted record tombstones (`null`)

## 2. File Storage (`jvmMain`)

- `FileRecordSourceStorage(file: File)`:
  - `save(store: RelayStore)`: serializes `store.getRecordSourceSnapshot()` to disk.
  - `load(): RecordSource`: restores `RecordSource` from disk (returns empty `RecordSource` if file does not exist).
