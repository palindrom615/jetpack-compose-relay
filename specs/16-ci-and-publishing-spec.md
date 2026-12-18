# Specification 16: CI & Maven Publishing

## 1. GitHub Actions CI (`.github/workflows/ci.yml`)

- Triggers on `push` to `main` and `pull_request`.
- Runs `./gradlew check --no-configuration-cache` on `ubuntu-latest` with JDK 21.

## 2. Maven Publishing (`maven-publish`)

- Applied to all library modules (`:relay-runtime`, `:relay-compose`, `:relay-compiler-adapter`, `:relay-gradle-plugin`).
- Verified locally with `./gradlew publishToMavenLocal`.
