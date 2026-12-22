#!/usr/bin/env bash
# Runs the JVM benchmark suite without Gradle: compiles relay-runtime
# (commonMain + jvmMain) and the benchmark sources with kotlinc, then runs
# the benchmark main class on the JDK. Extra arguments are passed through
# to the benchmark main (--quick, --filter=<regex>, --json=<path>,
# --markdown=<path>, --list).
#
# Environment overrides:
#   JAVA_HOME       JDK 17+ home (default: java/kotlinc from PATH)
#   KOTLINC         kotlinc executable (default: kotlinc)
#   RELAY_BENCH_JARS  directory containing kotlinx-coroutines-core-jvm,
#                     kotlinx-serialization-core-jvm and
#                     kotlinx-serialization-json-jvm jars
#                     (default: $REPO/../.tools/jars if present)
#   RELAY_BENCH_OUT   build output directory (default: /tmp/relay-benchmarks)
#   RELAY_BENCH_JVM_ARGS  JVM args (default: -Xms512m -Xmx1g)
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KOTLINC="${KOTLINC:-kotlinc}"
if [ -n "${JAVA_HOME:-}" ]; then
    JAVA="$JAVA_HOME/bin/java"
    export PATH="$JAVA_HOME/bin:$PATH"
else
    JAVA="java"
fi
JARS="${RELAY_BENCH_JARS:-}"
if [ -z "$JARS" ] && [ -d "$REPO/../.tools/jars" ]; then
    JARS="$REPO/../.tools/jars"
fi
OUT="${RELAY_BENCH_OUT:-/tmp/relay-benchmarks}"
JVM_ARGS="${RELAY_BENCH_JVM_ARGS:--Xms512m -Xmx1g}"

find_jar() {
    # $1 = jar name prefix, e.g. kotlinx-coroutines-core-jvm
    local found
    found="$(ls "$JARS"/$1-*.jar 2>/dev/null | sort | tail -1 || true)"
    if [ -z "$found" ]; then
        echo "error: $1 jar not found in RELAY_BENCH_JARS='$JARS'" >&2
        echo "set RELAY_BENCH_JARS to a directory containing the kotlinx jars" >&2
        exit 1
    fi
    echo "$found"
}

COROUTINES="$(find_jar kotlinx-coroutines-core-jvm)"
SER_CORE="$(find_jar kotlinx-serialization-core-jvm)"
SER_JSON="$(find_jar kotlinx-serialization-json-jvm)"
ANNOTATIONS="$(ls "$JARS"/annotations-*.jar 2>/dev/null | sort | tail -1 || true)"
CP="$COROUTINES:$SER_CORE:$SER_JSON"
[ -n "$ANNOTATIONS" ] && CP="$CP:$ANNOTATIONS"

rm -rf "$OUT"
mkdir -p "$OUT/runtime" "$OUT/benchmarks"

COMMON="$(find "$REPO/relay-runtime/src/commonMain" -name '*.kt' | paste -sd,)"
# shellcheck disable=SC2046
"$KOTLINC" -Xmulti-platform -Xexpect-actual-classes -Xcommon-sources="$COMMON" \
    -cp "$CP" -d "$OUT/runtime" \
    $(find "$REPO/relay-runtime/src/commonMain" "$REPO/relay-runtime/src/jvmMain" -name '*.kt')

# shellcheck disable=SC2046
"$KOTLINC" -cp "$OUT/runtime:$CP" -d "$OUT/benchmarks" \
    $(find "$REPO/benchmarks/src/main" -name '*.kt')

STDLIB="$(dirname "$(command -v "$KOTLINC")")/../lib/kotlin-stdlib.jar"
# shellcheck disable=SC2086
exec "$JAVA" $JVM_ARGS -cp "$OUT/benchmarks:$OUT/runtime:$CP:$STDLIB" \
    io.github.palindrom615.relay.benchmarks.JvmBenchmarksKt "$@"
