#!/usr/bin/env bash
# Regenerates the committed relay-compiler artifact fixtures in __generated__/
# using the official Meta relay-compiler, pinned to exactly 21.0.1
# (package.json + package-lock.json). Requires Node.js + npm.
#
# Exact commands run (from this directory):
#   npm ci
#   ./node_modules/.bin/relay-compiler
#
# Inputs:  schema.graphql, relay.config.json, src/*.js (graphql literals)
# Outputs: __generated__/*.graphql.js (committed; consumed by
#          relay-compiler-adapter tests and the golden-trace harness)
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p __generated__
npm ci
./node_modules/.bin/relay-compiler --version
./node_modules/.bin/relay-compiler
