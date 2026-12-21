#!/bin/bash
# Verifies the Gradle plugin marker artifact after a publishToMavenLocal
# dry-run (loop8). Consumers apply the plugin as
#   plugins { id("io.github.palindrom615.relay") version "..." }
# which resolves the marker artifact
#   io.github.palindrom615.relay:io.github.palindrom615.relay.gradle.plugin:<version>
# from pluginManagement repositories; that marker must exist in the
# published set and must depend on the implementation artifact
#   io.github.palindrom615.relay:relay-gradle-plugin:<version>
# A dry-run that only checks "publishToMavenLocal succeeded" would not
# notice a missing/mis-coordinated marker, and the plugin would be
# unresolvable from Maven Central even though every library artifact
# published fine.
set -euo pipefail

M2="${MAVEN_LOCAL_REPO:-$HOME/.m2/repository}"
MARKER_DIR="$M2/io/github/palindrom615/relay/io.github.palindrom615.relay.gradle.plugin"
IMPL_DIR="$M2/io/github/palindrom615/relay/relay-gradle-plugin"

fail() { echo "verify-plugin-marker: $*" >&2; exit 1; }

[ -d "$MARKER_DIR" ] || fail "plugin marker not published: $MARKER_DIR missing"
[ -d "$IMPL_DIR" ] || fail "plugin implementation not published: $IMPL_DIR missing"

# Newest version directory wins (dry-runs may leave older versions).
marker_pom="$(ls -t "$MARKER_DIR"/*/*.pom 2>/dev/null | head -1 || true)"
[ -n "$marker_pom" ] || fail "no marker POM under $MARKER_DIR"
version="$(basename "$(dirname "$marker_pom")")"

impl_jar="$IMPL_DIR/$version/relay-gradle-plugin-$version.jar"
[ -f "$impl_jar" ] || fail "implementation jar missing: $impl_jar"

# The marker POM must depend on the implementation coordinates.
grep -q "<groupId>io.github.palindrom615.relay</groupId>" "$marker_pom" \
  || fail "marker POM $marker_pom does not depend on io.github.palindrom615.relay"
grep -q "<artifactId>relay-gradle-plugin</artifactId>" "$marker_pom" \
  || fail "marker POM $marker_pom does not depend on relay-gradle-plugin"
grep -q "<version>$version</version>" "$marker_pom" \
  || fail "marker POM $marker_pom does not depend on version $version"

# The implementation jar must carry the plugin descriptor.
if command -v jar >/dev/null 2>&1; then
  jar tf "$impl_jar" | grep -q "META-INF/gradle-plugins/io.github.palindrom615.relay.properties" \
    || fail "$impl_jar lacks META-INF/gradle-plugins/io.github.palindrom615.relay.properties"
elif command -v unzip >/dev/null 2>&1; then
  unzip -l "$impl_jar" | grep -q "META-INF/gradle-plugins/io.github.palindrom615.relay.properties" \
    || fail "$impl_jar lacks META-INF/gradle-plugins/io.github.palindrom615.relay.properties"
else
  fail "neither jar nor unzip available to inspect $impl_jar"
fi

echo "verify-plugin-marker: OK io.github.palindrom615.relay:io.github.palindrom615.relay.gradle.plugin:$version -> io.github.palindrom615.relay:relay-gradle-plugin:$version"
