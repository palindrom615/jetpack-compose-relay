package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.PossibleTypesRegistry
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayReader
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Parity item 05: inline fragments on abstract types (interfaces/unions)
 * match via the relay-compiler `abstractKey` discriminator, AST-carried
 * possible types, or [PossibleTypesRegistry] — never via a hardcoded type.
 */
class RelayAbstractInlineFragmentTest {

    private fun nodeOperation(inline: NormalizationSelection.InlineFragment) = NormalizationOperation(
        name = "NodeQuery",
        selections = listOf(
            NormalizationSelection.LinkedField(
                name = "node",
                selections = listOf(
                    NormalizationSelection.ScalarField("__typename"),
                    NormalizationSelection.ScalarField("id"),
                    inline,
                ),
            ),
        ),
    )

    private fun nodeFragment(inline: ReaderSelection.InlineFragment) = ReaderFragment(
        name = "NodeQuery",
        type = "Query",
        selections = listOf(
            ReaderSelection.LinkedField(
                name = "node",
                selections = listOf(
                    ReaderSelection.ScalarField("id"),
                    inline,
                ),
            ),
        ),
    )

    @Test
    fun abstractKeyDiscriminatorMatchesInNormalizerAndReader() {
        val op = NormalizationOperation(
            name = "NodeQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "node",
                    selections = listOf(
                        NormalizationSelection.ScalarField("__typename"),
                        NormalizationSelection.TypeDiscriminator("__isNode"),
                        NormalizationSelection.InlineFragment(
                            type = "Node",
                            abstractKey = "__isNode",
                            selections = listOf(NormalizationSelection.ScalarField("id")),
                        ),
                    ),
                ),
            ),
        )
        val result = RelayResponseNormalizer().normalize(
            op,
            emptyMap(),
            mapOf("node" to mapOf("__typename" to "User", "__isNode" to "User", "id" to "u1")),
        )
        val record = result.recordSource.get("u1")
        assertNotNull(record)
        // Discriminator state lives on the type-schema record, not the data record.
        assertEquals(null, record.getScalar("__isNode"))
        assertEquals(true, result.recordSource.get("client:__type:User")?.getScalar("__isNode"))
        assertEquals("u1", record.getScalar("id"))

        val frag = nodeFragment(
            ReaderSelection.InlineFragment(
                type = "Node",
                abstractKey = "__isNode",
                selections = listOf(ReaderSelection.ScalarField("id")),
            ),
        )
        val snap = RelayReader(result.recordSource)
            .read(SingularReaderSelector("client:root", frag))
        @Suppress("UNCHECKED_CAST")
        val node = snap.data?.get("node") as Map<String, Any?>
        assertEquals("u1", node["id"])
        assertFalse(snap.isMissingData)
    }

    @Test
    fun possibleTypesOnAstMatchInterfaceAndUnionMembersOnly() {
        val op = nodeOperation(
            NormalizationSelection.InlineFragment(
                type = "SearchResult",
                possibleTypes = setOf("User", "Post"),
                selections = listOf(NormalizationSelection.ScalarField("title")),
            ),
        )
        val matched = RelayResponseNormalizer().normalize(
            op,
            emptyMap(),
            mapOf("node" to mapOf("__typename" to "Post", "id" to "p1", "title" to "Hello")),
        )
        assertEquals("Hello", matched.recordSource.get("p1")?.getScalar("title"))

        val unmatched = RelayResponseNormalizer().normalize(
            op,
            emptyMap(),
            mapOf("node" to mapOf("__typename" to "Comment", "id" to "c1", "title" to "Nope")),
        )
        assertNull(unmatched.recordSource.get("c1")?.getScalar("title"))

        // Reader: non-member is skipped without marking missing data.
        val source = RecordSource(
            mapOf(
                "c1" to Record(
                    "c1",
                    "Comment",
                    mutableMapOf("id" to RecordValue.ScalarValue("c1")),
                ),
            ),
        )
        val frag = ReaderFragment(
            name = "SearchFrag",
            type = "SearchResult",
            selections = listOf(
                ReaderSelection.ScalarField("id"),
                ReaderSelection.InlineFragment(
                    type = "SearchResult",
                    possibleTypes = setOf("User", "Post"),
                    selections = listOf(ReaderSelection.ScalarField("title")),
                ),
            ),
        )
        val snap = RelayReader(source).read(SingularReaderSelector("c1", frag))
        assertFalse(snap.isMissingData)
        assertFalse(snap.data!!.containsKey("title"))
    }

    @Test
    fun registryMatchesWhenAstCarriesNoMetadata() {
        PossibleTypesRegistry.register("Actor", setOf("User", "Org"))
        try {
            val source = RecordSource(
                mapOf(
                    "o1" to Record(
                        "o1",
                        "Org",
                        mutableMapOf(
                            "id" to RecordValue.ScalarValue("o1"),
                            "name" to RecordValue.ScalarValue("Acme"),
                        ),
                    ),
                ),
            )
            val frag = ReaderFragment(
                name = "ActorFrag",
                type = "Actor",
                selections = listOf(
                    ReaderSelection.InlineFragment(
                        type = "Actor",
                        selections = listOf(ReaderSelection.ScalarField("name")),
                    ),
                ),
            )
            val snap = RelayReader(source).read(SingularReaderSelector("o1", frag))
            assertEquals("Acme", snap.data?.get("name"))
        } finally {
            PossibleTypesRegistry.unregister("Actor")
        }
    }

    @Test
    fun noHardcodedNodeMatchWithoutDiscriminatorOrPossibleTypes() {
        // Regression: previously `... on Node` matched every record.
        val op = nodeOperation(
            NormalizationSelection.InlineFragment(
                type = "Node",
                selections = listOf(NormalizationSelection.ScalarField("secret")),
            ),
        )
        val result = RelayResponseNormalizer().normalize(
            op,
            emptyMap(),
            mapOf("node" to mapOf("__typename" to "User", "id" to "u1", "secret" to "s3cr3t")),
        )
        assertNull(result.recordSource.get("u1")?.getScalar("secret"))

        val source = RecordSource(
            mapOf(
                "u1" to Record(
                    "u1",
                    "User",
                    mutableMapOf(
                        "id" to RecordValue.ScalarValue("u1"),
                        "secret" to RecordValue.ScalarValue("s3cr3t"),
                    ),
                ),
            ),
        )
        val frag = ReaderFragment(
            name = "NodeFrag",
            type = "Node",
            selections = listOf(
                ReaderSelection.InlineFragment(
                    type = "Node",
                    selections = listOf(ReaderSelection.ScalarField("secret")),
                ),
            ),
        )
        val snap = RelayReader(source).read(SingularReaderSelector("u1", frag))
        assertTrue(snap.data?.containsKey("secret") != true)
        assertFalse(snap.isMissingData)
    }
}
