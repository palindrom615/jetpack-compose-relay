# Specification 07: Phase 3 — `@catch`, `@inline`, `@relay(plural)`, `MissingFieldHandler`

## 1. `MissingFieldHandler` (`relay-runtime`)

- Allows resolving a missing linked/scalar field from the normalized store without a network round-trip.
- Classic Relay use case: `Query.node(id: $id)` resolves directly to record `$id` if it already exists in `RecordSource`.
- Interface:
  ```kotlin
  interface MissingFieldHandler {
      fun handleLinked(fieldName: String, args: Map<String, Any?>, record: Record, store: RecordSource): DataID? = null
      fun handleScalar(fieldName: String, args: Map<String, Any?>, record: Record, store: RecordSource): Any? = null
  }
  ```

## 2. `@catch(to: RESULT | NULL)` (`relay-runtime`)

- `CatchTo { RESULT, NULL }`
- `RelayResult<out T>`: `Ok(value: T)` | `Err(errors: List<Throwable>)`
- `ReaderSelection.CatchField(field: ReaderSelection, to: CatchTo)`:
  - Wraps reading `field` in a try/catch (e.g. catching `RequiredFieldMissingException`).
  - `CatchTo.RESULT`: stores `RelayResult.Ok(value)` or `RelayResult.Err(listOf(e))`.
  - `CatchTo.NULL`: stores `null` on error without throwing.

## 3. `@inline` (`readInlineData`)

- `readInlineData(store: RelayStore, fragment: RelayFragment<TKey, TData>, fragmentRef: TKey): TData`
- Synchronous, non-reactive read for non-Composable helpers.

## 4. `@relay(plural: true)` (`relay-compose`)

- `@Composable fun <TKey : FragmentRef<TData>, TData> usePluralFragment(fragment: RelayFragment<TKey, TData>, fragmentRefs: List<TKey>): List<TData>`
- Subscribes to all referenced records in `RelayStore` and recomposes when any item changes.
