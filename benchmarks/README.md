# JVM benchmarks

Self-contained JMH-style benchmark suite for the Relay runtime (parity
item 27). No benchmark-framework dependency: see `BenchHarness.kt` for
why JMH/kotlinx-benchmark are not used and what the harness does and
does not guarantee. Design, fixture list, recorded results, and the
Node relay-runtime comparison live in `docs/benchmarks.md` and
`benchmarks/results.md`.

## Run

Without Gradle (kotlinc + JDK 17+):

```bash
JAVA_HOME=<jdk21> KOTLINC=<kotlinc> RELAY_BENCH_JARS=<dir-with-kotlinx-jars> \
  ./benchmarks/run-jvm.sh --json=benchmarks/jvm-results.json
```

With Gradle:

```bash
./gradlew :benchmarks:runBenchmarks
./gradlew :benchmarks:runBenchmarks -PbenchArgs="--quick --filter=flat"
```

Options: `--quick` (smoke run, not recorded results), `--filter=<regex>`,
`--json=<path>`, `--markdown=<path>`, `--list`.

Node comparison suite: `tools/benchmarks-node/` (`npm run bench` there,
or `node --expose-gc tools/benchmarks-node/bench.js`).
