# Benchmark Results (Dedicated Hardware — Mac OS X aarch64)

Recorded on **2026-12-19** on dedicated Apple Silicon hardware (replacing prior shared-VM measurements, which are discarded).

## Environment
- **Hardware**: Mac OS X aarch64, 10 processors
- **Kotlin/JVM**: Kotlin 2.1.20 on OpenJDK 64-Bit Server VM 27 (`maxHeap=1024 MiB`)
- **Node**: Node v24.22.1 (V8 13.6.233.17-node.58), official `relay-runtime@21.0.1`, `NODE_ENV=production`
- **Commands**:
  - `./gradlew :benchmarks:runBenchmarks --args="--json=jvm-results.json" --no-configuration-cache`
  - `NODE_ENV=production node tools/benchmarks-node/bench.js --json=benchmarks/node-results.json`
  - `node tools/benchmarks-node/compare.js benchmarks/jvm-results.json benchmarks/node-results.json`

## Side-by-Side Comparison (Kotlin/JVM vs Node `relay-runtime@21.0.1`)

| Benchmark | Kotlin/JVM median | Node relay-runtime median | Ratio (Kotlin/Node) | Kotlin ns/record | Node ns/record |
|---|---:|---:|---:|---:|---:|
| `normalize-publish-flat-10` | 8.55 us | 45.70 us | 0.19x | 777.0 | 4154.1 |
| `normalize-publish-flat-100` | 48.18 us | 300.62 us | 0.16x | 477.1 | 2976.4 |
| `normalize-publish-flat-1000` | 561.61 us | 3.577 ms | 0.16x | 561.1 | 3573.9 |
| `normalize-publish-flat-10000` | 11.122 ms | 33.008 ms | 0.34x | 1112.1 | 3300.4 |
| `normalize-publish-nested-feed-100` | 477.82 us | 1.249 ms | 0.38x | 660.9 | 1726.8 |
| `normalize-publish-argument-heavy` | 215.84 us | 411.79 us | 0.52x | 4232.2 | 8074.3 |
| `json-decode-normalize-publish-1000` | 2.687 ms | 2.863 ms | 0.94x | 2684.1 | 2860.0 |
| `fragment-read-small` | 134 ns | 386 ns | 0.35x | 67.0 | 193.0 |
| `fragment-read-large-1000` | 148.15 us | 215.24 us | 0.69x | 148.0 | 215.0 |
| `fragment-read-argument-heavy` | 110.00 us | 273.23 us | 0.40x | 2156.9 | 5357.5 |
| `publish-nochange-1000` | 129.96 us | 999.45 us | 0.13x | 129.8 | 998.5 |
| `publish-onefield-in-1000` | 152.19 us | 1.075 ms | 0.14x | 152.0 | 1074.4 |
| `publish-single-record` | 562 ns | 1.04 us | 0.54x | 561.5 | 1041.3 |
| `notify-1-of-1000-subscribers` | 1.19 us | 970 ns | 1.23x | 1191.5 | 970.0 |
| `notify-100-of-1000-subscribers` | 55.54 us | 109.03 us | 0.51x | 555.4 | 1090.3 |
| `optimistic-lookup` | 116 ns | 296 ns | 0.39x | 115.6 | 295.5 |
| `optimistic-apply-dispose` | 750 ns | 2.68 us | 0.28x | 750.3 | 2675.4 |
| `connection-merge-existing0-page20` | 46.63 us | 24.96 us | 1.87x | 1084.3 | 580.4 |
| `connection-merge-existing0-page100` | 88.54 us | 112.50 us | 0.79x | 436.2 | 554.2 |
| `connection-merge-existing100-page20` | 36.42 us | 78.13 us | 0.47x | 148.6 | 318.9 |
| `connection-merge-existing100-page100` | 108.29 us | 168.83 us | 0.64x | 267.4 | 416.9 |
| `connection-merge-existing1000-page20` | 119.08 us | 615.04 us | 0.19x | 58.2 | 300.8 |
| `connection-merge-existing1000-page100` | 169.58 us | 736.62 us | 0.23x | 76.9 | 334.1 |
| `connection-merge-existing10000-page20` | 1.831 ms | 12.877 ms | 0.14x | 91.4 | 642.4 |
| `connection-merge-existing10000-page100` | 1.824 ms | 11.556 ms | 0.16x | 90.3 | 571.9 |
| `gc-retained-10000` | 469.32 us | 1.058 ms | 0.44x | 46.9 | 105.8 |
| `gc-unretained-10000` | 436.25 us | 610.04 us | 0.72x | 43.6 | 61.0 |

## Kotlin/JVM-Only Benchmarks (including L3-3 Streaming JSON)

Since loop4 L4-2 the `json-stream-normalize-publish-1000` path
(`StreamingJsonNormalizer` over raw response text) is the production
default in `RelayEnvironment` for HTTP/multipart/batch/graphql-ws
responses, and `json-decode-normalize-publish-1000` (kotlinx tree) is
the opt-out fallback (`useStreamingJsonNormalization = false`) and the
already-decoded-payload path. The numbers below were recorded before
that wiring and measure the normalizers directly, not end-to-end
environment execution; `environment-execute-flat-1000` still uses a
Map-payload fake network.

**Measurement point (loop4 review)**: the
`json-stream-normalize-publish-1000` row also predates loop4 L4-1
(strict `FastJsonReader` grammar, per-object identity peek,
missing-field alignment), so its median/allocation advantage over the
tree row is not established for the current code. A spot-check on
2026-12-20 in a shared Linux VM (Kotlin 2.1.20, OpenJDK 21.0.13.1,
4 processors, `-Xms512m -Xmx1g`, same harness/filter, 3 runs) gave
stream medians 4.28–4.49 ms/op with 5.37–5.41 MiB/op allocation vs
tree medians 4.20–4.34 ms/op with 5.42–5.45 MiB/op — i.e. roughly
parity there, with the recorded allocation advantage mostly gone.
Those VM numbers are not comparable to the dedicated-hardware table
below and do not replace it; re-measure on dedicated hardware before
quoting a streaming speed/allocation advantage for post-L4-1 code.

| Benchmark | Records | Fields | Median/op | p95/op | Min/op | Alloc/op | GC (count/ms) |
|---|---:|---:|---:|---:|---:|---:|---:|
| `json-decode-normalize-publish-1000` (kotlinx tree) | 1001 | 8002 | 2.687 ms | 3.890 ms | 2.201 ms | 5.02 MiB | 4/9 |
| `json-stream-normalize-publish-1000` (`StreamingJsonNormalizer`) | 1001 | 8002 | 2.134 ms | 2.671 ms | 1.471 ms | 3.19 MiB | 2/3 |
| `environment-execute-flat-1000` | 1001 | 8002 | 1.719 ms | 2.935 ms | 771.61 us | n/a | 1/1 |
| `incremental-chunk-on-10000-store` | 10002 | 2 | 12.75 us | 28.09 us | 5.82 us | 4.2 KiB | 0/0 |

Raw JSON outputs are committed in `benchmarks/jvm-results.json` and `benchmarks/node-results.json`.

## Caveats

Read the table as recorded data about two different runtimes, not as a
parity claim (full discussion in `docs/benchmarks.md`):

- **Warmup/samples**: 10 warmup + 25 measured samples per benchmark
  (8 + 21 for connection-merge/GC), inner repetitions batching
  sub-microsecond operations; medians are the primary figure.
- **Single run, no fork isolation**: one recorded run per side;
  benchmarks execute sequentially in a single JVM/Node process, so
  earlier benchmarks warm shared code paths and heap state carries
  over. Small ratios (roughly within ~1.2x) are within run-to-run
  noise until re-measured.
- **API-shape asymmetry**: Node `commitPayload` is full environment
  operation execution (OperationExecutor, publish queue, snapshot
  machinery); the Kotlin normalize+publish benchmarks call the
  normalizer + `store.publish` directly. `environment-execute-flat-1000`
  bounds the environment layer on the Kotlin side, but the two are not
  literally the same call stack. Node also runs `NODE_ENV=production`
  (dev invariants compiled out); the Kotlin runtime's checks always run.
- **Allocation is not comparable across sides**: JVM figures are exact
  benchmark-thread allocated bytes; Node figures are heap-used delta
  estimates (retained + uncollected garbage, can go negative). Compare
  allocation within a side only -- e.g. streaming vs tree decode above
  (3.19 MiB vs 5.02 MiB, -36.5%).
- **JDK 27 is non-LTS**: the JVM side ran on OpenJDK 27, not an LTS
  release (21/25) and not the JDK 21 used in CI, so absolute numbers
  may shift on supported JDKs; neither side predicts Android (ART)
  performance.

Kotlin/JVM is not faster everywhere: two recorded items are slower
than Node -- `connection-merge-existing0-page20` at 1.87x
(46.63 us vs 24.96 us; the initial client-connection creation path,
while larger existing-connection merges are 0.14x-0.79x) and
`notify-1-of-1000-subscribers` at 1.23x (1.19 us vs 970 ns; near the
noise floor per the single-run caveat above, and notifying 100 of 1000
is 0.51x).
