# Specification 19: Client Schema Extensions (`ClientExtension`)

## Semantics (matching Meta Relay)

- `ReaderSelection.ClientExtension(selections: List<ReaderSelection>)`
- `NormalizationSelection.ClientExtension(selections: List<NormalizationSelection>)`
- **In `RelayReader`**:
  - Evaluates `selections` against the current record.
  - Missing fields inside a `ClientExtension` resolve to `null` **without** setting `isMissingData = true` (so `RelayStore.check()` still returns `Availability.AVAILABLE`).
  - Locally committed values (via `RelayEnvironment.commitUpdate`) are read and trigger reactive subscriber notifications.
- **In `RelayResponseNormalizer`**:
  - `ClientExtension` selections are skipped when normalizing server responses so client-only local state is never overwritten by server payloads.
