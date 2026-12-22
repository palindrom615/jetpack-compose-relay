package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.ReaderArgumentDefinition
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.RelayReader
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Parity item 02: reader `Condition` (`@include` / `@skip`) selections.
 * The normalizer already honored conditions; the reader dropped them, so
 * conditionally-selected fields never survived reading.
 */
class RelayReaderConditionTest {

    private fun normalizeUser(variables: Map<String, Any?>): RelayResponseNormalizer.NormalizationResult {
        val operation = NormalizationOperation(
            name = "UserQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "user",
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("name"),
                        NormalizationSelection.Condition(
                            condition = "showEmail",
                            passingValue = true,
                            selections = listOf(NormalizationSelection.ScalarField("email")),
                        ),
                        NormalizationSelection.Condition(
                            condition = "hideName",
                            passingValue = false,
                            selections = listOf(NormalizationSelection.ScalarField("nickname")),
                        ),
                    ),
                ),
            ),
        )
        val payload = mapOf(
            "user" to mapOf(
                "id" to "u1",
                "name" to "Alice",
                "email" to "alice@example.com",
                "nickname" to "ally",
            ),
        )
        return RelayResponseNormalizer().normalize(operation, variables, payload)
    }

    private fun userFragment() = ReaderFragment(
        name = "UserQuery",
        type = "Query",
        selections = listOf(
            ReaderSelection.LinkedField(
                name = "user",
                selections = listOf(
                    ReaderSelection.ScalarField("id"),
                    ReaderSelection.ScalarField("name"),
                    ReaderSelection.Condition(
                        condition = "showEmail",
                        passingValue = true,
                        selections = listOf(ReaderSelection.ScalarField("email")),
                    ),
                    ReaderSelection.Condition(
                        condition = "hideName",
                        passingValue = false,
                        selections = listOf(ReaderSelection.ScalarField("nickname")),
                    ),
                ),
            ),
        ),
    )

    @Suppress("UNCHECKED_CAST")
    private fun readUser(
        normalized: RelayResponseNormalizer.NormalizationResult,
        variables: Map<String, Any?>,
    ): Pair<Map<String, Any?>?, Boolean> {
        val snapshot = RelayReader(normalized.recordSource).read(
            SingularReaderSelector(ROOT_ID, userFragment(), variables),
        )
        return (snapshot.data?.get("user") as? Map<String, Any?>) to snapshot.isMissingData
    }

    @Test
    fun includeTrueReadsFieldAndSkipFalseReadsField() {
        val variables = mapOf("showEmail" to true, "hideName" to false)
        val (user, isMissing) = readUser(normalizeUser(variables), variables)
        assertFalse(isMissing)
        assertEquals("alice@example.com", user?.get("email"))
        assertEquals("ally", user?.get("nickname"))
    }

    @Test
    fun includeFalseAndSkipTrueOmitFieldsWithoutMissingData() {
        val variables = mapOf("showEmail" to false, "hideName" to true)
        val (user, isMissing) = readUser(normalizeUser(variables), variables)
        assertFalse(isMissing, "Skipped condition fields must not mark the snapshot missing")
        assertEquals("Alice", user?.get("name"))
        assertFalse(user!!.containsKey("email"))
        assertFalse(user.containsKey("nickname"))
    }

    @Test
    fun missingConditionVariableDefaultsToFalse() {
        // Normalized with the fields present; read without variables:
        // @include(if: $showEmail) is off, @skip(if: $hideName) is off.
        val normalized = normalizeUser(mapOf("showEmail" to true, "hideName" to false))
        val (user, isMissing) = readUser(normalized, emptyMap())
        assertFalse(isMissing)
        assertFalse(user!!.containsKey("email"))
        assertEquals("ally", user["nickname"])
    }

    @Test
    fun conditionVariableFallsBackToLocalArgumentDefault() {
        val normalized = normalizeUser(mapOf("showEmail" to true, "hideName" to false))
        val fragment = ReaderFragment(
            name = "UserCard_user",
            type = "User",
            argumentDefinitions = listOf(
                ReaderArgumentDefinition.LocalArgument("showEmail", defaultValue = true),
            ),
            selections = listOf(
                ReaderSelection.ScalarField("name"),
                ReaderSelection.Condition(
                    condition = "showEmail",
                    passingValue = true,
                    selections = listOf(ReaderSelection.ScalarField("email")),
                ),
            ),
        )
        val snapshot = RelayReader(normalized.recordSource).read(
            SingularReaderSelector("u1", fragment),
        )
        assertFalse(snapshot.isMissingData)
        assertEquals("alice@example.com", snapshot.data?.get("email"))
    }

    @Test
    fun conditionWrappingFragmentSpreadAndLinkedField() {
        val normalized = normalizeUser(mapOf("showEmail" to true, "hideName" to false))
        val fragment = ReaderFragment(
            name = "UserQuery",
            type = "Query",
            selections = listOf(
                ReaderSelection.Condition(
                    condition = "showEmail",
                    passingValue = true,
                    selections = listOf(
                        ReaderSelection.LinkedField(
                            name = "user",
                            selections = listOf(
                                ReaderSelection.ScalarField("email"),
                                ReaderSelection.FragmentSpread("UserCard_user"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val included = RelayReader(normalized.recordSource).read(
            SingularReaderSelector(ROOT_ID, fragment, mapOf("showEmail" to true)),
        )
        assertFalse(included.isMissingData)
        @Suppress("UNCHECKED_CAST")
        val user = included.data?.get("user") as Map<String, Any?>
        assertEquals("alice@example.com", user["email"])
        assertEquals("u1", user["__id"])

        val excluded = RelayReader(normalized.recordSource).read(
            SingularReaderSelector(ROOT_ID, fragment, mapOf("showEmail" to false)),
        )
        assertFalse(excluded.isMissingData)
        assertTrue(excluded.data!!.isEmpty())
    }
}
