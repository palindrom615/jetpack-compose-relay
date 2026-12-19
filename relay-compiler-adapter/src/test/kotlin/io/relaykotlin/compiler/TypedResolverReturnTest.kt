package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.RequestParameters
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TypedResolverReturnTest {

    @Test
    fun generatesTypedResolverObjectReturnClassAndRegistrationHelper() {
        val schema = GraphQLSchemaParser.parse(
            """
            type Query {
                user(id: ID!): User
            }
            type Badge {
                label: String!
                level: Int!
                note: String
            }
            type User {
                id: ID!
                name: String!
                badge: Badge
                badges: [Badge!]!
            }
            """.trimIndent(),
        )

        val request = ConcreteRequest(
            params = RequestParameters(
                name = "UserBadgeQuery",
                operationKind = OperationKind.QUERY,
                text = "query UserBadgeQuery { user(id: \"1\") { id } }",
            ),
            operation = NormalizationOperation(name = "UserBadgeQuery", selections = emptyList()),
            fragment = ReaderFragment(
                name = "UserBadgeQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "user",
                        concreteType = "User",
                        selections = listOf(
                            ReaderSelection.ScalarField(name = "id"),
                            ReaderSelection.RelayResolver(
                                name = "badge",
                                resolverModule = "UserBadgeResolver.badge",
                            ),
                            ReaderSelection.RelayResolver(
                                name = "badges",
                                resolverModule = "UserBadgeResolver.badges",
                            ),
                        ),
                    ),
                ),
            ),
        )

        val code = KotlinCodeGenerator.generate(ParsedRelayArtifact.RequestArtifact(request), "com.example.generated", schema)

        // Generated typed data class instead of Any?
        assertTrue(code.contains("data class Badge_ResolverData("), code)
        assertTrue(code.contains("val label: String,"), code)
        assertTrue(code.contains("val level: Int,"), code)
        assertTrue(code.contains("val note: String? = null,"), code)
        assertTrue(code.contains("fun fromMap(raw: Map<String, Any?>): Badge_ResolverData"), code)

        // Data properties use generated type, not Any?
        assertTrue(code.contains("val badge: Badge_ResolverData?"), code)
        assertTrue(code.contains("val badges: List<Badge_ResolverData>"), code)
        assertFalse(code.contains("val badge: Any?"), code)

        // Registration helpers use generated return types
        assertTrue(code.contains("resolver: (dep: Map<String, Any?>?, args: Map<String, Any?>) -> Badge_ResolverData?"), code)
        assertTrue(code.contains("resolver: (dep: Map<String, Any?>?, args: Map<String, Any?>) -> List<Badge_ResolverData>"), code)
    }
}
