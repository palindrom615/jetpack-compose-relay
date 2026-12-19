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
5. Open a Pull Request against `main` and ensure GitHub Actions CI passes.
