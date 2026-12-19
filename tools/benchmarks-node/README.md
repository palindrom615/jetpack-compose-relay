# Node relay-runtime comparison benchmarks

Mirrors the JVM suite in `../../benchmarks` (same fixture payloads, ids,
field values, selection shapes, warmup/sample/inner counts) against the
official `relay-runtime` pinned at 21.0.1 — the same version the golden
traces use. Design and caveats: `docs/benchmarks.md`. Recorded results:
`benchmarks/results.md`.

## Run

```bash
node --expose-gc tools/benchmarks-node/bench.js \
  --json=benchmarks/results-node.json
```

`--expose-gc` enables an explicit GC before each benchmark's measured
phase. Options mirror the JVM suite: `--quick`, `--filter=<regex>`,
`--json=<path>`, `--markdown=<path>`, `--list`.

`relay-runtime` resolution: `./node_modules` first (`npm ci` in this
directory), falling back to `../golden-traces/node_modules`, which pins
the same 21.0.1.

Merge the two JSON outputs into a comparison table:

```bash
node tools/benchmarks-node/compare.js \
  benchmarks/results-jvm.json benchmarks/results-node.json
```
