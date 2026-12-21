# Contributing to `jetpack-compose-relay`

This repository is developed using **Spec-Driven Development (SDD)**.

## Workflow

1. Add or update a specification in `specs/` before changing public behavior.
2. Implement the feature in the relevant module (`:relay-runtime`, `:relay-compose`, `:relay-network-okhttp`, `:relay-gradle-plugin`, `:sample-app`, `:benchmarks`; `:android-benchmark` is opt-in).
3. Port or add tests covering the specification and edge cases.
4. Run the full verification suite:
   ```bash
   ./gradlew check publishToMavenLocal --no-configuration-cache
   ```
   In environments where Gradle cannot resolve dependencies (e.g. the
   Muse VM), run the preflight gate instead — it must pass before
   every push:
   ```bash
   tools/preflight.sh --changed  # fast gate before every push
   tools/preflight.sh            # full gate at loop end / pre-release
   ```
   Timing on the Muse VM (1.5 CPU): warm full ~3min thanks to a
   source-hash compile cache in ~/.cache/relay-preflight, --changed
   single-module ~36s. Preflight compiles every module with kotlinc
   (including the committed fork-generated fixture corpus and the
   sample generated demo), runs the runtime (incl. golden-trace
   replay and fork-artifact execution) / compose lifecycle / okhttp /
   gradle-plugin unit / sample demo suites, diffs BCV api dumps for
   all modules against the committed `.api` files, checks api-dump
   ordering and `docs/api-surface.txt`, and verifies fixture/trace
   regeneration is byte-identical (Kotlin fixture/sample regen only
   when `RELAY_COMPILER_BINARY` points at a fork binary; skipped with
   a notice otherwise). It does NOT cover Gradle
   build/configuration, TestKit, configuration-cache reuse, compose
   ui-test suites, socket network tests, iOS compile/simulator,
   Android emulator/device, or publish dry-runs — those remain CI-only
   and must be named as unverified in any report.
5. Open a Pull Request against `main` and ensure GitHub Actions CI passes.
