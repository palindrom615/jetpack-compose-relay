# Benchmark results (parity item 27)

Recorded run, 2026-12-19. Design, fixture definitions, and caveats:
`docs/benchmarks.md`. Raw data: `benchmarks/results-jvm.json`,
`benchmarks/results-node.json` (regenerate the comparison table with
`node tools/benchmarks-node/compare.js benchmarks/results-jvm.json benchmarks/results-node.json`).

## Environment

- Machine: shared Linux VM, AMD EPYC 9D25 host CPU, 4 vCPUs visible
  (shared/throttled), 8 GiB RAM, Linux 7.0.0-58-generic x86_64.
  This is a noisy shared environment, not a quiet benchmark machine:
  several p95 values show interference spikes (e.g.
  `publish-nochange-1000` JVM median 708 us vs min 240 us, and an
  earlier identical run recorded a 243 us median for it). Medians are
  the primary figure; treat small differences as noise and re-run on
  dedicated hardware before drawing conclusions.
- JVM: Temurin OpenJDK 21.0.13.1 (64-Bit Server VM), Kotlin 2.1.20,
  `-Xms512m -Xmx1g`. Code at commit `2016e40` plus this benchmark
  suite (runtime sources unchanged).
- Node: v24.22.1 (V8 13.6.233.17-node.58), official relay-runtime
  21.0.1, `NODE_ENV=production`, `--expose-gc`.
- Both suites ran sequentially, full mode: 10 warmup samples + 25
  measured samples per benchmark (8 + 21 for connection-merge and GC),
  inner repetitions as listed per row. Identical fixture payloads,
  ids, and selection shapes on both sides.

Exact commands (paths are this environment's tool locations; see
`benchmarks/README.md` for the general form):

```bash
JAVA_HOME=~/workspace/.tools/jdk21 \
KOTLINC=~/workspace/.tools/kotlinc/bin/kotlinc \
RELAY_BENCH_JARS=~/workspace/.tools/jars \
  ./benchmarks/run-jvm.sh --json=benchmarks/results-jvm.json

node --expose-gc tools/benchmarks-node/bench.js \
  --json=benchmarks/results-node.json
```

## Comparison (medians)

Ratio is Kotlin/JVM median divided by Node relay-runtime median for the
same fixture. Below 1 means the Kotlin/JVM side was faster in this
recorded run. This compares two different runtimes and slightly
different API shapes (see `docs/benchmarks.md`); it is recorded data,
not a performance-parity claim.

| Benchmark | Kotlin/JVM median | Node relay-runtime median | Ratio (Kotlin/Node) | Kotlin ns/record | Node ns/record |
|---|---:|---:|---:|---:|---:|
| `normalize-publish-flat-10` | 19.75 us | 73.12 us | 0.27x | 1795.6 | 6647.0 |
| `normalize-publish-flat-100` | 67.05 us | 535.34 us | 0.13x | 663.9 | 5300.4 |
| `normalize-publish-flat-1000` | 684.54 us | 5.201 ms | 0.13x | 683.9 | 5195.7 |
| `normalize-publish-flat-10000` | 8.101 ms | 56.463 ms | 0.14x | 810.0 | 5645.8 |
| `normalize-publish-nested-feed-100` | 485.89 us | 2.913 ms | 0.17x | 672.0 | 4028.9 |
| `normalize-publish-argument-heavy` | 303.15 us | 1.158 ms | 0.26x | 5944.1 | 22712.5 |
| `json-decode-normalize-publish-1000` | 4.372 ms | 6.271 ms | 0.70x | 4367.3 | 6265.2 |
| `fragment-read-small` | 458 ns | 997 ns | 0.46x | 228.9 | 498.6 |
| `fragment-read-large-1000` | 314.36 us | 492.30 us | 0.64x | 314.0 | 491.8 |
| `fragment-read-argument-heavy` | 256.31 us | 551.06 us | 0.47x | 5025.7 | 10805.1 |
| `publish-nochange-1000` | 708.08 us | 2.140 ms | 0.33x | 707.4 | 2137.7 |
| `publish-onefield-in-1000` | 267.77 us | 2.148 ms | 0.12x | 267.5 | 2145.8 |
| `publish-single-record` | 1.87 us | 2.86 us | 0.66x | 1874.3 | 2857.3 |
| `notify-1-of-1000-subscribers` | 3.36 us | 2.91 us | 1.16x | 3360.5 | 2906.1 |
| `notify-100-of-1000-subscribers` | 90.55 us | 289.14 us | 0.31x | 905.5 | 2891.4 |
| `optimistic-lookup` | 299 ns | 800 ns | 0.37x | 299.2 | 799.6 |
| `optimistic-apply-dispose` | 2.78 us | 8.03 us | 0.35x | 2779.7 | 8033.0 |
| `connection-merge-existing0-page20` | 64.05 us | 105.91 us | 0.60x | 1489.4 | 2463.0 |
| `connection-merge-existing0-page100` | 244.11 us | 442.21 us | 0.55x | 1202.5 | 2178.4 |
| `connection-merge-existing100-page20` | 96.07 us | 221.15 us | 0.43x | 392.1 | 902.7 |
| `connection-merge-existing100-page100` | 228.23 us | 554.03 us | 0.41x | 563.5 | 1368.0 |
| `connection-merge-existing1000-page20` | 149.84 us | 1.540 ms | 0.10x | 73.3 | 752.8 |
| `connection-merge-existing1000-page100` | 214.35 us | 1.714 ms | 0.13x | 97.2 | 777.3 |
| `connection-merge-existing10000-page20` | 1.088 ms | 19.342 ms | 0.06x | 54.3 | 965.0 |
| `connection-merge-existing10000-page100` | 1.104 ms | 18.130 ms | 0.06x | 54.7 | 897.3 |
| `gc-retained-10000` | 1.019 ms | 2.542 ms | 0.40x | 101.9 | 254.1 |
| `gc-unretained-10000` | 565.80 us | 1.324 ms | 0.43x | 56.6 | 132.4 |

Kotlin/JVM only (no Node counterpart): environment-execute-flat-1000, incremental-chunk-on-10000-store

Node only (no Kotlin/JVM counterpart): normalize-publish-official-feed-100

## Kotlin/JVM detail

Allocation is the benchmark thread's allocated bytes per operation
(`ThreadMXBean`), except `environment-execute-flat-1000`, where
normalization runs on `Dispatchers.Default` and allocation is reported
as n/a. GC is collection count/time over the measured phase.

| Benchmark | Records | Fields | Samples x inner | Median/op | p95/op | Min/op | Median ns/record | Median ns/field | Alloc/op | GC (count/ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `normalize-publish-flat-10` | 11 | 82 | 25x500 | 19.75 us | 120.03 us | 9.86 us | 1795.6 | 240.9 | 19.5 KiB | 1/1 |
| `normalize-publish-flat-100` | 101 | 802 | 25x100 | 67.05 us | 468.07 us | 64.88 us | 663.9 | 83.6 | 173.7 KiB | 1/3 |
| `normalize-publish-flat-1000` | 1001 | 8002 | 25x20 | 684.54 us | 786.94 us | 669.81 us | 683.9 | 85.5 | 1.66 MiB | 2/3 |
| `normalize-publish-flat-10000` | 10001 | 80002 | 25x3 | 8.101 ms | 11.848 ms | 7.896 ms | 810.0 | 101.3 | 16.44 MiB | 4/33 |
| `normalize-publish-nested-feed-100` | 723 | 2988 | 25x20 | 485.89 us | 1.791 ms | 461.35 us | 672.0 | 162.6 | 909.3 KiB | 1/3 |
| `normalize-publish-argument-heavy` | 51 | 602 | 25x50 | 303.15 us | 1.750 ms | 295.87 us | 5944.1 | 503.6 | 674.2 KiB | 2/3 |
| `json-decode-normalize-publish-1000` | 1001 | 8002 | 25x10 | 4.372 ms | 4.678 ms | 4.330 ms | 4367.3 | 546.3 | 5.45 MiB | 4/9 |
| `environment-execute-flat-1000` | 1001 | 8002 | 25x10 | 1.051 ms | 1.892 ms | 894.79 us | 1050.1 | 131.4 | n/a | 1/2 |
| `fragment-read-small` | 2 | 6 | 25x2000 | 458 ns | 1.02 us | 375 ns | 228.9 | 76.3 | 924 B | 0/0 |
| `fragment-read-large-1000` | 1001 | 8002 | 25x50 | 314.36 us | 397.57 us | 306.85 us | 314.0 | 39.3 | 504.8 KiB | 2/4 |
| `fragment-read-argument-heavy` | 51 | 602 | 25x100 | 256.31 us | 1.449 ms | 253.98 us | 5025.7 | 425.8 | 601.7 KiB | 3/5 |
| `publish-nochange-1000` | 1001 | 8002 | 25x20 | 708.08 us | 2.391 ms | 239.71 us | 707.4 | 88.5 | 107.7 KiB | 0/0 |
| `publish-onefield-in-1000` | 1001 | 8002 | 25x20 | 267.77 us | 296.73 us | 262.41 us | 267.5 | 33.5 | 71.4 KiB | 0/0 |
| `publish-single-record` | 1 | 1 | 25x500 | 1.87 us | 1.93 us | 1.84 us | 1874.3 | 1874.3 | 984 B | 0/0 |
| `notify-1-of-1000-subscribers` | 1 | 1 | 25x200 | 3.36 us | 4.90 us | 3.14 us | 3360.5 | 3360.5 | 2.3 KiB | 0/0 |
| `notify-100-of-1000-subscribers` | 100 | 100 | 25x50 | 90.55 us | 1.073 ms | 86.72 us | 905.5 | 905.5 | 125.5 KiB | 0/0 |
| `optimistic-lookup` | 1 | 3 | 25x2000 | 299 ns | 332 ns | 267 ns | 299.2 | 99.7 | 616 B | 0/0 |
| `optimistic-apply-dispose` | 1 | 1 | 25x500 | 2.78 us | 7.49 us | 2.40 us | 2779.7 | 2779.7 | 1.8 KiB | 0/0 |
| `connection-merge-existing0-page20` | 43 | 150 | 21x1 | 64.05 us | 482.91 us | 55.90 us | 1489.4 | 427.0 | 36.7 KiB | 0/0 |
| `connection-merge-existing0-page100` | 203 | 710 | 21x1 | 244.11 us | 336.56 us | 226.57 us | 1202.5 | 343.8 | 167.5 KiB | 0/0 |
| `connection-merge-existing100-page20` | 245 | 860 | 21x1 | 96.07 us | 115.08 us | 89.85 us | 392.1 | 111.7 | 42.3 KiB | 0/0 |
| `connection-merge-existing100-page100` | 405 | 1420 | 21x1 | 228.23 us | 300.11 us | 114.70 us | 563.5 | 160.7 | 170.4 KiB | 0/0 |
| `connection-merge-existing1000-page20` | 2045 | 7160 | 21x1 | 149.84 us | 199.52 us | 123.77 us | 73.3 | 20.9 | 107.5 KiB | 0/0 |
| `connection-merge-existing1000-page100` | 2205 | 7720 | 21x1 | 214.35 us | 316.81 us | 188.46 us | 97.2 | 27.8 | 230.4 KiB | 0/0 |
| `connection-merge-existing10000-page20` | 20045 | 70160 | 21x1 | 1.088 ms | 1.219 ms | 1.039 ms | 54.3 | 15.5 | 755.5 KiB | 0/0 |
| `connection-merge-existing10000-page100` | 20205 | 70720 | 21x1 | 1.104 ms | 1.158 ms | 1.054 ms | 54.7 | 15.6 | 874.6 KiB | 0/0 |
| `incremental-chunk-on-10000-store` | 10002 | 2 | 25x50 | 22.97 us | 71.21 us | 15.28 us | 2.3 | 11486.2 | 5.0 KiB | 0/0 |
| `gc-retained-10000` | 10001 | 80002 | 21x5 | 1.019 ms | 1.066 ms | 991.58 us | 101.9 | 12.7 | 1.26 MiB | 0/0 |
| `gc-unretained-10000` | 10001 | 80002 | 21x1 | 565.80 us | 950.91 us | 527.94 us | 56.6 | 7.1 | 620.5 KiB | 1/11 |

## Node relay-runtime detail

Allocation is a crude heap-used delta estimate (retained plus
not-yet-collected garbage; can shrink and report n/a). It is not
comparable to the JVM allocation column.

| Benchmark | Records | Fields | Samples x inner | Median/op | p95/op | Min/op | Median ns/record | Median ns/field | Alloc/op (heap delta est.) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `normalize-publish-flat-10` | 11 | 82 | 25x500 | 73.12 us | 108.49 us | 66.95 us | 6647.0 | 891.7 | 10.9 KiB |
| `normalize-publish-flat-100` | 101 | 802 | 25x100 | 535.34 us | 627.47 us | 522.38 us | 5300.4 | 667.5 | 28.7 KiB |
| `normalize-publish-flat-1000` | 1001 | 8002 | 25x20 | 5.201 ms | 6.563 ms | 5.026 ms | 5195.7 | 650.0 | 200.7 KiB |
| `normalize-publish-flat-10000` | 10001 | 80002 | 25x3 | 56.463 ms | 61.407 ms | 53.935 ms | 5645.8 | 705.8 | 2.28 MiB |
| `normalize-publish-nested-feed-100` | 723 | 2988 | 25x20 | 2.913 ms | 3.708 ms | 2.855 ms | 4028.9 | 974.9 | 230.5 KiB |
| `normalize-publish-argument-heavy` | 51 | 602 | 25x50 | 1.158 ms | 1.219 ms | 1.112 ms | 22712.5 | 1924.2 | 20.5 KiB |
| `normalize-publish-official-feed-100` | 325 | 1378 | 25x20 | 1.255 ms | 1.733 ms | 1.217 ms | 3860.5 | 910.5 | 127.8 KiB |
| `json-decode-normalize-publish-1000` | 1001 | 8002 | 25x10 | 6.271 ms | 7.555 ms | 6.206 ms | 6265.2 | 783.7 | 489.0 KiB |
| `fragment-read-small` | 2 | 6 | 25x2000 | 997 ns | 1.26 us | 978 ns | 498.6 | 166.2 | 793 B |
| `fragment-read-large-1000` | 1001 | 8002 | 25x50 | 492.30 us | 512.21 us | 486.36 us | 491.8 | 61.5 | 37.8 KiB |
| `fragment-read-argument-heavy` | 51 | 602 | 25x100 | 551.06 us | 635.50 us | 545.50 us | 10805.1 | 915.4 | 695 B |
| `publish-nochange-1000` | 1001 | 8002 | 25x20 | 2.140 ms | 3.000 ms | 2.123 ms | 2137.7 | 267.4 | 6.2 KiB |
| `publish-onefield-in-1000` | 1001 | 8002 | 25x20 | 2.148 ms | 2.261 ms | 2.125 ms | 2145.8 | 268.4 | 8.8 KiB |
| `publish-single-record` | 1 | 1 | 25x500 | 2.86 us | 3.07 us | 2.79 us | 2857.3 | 2857.3 | 2.8 KiB |
| `notify-1-of-1000-subscribers` | 1 | 1 | 25x200 | 2.91 us | 3.27 us | 2.80 us | 2906.1 | 2906.1 | 2.8 KiB |
| `notify-100-of-1000-subscribers` | 100 | 100 | 25x50 | 289.14 us | 296.37 us | 286.39 us | 2891.4 | 2891.4 | 52.3 KiB |
| `optimistic-lookup` | 1 | 3 | 25x2000 | 800 ns | 1.42 us | 778 ns | 799.6 | 266.5 | 737 B |
| `optimistic-apply-dispose` | 1 | 1 | 25x500 | 8.03 us | 9.48 us | 6.80 us | 8033.0 | 8033.0 | 2.7 KiB |
| `connection-merge-existing0-page20` | 43 | 150 | 21x1 | 105.91 us | 206.84 us | 102.31 us | 2463.0 | 706.1 | 33.1 KiB |
| `connection-merge-existing0-page100` | 203 | 710 | 21x1 | 442.21 us | 501.41 us | 398.47 us | 2178.4 | 622.8 | 125.7 KiB |
| `connection-merge-existing100-page20` | 245 | 860 | 21x1 | 221.15 us | 380.44 us | 196.35 us | 902.7 | 257.2 | 108.8 KiB |
| `connection-merge-existing100-page100` | 405 | 1420 | 21x1 | 554.03 us | 793.90 us | 500.04 us | 1368.0 | 390.2 | 159.1 KiB |
| `connection-merge-existing1000-page20` | 2045 | 7160 | 21x1 | 1.540 ms | 1.782 ms | 1.421 ms | 752.8 | 215.0 | 795.8 KiB |
| `connection-merge-existing1000-page100` | 2205 | 7720 | 21x1 | 1.714 ms | 2.285 ms | 1.626 ms | 777.3 | 222.0 | 712.0 KiB |
| `connection-merge-existing10000-page20` | 20045 | 70160 | 21x1 | 19.342 ms | 26.543 ms | 17.076 ms | 965.0 | 275.7 | 5.16 MiB |
| `connection-merge-existing10000-page100` | 20205 | 70720 | 21x1 | 18.130 ms | 22.853 ms | 17.482 ms | 897.3 | 256.4 | 5.17 MiB |
| `gc-retained-10000` | 10001 | 80002 | 21x5 | 2.542 ms | 3.372 ms | 2.497 ms | 254.1 | 31.8 | 245.1 KiB |
| `gc-unretained-10000` | 10001 | 80002 | 21x1 | 1.324 ms | 2.143 ms | 1.251 ms | 132.4 | 16.6 | n/a (heap shrank) |

## Android

No device results: the `android-benchmark` module is a compile-checked
skeleton + plan only (no Android SDK/device in this environment, and
sample-app has no Android target yet). See `android-benchmark/README.md`.
