#!/bin/sh
# Regenerate golden traces from official relay-runtime 21.0.1.
# Exact commands: npm ci && node generate-traces.js (in this directory).
set -eu
cd "$(dirname "$0")"
npm ci
node generate-traces.js
