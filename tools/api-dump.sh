#!/bin/bash
# Public API surface dump (loop2 L2-6). explicitApi() strict mode was
# measured at 512 errors in relay-runtime alone; instead of a flag-day
# rewrite, the public surface is pinned by this dump and CI fails on
# unreviewed changes. Regenerate with: tools/api-dump.sh > docs/api-surface.txt
set -euo pipefail
cd "$(dirname "$0")/.."
for module in relay-runtime relay-compose relay-compiler-adapter relay-gradle-plugin relay-network-okhttp; do
  echo "== $module"
  find "$module/src" -path '*Main*' -name '*.kt' | sort | while read -r f; do
    grep -nE '^(public )?(class|object|interface|enum class|sealed (class|interface)|data class|value class|fun|val|var|typealias|annotation class|fun interface) ' "$f" \
      | sed -E "s|^|${f}:|" || true
  done
done
