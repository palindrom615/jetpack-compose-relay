# Specification 16: CI & Maven Publishing

## 1. GitHub Actions CI (`.github/workflows/ci.yml`)

- Triggers on `push` to `main` and `pull_request`.
- Runs `./gradlew check --no-configuration-cache` on `ubuntu-latest` with JDK 21.

## 2. Maven Publishing (vanniktech `maven.publish` 0.31.0)

- Applied in the root build to every subproject except `:sample-app`,
  `:benchmarks`, and `:android-benchmark` — i.e. the published modules are
  `:relay-runtime`, `:relay-compose`, `:relay-network-okhttp`,
  `:relay-compiler-adapter`, and `:relay-gradle-plugin`, under group
  `io.github.palindrom615.relay`, version `0.1.0`, to Maven Central
  (Sonatype Central Portal), signed only when a signing key is provided.
- `.github/workflows/release.yml` publishes on `v*` tags / manual dispatch
  via `./gradlew publishAndReleaseToMavenCentral`.
- Local check: `./gradlew publishToMavenLocal --no-configuration-cache`
  (requires a working Gradle daemon; not run in every environment — see
  `docs/parity-fix-loop.md` item 30 for what was actually verified).
