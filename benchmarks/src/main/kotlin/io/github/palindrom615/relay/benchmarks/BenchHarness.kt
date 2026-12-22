package io.github.palindrom615.relay.benchmarks

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import java.util.Locale
import kotlin.math.ceil

/**
 * Self-contained JMH-style benchmark harness (parity item 27).
 *
 * Why not JMH / kotlinx-benchmark: both need either annotation processing
 * (kapt + generated benchmark classes) or a Gradle plugin, and this
 * repository's verification environment cannot start a Gradle daemon, so a
 * JMH suite could not be executed or verified here at all. This harness has
 * zero dependencies beyond the JDK, runs identically from the kotlinc script
 * (`benchmarks/run-jvm.sh`) and from the Gradle `runBenchmarks` JavaExec
 * task, and implements the parts of JMH that matter for these fixtures:
 *
 * - warmup samples before measurement (JIT compilation, inline caches),
 * - many measured samples with median (p50) / p95 / min / mean reporting,
 * - inner repetitions per sample so sub-microsecond operations are timed
 *   in batches instead of one `nanoTime` pair per operation,
 * - a blackhole-style sink: every operation returns a checksum derived
 *   from its result, accumulated into a volatile sink that is printed, so
 *   the JIT cannot dead-code-eliminate the measured work,
 * - per-operation allocation estimate from
 *   [ThreadMXBean.getThreadAllocatedBytes] (bytes allocated by the
 *   benchmark thread during the sample, divided by inner repetitions;
 *   includes everything the operation allocates, retained or not),
 * - GC collection count/time deltas over the measured phase from
 *   `GarbageCollectorMXBean`s.
 *
 * Known limitations versus JMH, stated plainly: all benchmarks run
 * sequentially in one JVM process (no per-benchmark fork isolation, so
 * earlier benchmarks warm shared code paths and heap state carries over),
 * there is no separate compiler-blackhole intrinsic, and allocation is a
 * thread total rather than a per-object profile. Treat the numbers as
 * regression-tracking and order-of-magnitude data, not as a substitute
 * for a forked JMH run on a quiet machine.
 */
class BenchSpec(
    val name: String,
    /** Records in the fixture (normalized record count where applicable). */
    val records: Int,
    /** Fields in the fixture (sum of record field counts where applicable). */
    val fields: Int,
    val warmupSamples: Int,
    val samples: Int,
    /** Operations executed inside one timed sample. */
    val innerReps: Int,
    /**
     * Called once per sample, outside the timed region. Returns the
     * operation to time; the operation returns a checksum. Read-only
     * benchmarks return a lambda over prebuilt state; destructive
     * benchmarks (GC sweep, connection merge) build fresh state here and
     * use `innerReps = 1`.
     */
    /**
     * False when the operation allocates on other threads (e.g. the
     * environment's normalization dispatcher), so the benchmark-thread
     * allocation total would under-report; reported as n/a instead.
     */
    val allocMeaningful: Boolean = true,
    val setup: () -> () -> Long,
)

data class BenchResult(
    val name: String,
    val records: Int,
    val fields: Int,
    val samples: Int,
    val innerReps: Int,
    val medianNs: Double,
    val p95Ns: Double,
    val minNs: Double,
    val meanNs: Double,
    val allocBytesPerOp: Double,
    val gcCount: Long,
    val gcTimeMs: Long,
    val checksum: Long,
)

object Blackhole {
    @Volatile
    var sink: Long = 0

    fun consume(value: Long) {
        sink = sink * 31 + value
    }

    /** Retains the most recent setup product so its state cannot be
     *  scalar-replaced away when the operation only mutates it. */
    @Volatile
    var retained: Any? = null
}

private val threadMxBean: ThreadMXBean? =
    (ManagementFactory.getThreadMXBean() as? ThreadMXBean)?.takeIf {
        it.isThreadAllocatedMemorySupported
    }?.also { it.isThreadAllocatedMemoryEnabled = true }

private fun allocatedBytes(): Long =
    threadMxBean?.getThreadAllocatedBytes(Thread.currentThread().threadId()) ?: -1L

private fun gcTotals(): Pair<Long, Long> {
    var count = 0L
    var time = 0L
    for (bean in ManagementFactory.getGarbageCollectorMXBeans()) {
        if (bean.collectionCount > 0) count += bean.collectionCount
        if (bean.collectionTime > 0) time += bean.collectionTime
    }
    return count to time
}

fun runBench(spec: BenchSpec, quick: Boolean = false): BenchResult {
    val warmup = if (quick) minOf(2, spec.warmupSamples) else spec.warmupSamples
    val samples = if (quick) minOf(5, spec.samples) else spec.samples
    val inner = if (quick) maxOf(1, spec.innerReps / 10) else spec.innerReps

    repeat(warmup) {
        val op = spec.setup()
        Blackhole.retained = op
        var sum = 0L
        repeat(inner) { sum += op() }
        Blackhole.consume(sum)
    }

    // Settle the heap so measured samples do not pay for warmup garbage.
    System.gc()
    Thread.sleep(20)

    val (gcCountBefore, gcTimeBefore) = gcTotals()
    val perOpNs = DoubleArray(samples)
    var allocTotal = 0L
    var allocSamples = 0
    var checksum = 0L
    for (sample in 0 until samples) {
        val op = spec.setup()
        Blackhole.retained = op
        val allocBefore = allocatedBytes()
        val start = System.nanoTime()
        var sum = 0L
        repeat(inner) { sum += op() }
        val elapsed = System.nanoTime() - start
        val allocAfter = allocatedBytes()
        checksum += sum
        perOpNs[sample] = elapsed.toDouble() / inner
        if (allocBefore >= 0 && allocAfter >= allocBefore) {
            allocTotal += allocAfter - allocBefore
            allocSamples++
        }
    }
    val (gcCountAfter, gcTimeAfter) = gcTotals()
    Blackhole.consume(checksum)

    val sorted = perOpNs.sortedArray()
    fun percentile(p: Double): Double {
        val index = ceil(p * sorted.size).toInt().coerceIn(1, sorted.size) - 1
        return sorted[index]
    }
    return BenchResult(
        name = spec.name,
        records = spec.records,
        fields = spec.fields,
        samples = samples,
        innerReps = inner,
        medianNs = percentile(0.50),
        p95Ns = percentile(0.95),
        minNs = sorted.first(),
        meanNs = perOpNs.average(),
        allocBytesPerOp = if (!spec.allocMeaningful) {
            -1.0
        } else if (allocSamples > 0) {
            allocTotal.toDouble() / (allocSamples.toDouble() * inner)
        } else {
            -1.0
        },
        gcCount = gcCountAfter - gcCountBefore,
        gcTimeMs = gcTimeAfter - gcTimeBefore,
        checksum = checksum,
    )
}

fun formatDuration(ns: Double): String = when {
    ns < 1_000 -> String.format(Locale.US, "%.0f ns", ns)
    ns < 1_000_000 -> String.format(Locale.US, "%.2f us", ns / 1_000)
    else -> String.format(Locale.US, "%.3f ms", ns / 1_000_000)
}

fun formatBytes(bytes: Double): String = when {
    bytes < 0 -> "n/a"
    bytes < 1_024 -> String.format(Locale.US, "%.0f B", bytes)
    bytes < 1_024 * 1_024 -> String.format(Locale.US, "%.1f KiB", bytes / 1_024)
    else -> String.format(Locale.US, "%.2f MiB", bytes / (1_024 * 1_024))
}

fun resultsToMarkdown(results: List<BenchResult>): String {
    val sb = StringBuilder()
    sb.appendLine(
        "| Benchmark | Records | Fields | Samples x inner | Median/op | p95/op | Min/op | " +
            "Median ns/record | Median ns/field | Alloc/op | GC (count/ms) |",
    )
    sb.appendLine("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for (r in results) {
        val perRecord = if (r.records > 0) {
            String.format(Locale.US, "%.1f", r.medianNs / r.records)
        } else {
            "-"
        }
        val perField = if (r.fields > 0) {
            String.format(Locale.US, "%.1f", r.medianNs / r.fields)
        } else {
            "-"
        }
        sb.appendLine(
            "| `${r.name}` | ${r.records} | ${r.fields} | ${r.samples}x${r.innerReps} | " +
                "${formatDuration(r.medianNs)} | ${formatDuration(r.p95Ns)} | " +
                "${formatDuration(r.minNs)} | $perRecord | $perField | " +
                "${formatBytes(r.allocBytesPerOp)} | ${r.gcCount}/${r.gcTimeMs} |",
        )
    }
    return sb.toString()
}

fun resultsToJson(results: List<BenchResult>, runtime: String): String {
    val sb = StringBuilder()
    sb.appendLine("{")
    sb.appendLine("  \"runtime\": \"${runtime.replace("\"", "\\\"")}\",")
    sb.appendLine("  \"results\": [")
    results.forEachIndexed { index, r ->
        val comma = if (index < results.size - 1) "," else ""
        sb.appendLine(
            "    {\"name\": \"${r.name}\", \"records\": ${r.records}, \"fields\": ${r.fields}, " +
                "\"samples\": ${r.samples}, \"innerReps\": ${r.innerReps}, " +
                "\"medianNs\": ${r.medianNs}, \"p95Ns\": ${r.p95Ns}, \"minNs\": ${r.minNs}, " +
                "\"meanNs\": ${r.meanNs}, \"allocBytesPerOp\": ${r.allocBytesPerOp}, " +
                "\"gcCount\": ${r.gcCount}, \"gcTimeMs\": ${r.gcTimeMs}}$comma",
        )
    }
    sb.appendLine("  ]")
    sb.appendLine("}")
    return sb.toString()
}
