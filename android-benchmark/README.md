# Android benchmarks (plan + skeleton)

Macro/microbenchmark module skeleton for parity item 27. **Not yet built
or run**: the environment where it was added has no Android SDK, no
device/emulator, and cannot start a Gradle daemon. The Kotlin sources
were compile-checked with kotlinc against the real
`androidx.benchmark` 1.4.1 AAR classes (plus JUnit 4 and the compiled
`relay-runtime` classes); the Gradle build and any device run remain to
be done on a machine with the Android toolchain.

## What exists

- `src/androidTest/.../RelayStoreMicrobenchmark.kt` — on-device
  microbenchmarks (`benchmark-junit4` `BenchmarkRule.measureRepeated`)
  mirroring JVM fixtures: normalize+publish flat 100/1000, fragment read
  large 1000, publish single record.
- `src/androidTest/.../StartupMacrobenchmark.kt` — cold/warm startup
  macrobenchmarks (`benchmark-macro-junit4` `MacrobenchmarkRule`,
  `CompilationMode.Partial`, `StartupTimingMetric`).
- Opt-in Gradle wiring: the module is included only with
  `RELAY_ANDROID_BENCHMARK=1` (see `settings.gradle.kts`), so the
  default build needs no Android SDK for this module.

## Remaining wiring before first run

1. Give `sample-app` an Android target with an `applicationId`, then set
   `targetProjectPath = ":sample-app"` in `build.gradle.kts` (currently
   commented out) and `TARGET_PACKAGE` in `StartupMacrobenchmark.kt` to
   that applicationId.
2. Add `<profileable android:shell="true" tools:targetApi="q" />` to the
   sample app's release manifest so Macrobenchmark can profile a
   non-debuggable build.
3. Run on a **physical device** (emulator numbers are not meaningful),
   battery full, ideally with clocks locked per androidx.benchmark
   guidance:
   `RELAY_ANDROID_BENCHMARK=1 ./gradlew :android-benchmark:connectedBenchmarkAndroidTest`
4. Record device model, Android version, build type, and results in
   `benchmarks/results.md` next to the JVM/Node numbers. Do not compare
   device numbers directly with JVM numbers; ART, GC, and CPU differ.

## Planned additions

- Feed scroll macrobenchmark with `FrameTimingMetric` (needs stable
  test tags / UiAutomator selectors in the sample UI and a seeded
  1000-post store).
- Pagination load-next interaction macrobenchmark.
- Microbenchmarks for connection merge (existing 1000/page 20),
  optimistic lookup, and GC retained/unretained, mirroring the JVM
  fixture sizes where device memory allows.
- Baseline Profile generation rule for the startup path, once the
  sample app exists on Android.
