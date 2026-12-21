# Contributing to `jetpack-compose-relay`

This repository is developed using **Spec-Driven Development (SDD)**.

## Workflow

1. Add or update a specification in `specs/` before changing public behavior.
2. Implement the feature in the relevant module (`:relay-runtime`, `:relay-compose`, `:relay-network-okhttp`, `:relay-compiler-adapter`, `:relay-gradle-plugin`, `:sample-app`, `:benchmarks`; `:android-benchmark` is opt-in).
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
   Timing on the Muse VM (1.5 CPU): cold full ~7min (kotlinc
   compiles dominate), warm full ~1m52s thanks to a source-hash
   compile cache in ~/.cache/relay-preflight (compiler-adapter tests
   invoking K2JVMCompiler are ~80s of the warm run), --changed
   single-module ~36s. Preflight compiles every module with kotlinc, runs the runtime /
   compiler-adapter (incl. golden-trace replay) / compose lifecycle /
   okhttp / gradle-plugin unit suites, diffs BCV api dumps for all
   modules against the committed `.api` files, checks api-dump
   ordering and `docs/api-surface.txt`, and verifies fixture/trace
   regeneration is byte-identical. It does NOT cover Gradle
   build/configuration, TestKit, configuration-cache reuse, compose
   ui-test suites, socket network tests, iOS compile/simulator,
   Android emulator/device, or publish dry-runs — those remain CI-only
   and must be named as unverified in any report.
5. Open a Pull Request against `main` and ensure GitHub Actions CI passes.
