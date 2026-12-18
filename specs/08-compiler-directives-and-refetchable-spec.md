# Specification 08: Compiler Adapter — `@required`, `@catch`, `@refetchable`, `@connection`

## 1. `RelayArtifactParser` Extensions

- **`RequiredField`** (`kind == "RequiredField"`):
  - Parses `field`, `action` (`NONE` | `LOG` | `THROW`), and `path` into `ReaderSelection.RequiredField`.
- **`CatchField`** (`kind == "CatchField"`):
  - Parses `field` and `to` (`RESULT` | `NULL`) into `ReaderSelection.CatchField`.
- **Fragment `metadata.refetch`**:
  - Parses `metadata.refetch.operation` (refetch query name) and optional `metadata.refetch.connection` (`path`, `forward.count`, `forward.cursor`, `backward.count`, `backward.cursor`) into `ParsedFragmentMetadata`.

## 2. `KotlinCodeGenerator` Extensions

- When `metadata.refetch != null && metadata.refetch.connection != null`:
  - Emits `object <Name> : RelayPaginationFragment<<Name>_Key, <Name>_Data>` wired to `override val refetchQuery = <RefetchQueryName>` and `override val paginationMetadata = PaginationMetadata(...)`.
- When `metadata.refetch != null` (without connection):
  - Emits `object <Name> : RelayRefetchableFragment<<Name>_Key, <Name>_Data>` wired to `override val refetchQuery = <RefetchQueryName>`.
- Unwraps `RequiredField` and `CatchField` when generating data class properties and `parseData` mappings.
