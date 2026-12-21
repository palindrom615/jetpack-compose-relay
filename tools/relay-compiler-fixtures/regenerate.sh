#!/usr/bin/env bash
# Regenerates the committed relay-compiler artifact fixtures:
#
# - __generated__/*.graphql.js with the official Meta relay-compiler,
#   pinned to exactly 21.0.1 (package.json + package-lock.json).
#   These feed the golden-trace harness (relay-runtime JS executes
#   them) and must stay official-compiler output.
# - __generated_kotlin__/*.graphql.kt (+ RelaySchemaTypes.kt) with
#   the Kotlin Relay compiler fork (language: "kotlin",
#   relay.config.kotlin.json). Uses $RELAY_COMPILER_BINARY when set
#   (a locally built fork binary: relay-fork `cd compiler && cargo
#   build -p relay`, then compiler/target/debug/relay), else
#   npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.1 (requires
#   that npm package to be published).
#
# Requires Node.js + npm. Re-running with unchanged inputs produces
# byte-identical artifacts in both directories.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p __generated__ __generated_kotlin__
npm ci
./node_modules/.bin/relay-compiler --version
./node_modules/.bin/relay-compiler
if [ -n "${RELAY_COMPILER_BINARY:-}" ]; then
  "$RELAY_COMPILER_BINARY" relay.config.kotlin.json
else
  npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.1 relay.config.kotlin.json
fi
