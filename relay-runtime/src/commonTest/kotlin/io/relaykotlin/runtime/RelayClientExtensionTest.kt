package io.relaykotlin.runtime

import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.RequestParameters
import io.relaykotlin.runtime.store.Availability
import io.relaykotlin.runtime.store.OperationDescriptor
import io.relaykotlin.runtime.store.ROOT_ID
import io.relaykotlin.runtime.store.ROOT_TYPE
import io.relaykotlin.runtime.store.Record
import io.relaykotlin.runtime.store.RecordSource
import io.relaykotlin.runtime.store.RecordValue
import io.relaykotlin.runtime.store.RelayResponseNormalizer
import io.relaykotlin.runtime.store.RelayStore
import io.relaykotlin.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * Ported from Meta Relay `RelayReader-ClientExtension-test.js`.
 */
class RelayClientExtensionTest {

    @Test
    fun missingClientExtensionFieldsDoNotMarkSnapshotAsMissingData() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("user" to RecordValue.LinkedRecordRef("u1"))),
                    "u1" to Record("u1", "User", mutableMapOf("id" to RecordValue.ScalarValue("u1"), "name" to RecordValue.ScalarValue("Alice"))),
                ),
            ),
        )
        val frag = ReaderFragment(
            name = "UserWithClientState",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "user",
                    selections = listOf(
                        ReaderSelection.ScalarField("id"),
                        ReaderSelection.ScalarField("name"),
                        ReaderSelection.ClientExtension(
                            selections = listOf(
                                ReaderSelection.ScalarField("isSelected"),
                                ReaderSelection.ScalarField("draftNote"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val op = OperationDescriptor(
            ConcreteRequest(RequestParameters("UserWithClientState", OperationKind.QUERY), NormalizationOperation("UserWithClientState"), frag),
        )

        assertEquals(Availability.AVAILABLE, store.check(op), "Unset ClientExtension fields must not make query MISSING")
        val snap = store.lookup(SingularReaderSelector(ROOT_ID, frag))
        assertFalse(snap.isMissingData)
        @Suppress("UNCHECKED_CAST")
        val user = snap.data?.get("user") as Map<String, Any?>
        assertEquals("Alice", user["name"])
        assertNull(user["isSelected"])

        // Commit local client state -> subscriber fires & reads new value
        var observedSelected: Boolean? = null
        val sub = store.subscribe(snap) { next ->
            @Suppress("UNCHECKED_CAST")
            observedSelected = (next.data?.get("user") as? Map<String, Any?>)?.get("isSelected") as? Boolean
        }
        store.commitUpdate { proxy ->
            proxy.get("u1")?.setValue(true, "isSelected")
        }
        assertEquals(true, observedSelected)
        sub.dispose()
    }

    @Test
    fun serverNormalizationDoesNotOverwriteClientExtensionFields() {
        val existing = RecordSource(
            mapOf("u1" to Record("u1", "User", mutableMapOf("id" to RecordValue.ScalarValue("u1"), "isSelected" to RecordValue.ScalarValue(true)))),
        )
        val normOp = NormalizationOperation(
            name = "UserQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "user",
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ClientExtension(
                            selections = listOf(NormalizationSelection.ScalarField("isSelected")),
                        ),
                    ),
                ),
            ),
        )
        val res = RelayResponseNormalizer(existing).normalize(
            normOp,
            emptyMap(),
            mapOf("user" to mapOf("id" to "u1", "isSelected" to false)),
        )
        assertEquals(true, res.recordSource.get("u1")?.getScalar("isSelected"))
    }
}
