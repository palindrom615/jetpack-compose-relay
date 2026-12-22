package io.github.palindrom615.relay.benchmarks.android

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import org.junit.Rule
import org.junit.Test

/**
 * Macrobenchmark skeleton (parity item 27): cold/warm startup of the
 * sample app, which is where Relay store initialization, first query
 * normalization, and first Compose composition show up end-to-end.
 *
 * Not yet run: no Android device/emulator was available when this module
 * was added, and sample-app has no Android target yet, so
 * [TARGET_PACKAGE] is a placeholder that must match the sample app's
 * applicationId once it exists. The target app's release manifest also
 * needs `<profileable android:shell="true" />` (see README.md).
 *
 * Planned additions once the sample app runs on Android (see
 * android-benchmark/README.md): feed scroll with FrameTimingMetric
 * (needs stable test tags / UiAutomator selectors in the sample UI),
 * pagination load-next interaction, and a Baseline Profile generation
 * rule for the startup path.
 */
class StartupMacrobenchmark {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun startupCold() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Partial(
            baselineProfileMode = BaselineProfileMode.Disable,
            warmupIterations = 1,
        ),
        startupMode = StartupMode.COLD,
        iterations = 5,
    ) {
        startActivityAndWait()
    }

    @Test
    fun startupWarm() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Partial(
            baselineProfileMode = BaselineProfileMode.Disable,
            warmupIterations = 1,
        ),
        startupMode = StartupMode.WARM,
        iterations = 5,
    ) {
        startActivityAndWait()
    }

    private companion object {
        // TODO(parity-27): replace with the sample app's applicationId
        // when sample-app gains an Android target.
        const val TARGET_PACKAGE = "io.github.palindrom615.relay.sample"
    }
}
