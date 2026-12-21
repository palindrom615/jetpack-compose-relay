#!/usr/bin/env bash
# Preflight gate: everything reproducible without Gradle, run BEFORE push.
#
# Why: Gradle cannot resolve dependencies in the Muse VM, so loops used
# ad-hoc kotlinc harnesses and CI kept catching what the harness missed
# (apiCheck dump mismatches, golden-trace regressions, compose test
# failures). This script codifies the harness + BCV api-dump diff +
# api-order/surface checks as one gate. It must pass before every push.
#
# Usage: tools/preflight.sh [--quick] [--changed]
#   --quick    skip fixture/trace regeneration byte-identity check
#   --changed  only test suites for modules changed vs origin/main
#              (all modules still compile, mostly cache hits; BCV and
#              api checks always run). relay-runtime changes run all.
# Timing (Muse VM, 1.5 CPU): cold full ~7min (kotlinc compiles
# dominate), warm full ~1m52s (compile cache hits; compiler-adapter
# tests invoking K2JVMCompiler are ~80s of it), --changed single
# module ~36s. Parallel suites were tried and removed: on 1.5 CPU
# they were slower and flaked a timing-sensitive test.
#
# Toolchain: uses $RELAY_TOOLS (default ~/workspace/.tools) for
# jdk21/kotlinc/jars when present; missing jars are downloaded from
# Maven Central into $RELAY_TOOLS/jars. Set RELAY_TOOLS to relocate.
#
# Still CI-only (listed again in the footer): Gradle build/config,
# TestKit, configuration-cache reuse, iOS compile/simulator, Android
# emulator/device, publish dry-run.
set -uo pipefail
cd "$(dirname "$0")/.."
REPO="$PWD"
TOOLS="${RELAY_TOOLS:-$HOME/workspace/.tools}"
JARS="$TOOLS/jars"
mkdir -p "$JARS"
QUICK=0; [ "${1:-}" = "--quick" ] && QUICK=1

JAVA="$TOOLS/jdk21/bin/java"; [ -x "$JAVA" ] || JAVA="$(command -v java || true)"
KOTLINC="$TOOLS/kotlinc/bin/kotlinc"; [ -x "$KOTLINC" ] || KOTLINC="$(command -v kotlinc || true)"
if [ -z "${JAVA:-}" ] || [ -z "${KOTLINC:-}" ]; then
  echo "FAIL bootstrap: java/kotlinc not found (looked in $TOOLS and PATH)"; exit 2
fi
export JAVA_HOME="$(dirname "$(dirname "$JAVA")")"
STDLIB="$(dirname "$(dirname "$KOTLINC")")/lib/kotlin-stdlib.jar"
COMPOSE_PLUGIN="$(dirname "$(dirname "$KOTLINC")")/lib/compose-compiler-plugin.jar"

# --- jar bootstrap (Maven Central) -------------------------------------
fetch() { # file url
  [ -s "$JARS/$1" ] || { echo "  downloading $1"; curl -fsSL --max-time 120 -o "$JARS/$1" "$2" || return 1; }
}
M=https://repo1.maven.org/maven2
fetch kotlinx-coroutines-core-jvm-1.10.2.jar $M/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.10.2/kotlinx-coroutines-core-jvm-1.10.2.jar
fetch kotlinx-coroutines-test-jvm-1.10.2.jar $M/org/jetbrains/kotlinx/kotlinx-coroutines-test-jvm/1.10.2/kotlinx-coroutines-test-jvm-1.10.2.jar
fetch kotlinx-serialization-core-jvm-1.8.1.jar $M/org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/1.8.1/kotlinx-serialization-core-jvm-1.8.1.jar
fetch kotlinx-serialization-json-jvm-1.8.1.jar $M/org/jetbrains/kotlinx/kotlinx-serialization-json-jvm/1.8.1/kotlinx-serialization-json-jvm-1.8.1.jar
fetch annotations-13.0.jar $M/org/jetbrains/annotations/13.0/annotations-13.0.jar
fetch kotlin-test-2.1.20.jar $M/org/jetbrains/kotlin/kotlin-test/2.1.20/kotlin-test-2.1.20.jar
fetch kotlin-test-junit5-2.1.20.jar $M/org/jetbrains/kotlin/kotlin-test-junit5/2.1.20/kotlin-test-junit5-2.1.20.jar
fetch junit-platform-console-standalone-1.11.4.jar $M/org/junit/platform/junit-platform-console-standalone/1.11.4/junit-platform-console-standalone-1.11.4.jar
fetch okhttp-4.12.0.jar $M/com/squareup/okhttp3/okhttp/4.12.0/okhttp-4.12.0.jar
fetch okio-jvm-3.6.0.jar $M/com/squareup/okio/okio-jvm/3.6.0/okio-jvm-3.6.0.jar
fetch runtime-desktop-1.8.0.jar $M/org/jetbrains/compose/runtime/runtime-desktop/1.8.0/runtime-desktop-1.8.0.jar
fetch runtime-saveable-desktop-1.8.0.jar $M/org/jetbrains/compose/runtime/runtime-saveable-desktop/1.8.0/runtime-saveable-desktop-1.8.0.jar
fetch collection-jvm-1.4.5.jar $M/androidx/collection/collection-jvm/1.4.5/collection-jvm-1.4.5.jar
fetch annotation-jvm-1.9.1.jar $M/androidx/annotation/annotation-jvm/1.9.1/annotation-jvm-1.9.1.jar
fetch binary-compatibility-validator-0.17.0.jar $M/org/jetbrains/kotlinx/binary-compatibility-validator/0.17.0/binary-compatibility-validator-0.17.0.jar
fetch asm-9.7.1.jar $M/org/ow2/asm/asm/9.7.1/asm-9.7.1.jar
fetch asm-tree-9.7.1.jar $M/org/ow2/asm/asm-tree/9.7.1/asm-tree-9.7.1.jar
fetch kotlin-metadata-jvm-2.1.20.jar $M/org/jetbrains/kotlin/kotlin-metadata-jvm/2.1.20/kotlin-metadata-jvm-2.1.20.jar

BASE_CP="$JARS/kotlinx-coroutines-core-jvm-1.10.2.jar:$JARS/kotlinx-serialization-core-jvm-1.8.1.jar:$JARS/kotlinx-serialization-json-jvm-1.8.1.jar:$JARS/annotations-13.0.jar"
TEST_CP="$STDLIB:$JARS/kotlin-test-2.1.20.jar:$JARS/kotlin-test-junit5-2.1.20.jar:$JARS/kotlinx-coroutines-test-jvm-1.10.2.jar:$JARS/junit-platform-console-standalone-1.11.4.jar"
COMPOSE_CP="$JARS/runtime-desktop-1.8.0.jar:$JARS/runtime-saveable-desktop-1.8.0.jar:$JARS/collection-jvm-1.4.5.jar:$JARS/annotation-jvm-1.9.1.jar"
OKHTTP_CP="$JARS/okhttp-4.12.0.jar:$JARS/okio-jvm-3.6.0.jar"
BCV_CP="$JARS/binary-compatibility-validator-0.17.0.jar:$JARS/asm-9.7.1.jar:$JARS/asm-tree-9.7.1.jar:$JARS/kotlin-metadata-jvm-2.1.20.jar:$STDLIB"
GRADLE_LIB="$(ls -d "$TOOLS"/gradle-*/lib 2>/dev/null | head -1)"
GRADLE_CP=""; [ -n "$GRADLE_LIB" ] && GRADLE_CP="$(ls "$GRADLE_LIB"/*.jar "$GRADLE_LIB"/plugins/*.jar 2>/dev/null | paste -sd:)"

# Persistent work/cache dir: compiled classes are reused when the
# source hash is unchanged (see kc), so warm runs skip recompilation.
CACHE="${RELAY_PREFLIGHT_CACHE:-$HOME/.cache/relay-preflight}"
OUT="$CACHE/work"; mkdir -p "$OUT" "$CACHE/hashes"
FAILURES=()
step() { # name cmd...
  local name="$1"; shift
  if [ -n "${PREFLIGHT_ONLY:-}" ] && ! echo "$name" | grep -qE "$PREFLIGHT_ONLY"; then
    echo "SKIP $name (PREFLIGHT_ONLY)"; return 0
  fi
  local t0=$SECONDS
  echo "== $name"
  local logf="$OUT/step-$$.log"
  if "$@" >"$logf" 2>&1; then
    tail -5 "$logf" | sed 's/^/   /'
    echo "PASS $name ($((SECONDS-t0))s)"; return 0
  else
    tail -30 "$logf" | sed 's/^/   /'
    echo "FAIL $name ($((SECONDS-t0))s)"
    FAILURES+=("$name"); return 1
  fi
}
kc() { # kotlinc with source-hash compile cache; fail on error: lines
  local outdir="" prev="" a
  for a in "$@"; do [ "$prev" = "-d" ] && outdir="$a"; prev="$a"; done
  local key
  key="$(python3 - "$@" <<'PYEOF'
import hashlib, os, sys
h = hashlib.sha256()
for a in sys.argv[1:]:
    h.update(a.encode()); h.update(b"\0")
    if os.path.isfile(a):
        h.update(open(a, "rb").read())
    elif os.path.isdir(a):
        for root, _, files in os.walk(a):
            for f in sorted(files):
                if f.endswith(".class"):
                    fp = os.path.join(root, f)
                    h.update(fp.encode()); h.update(str(os.path.getsize(fp)).encode())
print(h.hexdigest())
PYEOF
)"
  local stamp="$CACHE/hashes/$key"; [ -n "${PREFLIGHT_DEBUG:-}" ] && echo "kc key=$key out=$outdir stamp=$([ -f "$stamp" ] && echo yes || echo no)"
  if [ -n "$outdir" ] && [ -f "$stamp" ] && [ -n "$(ls -A "$outdir" 2>/dev/null)" ]; then
    echo "  (compile cache hit: $outdir)"; return 0
  fi
  [ -n "$outdir" ] && rm -rf "$outdir" && mkdir -p "$outdir"
  local log; log="$("$KOTLINC" -jvm-target 17 "$@" 2>&1)" || { echo "$log" | grep -E 'error:' | head -20; return 1; }
  echo "$log" | grep -E 'error:' && return 1
  touch "$stamp"
}
junit() { # classpath scanDir [excludeRegex]
  local cp="$1" scan="$2" excl="${3:-}"
  local args=(execute --class-path "$cp" --scan-class-path "$scan" --details=summary)
  [ -n "$excl" ] && args+=(--exclude-classname "$excl")
  local out rc
  out="$("$JAVA" -cp "$cp:$JARS/junit-platform-console-standalone-1.11.4.jar" org.junit.platform.console.ConsoleLauncher "${args[@]}" 2>&1)"; rc=$?
  echo "$out" | grep -E 'tests (successful|failed|aborted)|FAILURE|AssertionError' | tail -12
  [ $rc -ne 0 ] && echo "$out" | sed -n '/Failures (/,$p' | head -80
  return $rc
}
srcs() { find "$@" -name '*.kt' 2>/dev/null; }

# --- compile modules ----------------------------------------------------
compile_runtime() {
  local common; common="$(srcs relay-runtime/src/commonMain | paste -sd,)"
  mkdir -p "$OUT/runtime-jvm" "$OUT/runtime-android"
  kc -Xmulti-platform -Xexpect-actual-classes -Xcommon-sources="$common" \
     -cp "$BASE_CP" -d "$OUT/runtime-jvm" \
     $(srcs relay-runtime/src/commonMain relay-runtime/src/jvmMain) &&
  kc -Xmulti-platform -Xexpect-actual-classes -Xcommon-sources="$common" \
     -cp "$BASE_CP" -d "$OUT/runtime-android" \
     $(srcs relay-runtime/src/commonMain relay-runtime/src/androidMain)
}
compile_compose() {
  mkdir -p "$OUT/compose"
  kc -Xplugin="$COMPOSE_PLUGIN" \
     -cp "$OUT/runtime-jvm:$BASE_CP:$COMPOSE_CP" -d "$OUT/compose" \
     $(srcs relay-compose/src/commonMain)
}
compile_adapter() {
  mkdir -p "$OUT/adapter"
  kc -cp "$OUT/runtime-jvm:$BASE_CP" -d "$OUT/adapter" \
     $(srcs relay-compiler-adapter/src/main)
}
compile_okhttp() {
  mkdir -p "$OUT/okhttp"
  kc -cp "$OUT/runtime-jvm:$BASE_CP:$OKHTTP_CP" -d "$OUT/okhttp" \
     $(srcs relay-network-okhttp/src/jvmAndroidMain)
}
compile_gradle_plugin() {
  [ -n "$GRADLE_LIB" ] || { echo "no gradle lib under $TOOLS (TestKit/plugin compile is CI-only)"; return 1; }
  mkdir -p "$OUT/gradle-plugin"
  kc -cp "$OUT/adapter:$OUT/runtime-jvm:$BASE_CP:$GRADLE_CP" -d "$OUT/gradle-plugin" \
     $(srcs relay-gradle-plugin/src/main)
}

# --- test suites ---------------------------------------------------------
test_runtime() {
  mkdir -p "$OUT/runtime-test"
  local common; common="$(srcs relay-runtime/src/commonTest | paste -sd,)"
  kc -Xmulti-platform -Xexpect-actual-classes -Xcommon-sources="$common" \
     -cp "$OUT/runtime-jvm:$BASE_CP:$TEST_CP" -d "$OUT/runtime-test" \
     $(srcs relay-runtime/src/commonTest relay-runtime/src/jvmTest) &&
  junit "$OUT/runtime-test:$OUT/runtime-jvm:$BASE_CP:$TEST_CP" "$OUT/runtime-test" '.*HttpGraphQLNetworkTest'
}
test_compiler() { # includes golden-trace replay
  mkdir -p "$OUT/adapter-test"
  local kcompiler="$(dirname "$(dirname "$KOTLINC")")/lib/kotlin-compiler.jar"
  kc -cp "$OUT/adapter:$OUT/runtime-jvm:$BASE_CP:$TEST_CP:$kcompiler" -d "$OUT/adapter-test" \
     $(srcs relay-compiler-adapter/src/test) &&
  junit "$OUT/adapter-test:$OUT/adapter:$OUT/runtime-jvm:$BASE_CP:$TEST_CP:$kcompiler" \
        "$OUT/adapter-test" '.*RelayEndToEndIntegrationTest'
}
test_compose() {
  mkdir -p "$OUT/compose-test"
  kc -Xplugin="$COMPOSE_PLUGIN" \
     -cp "$OUT/compose:$OUT/runtime-jvm:$BASE_CP:$COMPOSE_CP:$TEST_CP" -d "$OUT/compose-test" \
     relay-compose/src/jvmTest/kotlin/io/relaykotlin/compose/ComposeLifecycleTest.kt \
     relay-compose/src/jvmTest/kotlin/io/relaykotlin/compose/QueryResultFoldTest.kt &&
  junit "$OUT/compose-test:$OUT/compose:$OUT/runtime-jvm:$BASE_CP:$COMPOSE_CP:$TEST_CP" "$OUT/compose-test"
}
test_okhttp() {
  mkdir -p "$OUT/okhttp-test"
  kc -Xfriend-paths="$OUT/okhttp" -cp "$OUT/okhttp:$OUT/runtime-jvm:$BASE_CP:$OKHTTP_CP:$TEST_CP" -d "$OUT/okhttp-test" \
     $(srcs relay-network-okhttp/src/jvmAndroidTest relay-network-okhttp/src/jvmTest) &&
  junit "$OUT/okhttp-test:$OUT/okhttp:$OUT/runtime-jvm:$BASE_CP:$OKHTTP_CP:$TEST_CP" "$OUT/okhttp-test" '.*OkHttpRelayNetworkTest'
}
test_gradle_plugin() { # unit tests only; TestKit suite is CI-only
  mkdir -p "$OUT/gradle-test"
  kc -Xfriend-paths="$OUT/gradle-plugin" -cp "$OUT/gradle-plugin:$OUT/adapter:$OUT/runtime-jvm:$BASE_CP:$TEST_CP:$GRADLE_CP" \
     -d "$OUT/gradle-test" \
     relay-gradle-plugin/src/test/kotlin/io/relaykotlin/gradle/RelayConfigParserTest.kt \
     relay-gradle-plugin/src/test/kotlin/io/relaykotlin/gradle/RelayTaskLogicTest.kt &&
  junit "$OUT/gradle-test:$OUT/gradle-plugin:$OUT/adapter:$OUT/runtime-jvm:$BASE_CP:$TEST_CP:$GRADLE_CP" "$OUT/gradle-test"
}

# --- api checks ----------------------------------------------------------
api_bcv() {
  mkdir -p "$OUT/apidump"
  "$JAVA_HOME/bin/javac" -cp "$BCV_CP" -d "$OUT/apidump" tools/preflight/ApiDump.java || return 1
  local rc=0 pair classes committed
  for pair in \
    "$OUT/runtime-jvm:relay-runtime/api/jvm/relay-runtime.api" \
    "$OUT/runtime-android:relay-runtime/api/android/relay-runtime.api" \
    "$OUT/compose:relay-compose/api/jvm/relay-compose.api" \
    "$OUT/compose:relay-compose/api/android/relay-compose.api" \
    "$OUT/adapter:relay-compiler-adapter/api/relay-compiler-adapter.api" \
    "$OUT/gradle-plugin:relay-gradle-plugin/api/relay-gradle-plugin.api" \
    "$OUT/okhttp:relay-network-okhttp/api/jvm/relay-network-okhttp.api" \
    "$OUT/okhttp:relay-network-okhttp/api/android/relay-network-okhttp.api"
  do
    classes="${pair%%:*}"; committed="${pair##*:}"
    "$JAVA" -cp "$OUT/apidump:$BCV_CP" ApiDump "$classes" "$OUT/generated.api" || return 1
    if ! diff -u "$committed" "$OUT/generated.api" > "$OUT/api.diff"; then
      echo "API DUMP MISMATCH: $committed (regenerate with apiDump in Gradle, or fix source)"
      head -40 "$OUT/api.diff"; rc=1
    fi
  done
  return $rc
}
api_order_surface() {
  python3 tools/check-api-order.py &&
  bash tools/api-dump.sh > "$OUT/api-surface.txt" &&
  diff -u docs/api-surface.txt "$OUT/api-surface.txt" | head -40
}
regen_identity() {
  local before after
  before="$(git status --porcelain -- tools/golden-traces tools/relay-compiler-fixtures | wc -l)"
  (cd tools/golden-traces && [ -d node_modules ] && node generate-traces.js >/dev/null) &&
  (cd tools/relay-compiler-fixtures && [ -x node_modules/.bin/relay-compiler ] && ./node_modules/.bin/relay-compiler >/dev/null) &&
  after="$(git status --porcelain -- tools/golden-traces tools/relay-compiler-fixtures | wc -l)"
  [ "$before" = "$after" ] || { git status --porcelain -- tools/golden-traces tools/relay-compiler-fixtures; return 1; }
}

# --changed: only suites for modules changed vs origin/main (+api checks).
# relay-runtime changes affect everything; docs/tools-only changes run
# just the api-order/surface step.
CHANGED=0; [ "${2:-}" = "--changed" ] || [ "${1:-}" = "--changed" ] && CHANGED=1
if [ "$CHANGED" = 1 ]; then
  DIFF="$(git diff --name-only origin/main 2>/dev/null; git ls-files --others --exclude-standard)"
  echo "changed files vs origin/main:"; echo "$DIFF" | sed 's/^/  /'
  if echo "$DIFF" | grep -q '^relay-runtime/'; then
    : # everything
  elif echo "$DIFF" | grep -qE '^(relay-compose|relay-compiler-adapter|relay-network-okhttp|relay-gradle-plugin)/'; then
    ONLY=""
    echo "$DIFF" | grep -q '^relay-compose/' && ONLY="$ONLY|test relay-compose"
    echo "$DIFF" | grep -q '^relay-compiler-adapter/' && ONLY="$ONLY|test relay-compiler-adapter"
    echo "$DIFF" | grep -q '^relay-network-okhttp/' && ONLY="$ONLY|test relay-network-okhttp"
    echo "$DIFF" | grep -q '^relay-gradle-plugin/' && ONLY="$ONLY|test relay-gradle-plugin"
    export PREFLIGHT_ONLY="compile|${ONLY#|}|BCV|api-order"
  else
    export PREFLIGHT_ONLY="api-order"
  fi
fi
step "compile relay-runtime (jvm+android)" compile_runtime
step "compile relay-compose" compile_compose
step "compile relay-compiler-adapter" compile_adapter
step "compile relay-network-okhttp" compile_okhttp
step "compile relay-gradle-plugin" compile_gradle_plugin
step "test relay-runtime (excl. socket HttpGraphQLNetworkTest)" test_runtime
step "test relay-compiler-adapter + golden-trace replay" test_compiler
step "test relay-compose lifecycle/fold (ui-test suites CI-only)" test_compose
step "test relay-network-okhttp (excl. socket test)" test_okhttp
step "test relay-gradle-plugin unit (TestKit CI-only)" test_gradle_plugin
step "BCV api dump diff (all modules)" api_bcv
step "api-order + api-surface diff" api_order_surface
[ "$QUICK" = 0 ] && step "fixture/trace regeneration byte-identical" regen_identity

echo
if [ "${#FAILURES[@]}" -eq 0 ]; then
  echo "PREFLIGHT PASS"
else
  echo "PREFLIGHT FAIL: ${FAILURES[*]}"
fi
cat <<'EOF'
CI-only, NOT covered by preflight: Gradle build/configuration,
TestKit, configuration-cache reuse, compose ui-test suites, socket
network tests, iOS compile/simulator tests, Android emulator/device,
publishToMavenLocal dry-run, plugin marker artifact.
EOF
[ "${#FAILURES[@]}" -eq 0 ]
