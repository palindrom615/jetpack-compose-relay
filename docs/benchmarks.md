# Benchmarks

Benchmark suite for parity item 27: JVM fixtures, a Node relay-runtime
comparison on the same payloads, and an Android benchmark plan/module
skeleton. Recorded numbers live in `benchmarks/results.md` (raw JSON:
`benchmarks/jvm-results.json`, `benchmarks/node-results.json`).

## Layout

- `benchmarks/` — Kotlin/JVM suite. `BenchHarness.kt` (harness),
  `Fixtures.kt` (payloads/ASTs), `JvmBenchmarks.kt` (specs + main),
  `run-jvm.sh` (kotlinc + JDK, no Gradle), `build.gradle.kts`
  (`:benchmarks:runBenchmarks` JavaExec task for Gradle users).
- `tools/benchmarks-node/` — Node suite mirroring the JVM fixtures
  against official relay-runtime 21.0.1 (pinned in its `package.json`,
  same version as `tools/golden-traces`; falls back to that directory's
  `node_modules`). `compare.js` merges the two JSON outputs.
- `android-benchmark/` — opt-in (`RELAY_ANDROID_BENCHMARK=1`)
  macro/microbenchmark module skeleton + plan. Compile-checked only;
  no device run yet. See its README.

## Why a self-contained harness instead of JMH

JMH and kotlinx-benchmark were considered first. Both need build-time
machinery (kapt/annotation processing or a Gradle plugin) and therefore
a working Gradle build to execute at all. This repository's
verification environment cannot start a Gradle daemon (recorded under
parity items 13+), and has no Android SDK, so a JMH suite could not
have been run or verified here — it would have shipped as unexecuted
code with no recorded results. The dependency itself is fetchable
(Maven Central was reachable), so this is a verification constraint,
not an availability one.

`BenchHarness.kt` therefore implements the JMH features these fixtures
need with zero dependencies beyond the JDK, and the identical main
class runs from the kotlinc script and from the Gradle `runBenchmarks`
task:

- warmup samples before measurement,
- 25 measured samples (21 for connection/GC), median/p95/min/mean,
- inner repetitions per sample so sub-microsecond operations are timed
  in batches,
- blackhole-style checksum sink so measured work is not eliminated,
- per-operation allocation from `ThreadMXBean.getThreadAllocatedBytes`
  and GC count/time deltas from `GarbageCollectorMXBean`s,
- per-record and per-field normalization of the median.

Limitations versus JMH, plainly: benchmarks run sequentially in one
JVM process (no per-benchmark fork isolation; earlier benchmarks warm
shared code paths and heap state carries over), there is no compiler
blackhole intrinsic, and allocation is a thread total, not a profile.
If a CI environment with working Gradle appears, porting the specs to
kotlinx-benchmark/JMH is mechanical; the fixtures and recorded
baselines here remain the comparison point.

## Fixtures

Both sides build identical payloads (same ids, values, selection
shapes, warmup/sample/inner counts). ASTs are hand-built to mirror
relay-compiler output shape: precomputed `storageKey` for
argument-free fields (what the Kotlin codegen emits), except the
argument-heavy fixture, which deliberately omits storage keys.

- `normalize-publish-flat-{10,100,1000,10000}` — plural list of posts
  (7 scalar fields each), normalize into a fresh source + publish into
  a fresh store. Node: `environment.commitPayload` into a fresh
  environment (see asymmetry note below).
- `normalize-publish-nested-feed-100` — feed → 100 edges → post →
  author + 5 comments (each with author); 723 records, shared authors
  exercise repeated-record merging.
- `normalize-publish-argument-heavy` — 50 items × 10 aliased fields
  with 3 arguments each (literals + variable), no storage keys:
  argument resolution + storage-key formatting on every field.
- `json-decode-normalize-publish-1000` — JSON text → decode →
  normalize → publish. Kotlin: explicit JsonObject tree decode
  (`GraphQLJsonCodec.decodeResponse(JsonObject)`) + JsonElement
  normalization (item 25 / tree-fallback path). Node: `JSON.parse` +
  `commitPayload`.
- `json-stream-normalize-publish-1000` (Kotlin only) — the same payload
  through `StreamingJsonNormalizer.normalizeResponseJson`, which since
  loop4 L4-2 is the production default for raw-text responses in
  `RelayEnvironment`. Note the streaming normalizer peeks each object's
  top level before normalizing it, so subtrees are scanned roughly
  twice; the win is allocation (no intermediate tree), and the
  recorded numbers predate the production wiring (envelope priming /
  lazy materialization are not in this benchmark).
- `environment-execute-flat-1000` (Kotlin only) — full
  `RelayEnvironment.execute` with a fake network: retain, operation
  tracker, dedup, coroutine + normalization-dispatcher hop on top of
  normalize+publish. Quantifies the environment layer; allocation is
  n/a because normalization runs on `Dispatchers.Default`.
- `fragment-read-{small,large-1000,argument-heavy}` — reader snapshot
  for a 2-record post+author fragment, the 1000-post root fragment,
  and the argument-heavy fragment.
- `publish-nochange-1000` / `publish-onefield-in-1000` /
  `publish-single-record` — republish an identical 1001-record source,
  the same source with one field of one record changed (alternating
  variants), and a 1-record delta.
- `notify-{1,100}-of-1000-subscribers` — 1000 subscribers on distinct
  post fragments; publish a change touching 1 or 100 of them
  (alternating values; callback count is the checksum).
- `optimistic-lookup` / `optimistic-apply-dispose` — fragment lookup
  with one optimistic layer active (cached overlay, item 24), and
  apply+dispose of a one-record optimistic update.
- `connection-merge-existing{0,100,1000,10000}-page{20,100}` —
  `ConnectionHandler.update` forward merge (existing 0 is the initial
  client-connection creation path). Kotlin: `store.commitUpdate`;
  Node: `commitLocalUpdate`. Fresh store per sample, setup untimed;
  merged edge count verified once outside the timed region.
- `incremental-chunk-on-10000-store` (Kotlin only) — one `@defer`
  chunk applied via `RelayEnvironment.executeIncremental` on a
  10k-record store (item 23 delta overlay), including flow/retain/
  tracker machinery. No Node counterpart: relay-runtime exposes no
  public API for applying an incremental payload.
- `gc-retained-10000` / `gc-unretained-10000` — mark-and-sweep with
  the flat operation retained (mark only) vs nothing retained (full
  sweep; fresh store per sample). Node uses the internal
  `store.__gc()` (public API only schedules GC) with
  `gcReleaseBufferSize: 0` and a no-op GC scheduler to match the
  Kotlin store's manual-GC benchmark configuration.
- `normalize-publish-official-feed-100` (Node only) — the real
  relay-compiler 21.0.1 `FixturesFeedQuery` artifact (with
  `@connection`) committed as a 100-edge payload, as provenance that
  the hand-built AST shapes are not flattering the JS side. No Kotlin
  counterpart with the identical artifact; the Kotlin connection
  fixtures hand-build the equivalent records.

## Cross-platform caveats

Read the comparison table as recorded data about two different
runtimes, not as a parity claim:

- **Different runtimes.** HotSpot JIT + G1-style GC + Kotlin object
  model vs V8 JIT + its GC + JS objects. Neither predicts Android
  (ART) performance; that is what the Android module is for.
- **API-shape asymmetry.** Node `commitPayload` is full environment
  operation execution (OperationExecutor, publish queue, snapshot
  machinery). The Kotlin normalize+publish benchmarks call the
  normalizer + `store.publish` directly, without the environment;
  `environment-execute-flat-1000` (1.05 ms median vs 0.68 ms for
  normalize+publish at 1000) bounds that layer's cost on the Kotlin
  side, and the gap to Node's 5.20 ms remains large either way, but
  the two are not literally the same call stack.
- **Production vs always-on checks.** Node runs with
  `NODE_ENV=production` (dev invariants/warnings compiled out, as
  shipped in apps). The Kotlin runtime has no equivalent switch; its
  checks always run.
- **Allocation columns are not comparable.** JVM: exact benchmark-
  thread allocated bytes. Node: heap-used delta estimate (retained +
  uncollected garbage; can shrink). Compare allocation within a side,
  not across.
- **Shared, noisy machine.** The recorded run is from a shared VM
  with throttled CPU and memory pressure; p95 spikes show it. Medians
  are the primary figure. Re-run on dedicated hardware before acting
  on small differences.
- **Single-process, sequential.** No fork isolation on either side;
  benchmark order is fixed and identical, so order effects are at
  least symmetric.

## What the recorded run shows (medians, this machine)

- Normalize+publish scales roughly linearly on both sides; Kotlin/JVM
  recorded ~0.13x the Node median at 100–10000 flat records
  (~684 ns/record vs ~5.2 us/record at 1000), with much higher
  allocated bytes per operation on the JVM side (1.66 MiB vs a
  heap-delta estimate that is not comparable; the JVM figure includes
  the intermediate normalized source plus publish copies).
- JSON decode is the Kotlin side's weakest relative result (0.70x):
  kotlinx-serialization tree decode dominates (4.37 ms vs 0.68 ms for
  normalize+publish of the same payload from a Map), while V8's
  `JSON.parse` is comparatively cheap. This is a decode-cost finding,
  not a store finding.
- Argument-heavy fields cost both sides an order of magnitude more
  per field than storage-key fields (Kotlin ~504 ns/field vs ~86
  ns/field flat; Node ~1924 vs ~650), which is the cost the
  storage-key shortcut (item 25) exists to avoid.
- Connection merge is O(existing edges) on both sides (dedup set over
  accumulated edges), but the constant differs sharply at 10k
  existing: 1.09 ms Kotlin vs 19.3 ms Node in this run. Page size
  (20 vs 100) matters little at 10k existing on either side.
- Notification is targeted on both sides: changing 1 of 1000
  subscribed records costs ~3 us on both (Node marginally faster in
  this run, 1.16x ratio — within noise); 100 of 1000 costs 91 us
  Kotlin vs 289 us Node.
- Incremental chunk application on a 10k store records 23 us median
  including environment/flow machinery, consistent with the item-23
  delta-overlay design goal (cost independent of store size); there
  is no Node number to compare it with.
- GC mark (retained) and sweep (unretained) at 10k records are
  ~1.0 ms / ~0.57 ms Kotlin vs ~2.5 ms / ~1.3 ms Node.

## Running

```bash
# JVM (no Gradle)
JAVA_HOME=<jdk21> KOTLINC=<kotlinc> RELAY_BENCH_JARS=<kotlinx-jars-dir> \
  ./benchmarks/run-jvm.sh --json=benchmarks/jvm-results.json
# JVM (Gradle)
./gradlew :benchmarks:runBenchmarks
# Node
node --expose-gc tools/benchmarks-node/bench.js \
  --json=benchmarks/node-results.json
# Comparison table
node tools/benchmarks-node/compare.js \
  benchmarks/jvm-results.json benchmarks/node-results.json
# Android (needs SDK + device; see android-benchmark/README.md)
RELAY_ANDROID_BENCHMARK=1 ./gradlew :android-benchmark:connectedBenchmarkAndroidTest
```

`--quick` on either suite is a smoke run only; never record it as
results. When re-recording, update `benchmarks/results.md` environment
and date, and keep the JSON files from the same run.
