package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationArgumentDefinition
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Ported from Meta Relay `RelayResponseNormalizer-test.js`.
 */
class RelayResponseNormalizerTest {

    @Test
    fun normalizesAliasesConditionsInlineFragmentsAndDefaultArgs() {
        val op = NormalizationOperation(
            name = "ProfileQuery",
            argumentDefinitions = listOf(
                NormalizationArgumentDefinition("size", defaultValue = 64),
                NormalizationArgumentDefinition("showEmail", defaultValue = true),
            ),
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "node",
                    alias = "profile",
                    args = listOf(NormalizationArgument.Literal("id", "u1")),
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.InlineFragment(
                            type = "User",
                            selections = listOf(
                                NormalizationSelection.ScalarField(
                                    name = "avatarUrl",
                                    args = listOf(NormalizationArgument.Variable("size", "size")),
                                ),
                                NormalizationSelection.Condition(
                                    condition = "showEmail",
                                    passingValue = true,
                                    selections = listOf(NormalizationSelection.ScalarField("email")),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val payload = mapOf(
            "profile" to mapOf(
                "__typename" to "User",
                "id" to "u1",
                "avatarUrl" to "https://cdn.example/64.png",
                "email" to "alice@example.com",
            ),
        )

        val result = RelayResponseNormalizer().normalize(op, emptyMap(), payload)
        val root = result.recordSource.get(ROOT_ID)
        assertNotNull(root)
        assertEquals("u1", root.getLinkedRecordId("node(id:\"u1\")"))

        val user = result.recordSource.get("u1")
        assertNotNull(user)
        assertEquals("https://cdn.example/64.png", user.getScalar("avatarUrl(size:64)"))
        assertEquals("alice@example.com", user.getScalar("email"))
    }

    @Test
    fun skipsConditionWhenPassingValueDoesNotMatch() {
        val op = NormalizationOperation(
            name = "CondQuery",
            selections = listOf(
                NormalizationSelection.Condition(
                    condition = "includeSecret",
                    passingValue = true,
                    selections = listOf(NormalizationSelection.ScalarField("secret")),
                ),
            ),
        )

        val result = RelayResponseNormalizer().normalize(
            op,
            variables = mapOf("includeSecret" to false),
            data = mapOf("secret" to "top-secret"),
        )
        assertNull(result.recordSource.get(ROOT_ID)?.getScalar("secret"))
    }

    @Test
    fun synthesizesClientIdsForRecordsWithoutGlobalId() {
        val op = NormalizationOperation(
            name = "ViewerQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "viewer",
                    concreteType = "Viewer",
                    selections = listOf(
                        NormalizationSelection.ScalarField("greeting"),
                    ),
                ),
            ),
        )
        val result = RelayResponseNormalizer().normalize(
            op,
            emptyMap(),
            mapOf("viewer" to mapOf("greeting" to "hello")),
        )
        val viewerId = result.recordSource.get(ROOT_ID)?.getLinkedRecordId("viewer")
        assertNotNull(viewerId)
        assertEquals("client:root:viewer", viewerId)
        assertEquals("hello", result.recordSource.get(viewerId)?.getScalar("greeting"))
    }
}
