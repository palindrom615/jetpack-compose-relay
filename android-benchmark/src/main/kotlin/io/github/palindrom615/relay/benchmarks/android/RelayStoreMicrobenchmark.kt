package io.github.palindrom615.relay.benchmarks.android

import androidx.benchmark.junit4.BenchmarkRule
import androidx.benchmark.junit4.measureRepeated
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import org.junit.Rule
import org.junit.Test

/**
 * On-device microbenchmarks for the runtime hot paths (parity item 27),
 * mirroring the JVM fixtures in `benchmarks/` at device-appropriate
 * sizes. These measure ART/JIT behavior on real hardware, which the JVM
 * numbers cannot predict (different compiler, GC, and CPU).
 *
 * Not yet run: no Android device/emulator was available when this module
 * was added. Run with:
 *   RELAY_ANDROID_BENCHMARK=1 ./gradlew :android-benchmark:connectedBenchmarkAndroidTest
 * on a physical device (emulator numbers are not meaningful), ideally
 * with the device locked to a fixed clock / battery full, per
 * androidx.benchmark guidance.
 */
class RelayStoreMicrobenchmark {

    @get:Rule
    val benchmarkRule = BenchmarkRule()

    private val postFields = listOf(
        "id", "title", "body", "likeCount", "score", "published", "tags",
    )

    private fun flatOperation() = NormalizationOperation(
        name = "BenchFlatQuery",
        selections = listOf(
            NormalizationSelection.LinkedField(
                name = "posts",
                storageKey = "posts",
                plural = true,
                concreteType = "Post",
                selections = postFields.map {
                    NormalizationSelection.ScalarField(it, storageKey = it)
                },
            ),
        ),
    )

    private fun flatPayload(count: Int): Map<String, Any?> = mapOf(
        "posts" to (0 until count).map { i ->
            linkedMapOf<String, Any?>(
                "__typename" to "Post",
                "id" to "post:$i",
                "title" to "Post title number $i",
                "body" to "Body text for post $i with some realistic length to it.",
                "likeCount" to i,
                "score" to i * 0.5,
                "published" to (i % 2 == 0),
                "tags" to listOf("kotlin", "relay", "tag-$i"),
            )
        },
    )

    private fun storeWithFlat(count: Int): RelayStore {
        val store = RelayStore()
        val result = RelayResponseNormalizer(RecordSource())
            .normalize(flatOperation(), emptyMap(), flatPayload(count))
        store.publish(result.recordSource)
        return store
    }

    @Test
    fun normalizePublishFlat100() {
        val operation = flatOperation()
        val payload = flatPayload(100)
        benchmarkRule.measureRepeated {
            val store = RelayStore()
            val result = RelayResponseNormalizer(RecordSource())
                .normalize(operation, emptyMap(), payload)
            store.publish(result.recordSource)
        }
    }

    @Test
    fun normalizePublishFlat1000() {
        val operation = flatOperation()
        val payload = flatPayload(1_000)
        benchmarkRule.measureRepeated {
            val store = RelayStore()
            val result = RelayResponseNormalizer(RecordSource())
                .normalize(operation, emptyMap(), payload)
            store.publish(result.recordSource)
        }
    }

    @Test
    fun fragmentReadLarge1000() {
        val store = storeWithFlat(1_000)
        val selector = SingularReaderSelector(
            dataID = "client:root",
            node = ReaderFragment(
                name = "BenchFlatQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "posts",
                        storageKey = "posts",
                        plural = true,
                        concreteType = "Post",
                        selections = postFields.map {
                            ReaderSelection.ScalarField(it, storageKey = it)
                        },
                    ),
                ),
            ),
        )
        benchmarkRule.measureRepeated {
            val snapshot = store.lookup(selector)
            check(snapshot.data != null)
        }
    }

    @Test
    fun publishSingleRecord() {
        val store = storeWithFlat(1_000)
        var toggle = false
        benchmarkRule.measureRepeated {
            toggle = !toggle
            store.publish(
                RecordSource(
                    mapOf(
                        "post:0" to Record(
                            "post:0", "Post",
                            mutableMapOf(
                                "likeCount" to RecordValue.ScalarValue(
                                    if (toggle) 1 else 2,
                                ),
                            ),
                        ),
                    ),
                ),
            )
        }
    }
}
