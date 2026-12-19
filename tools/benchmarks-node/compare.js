'use strict';

/**
 * Merges JVM and Node benchmark JSON outputs into a comparison table.
 *
 *   node tools/benchmarks-node/compare.js \
 *     benchmarks/results-jvm.json benchmarks/results-node.json
 *
 * Ratio is Kotlin median / Node median for the same fixture: below 1
 * means the Kotlin/JVM side was faster in that recorded run, above 1
 * means the Node relay-runtime side was. See docs/benchmarks.md for why
 * this is recorded data about two different runtimes and API shapes,
 * not a parity claim.
 */

const fs = require('fs');

function formatDuration(ns) {
  if (ns < 1000) return `${ns.toFixed(0)} ns`;
  if (ns < 1e6) return `${(ns / 1000).toFixed(2)} us`;
  return `${(ns / 1e6).toFixed(3)} ms`;
}

function main() {
  const [jvmPath, nodePath] = process.argv.slice(2);
  if (!jvmPath || !nodePath) {
    console.error('usage: compare.js <results-jvm.json> <results-node.json>');
    process.exit(2);
  }
  const jvm = JSON.parse(fs.readFileSync(jvmPath, 'utf8'));
  const node = JSON.parse(fs.readFileSync(nodePath, 'utf8'));
  const nodeByName = new Map(node.results.map(r => [r.name, r]));
  const jvmNames = new Set(jvm.results.map(r => r.name));

  const lines = [
    '| Benchmark | Kotlin/JVM median | Node relay-runtime median | Ratio (Kotlin/Node) | ' +
      'Kotlin ns/record | Node ns/record |',
    '|---|---:|---:|---:|---:|---:|',
  ];
  for (const r of jvm.results) {
    const n = nodeByName.get(r.name);
    if (!n) continue;
    const perRecord = x => (x.records > 0 ? (x.medianNs / x.records).toFixed(1) : '-');
    lines.push(
      `| \`${r.name}\` | ${formatDuration(r.medianNs)} | ${formatDuration(n.medianNs)} | ` +
        `${(r.medianNs / n.medianNs).toFixed(2)}x | ${perRecord(r)} | ${perRecord(n)} |`,
    );
  }
  console.log(lines.join('\n'));

  const jvmOnly = jvm.results.filter(r => !nodeByName.has(r.name)).map(r => r.name);
  const nodeOnly = node.results.filter(r => !jvmNames.has(r.name)).map(r => r.name);
  if (jvmOnly.length > 0) {
    console.log(`\nKotlin/JVM only (no Node counterpart): ${jvmOnly.join(', ')}`);
  }
  if (nodeOnly.length > 0) {
    console.log(`\nNode only (no Kotlin/JVM counterpart): ${nodeOnly.join(', ')}`);
  }
}

main();
