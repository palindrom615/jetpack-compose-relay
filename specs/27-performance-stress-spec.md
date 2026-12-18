# Specification 27: Large-Scale Store Performance & Stress Verification

## Scope

Verifies linear scaling (no O(N²) regressions) for `relay-runtime` under load:
- Normalizing 10,000 linked records via `RelayResponseNormalizer`
- Publishing 10,000 records into `RelayStore`
- Reading all 10,000 records via `RelayReader`
- Running Mark-and-Sweep `gc()` over 10,000 retained and unretained records
