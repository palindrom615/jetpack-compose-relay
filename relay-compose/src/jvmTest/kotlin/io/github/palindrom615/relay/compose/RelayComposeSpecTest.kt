package io.github.palindrom615.relay.compose

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import io.github.palindrom615.relay.runtime.environment.FetchPolicy
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.DefaultFragmentRef
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayFragment
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class RelayComposeSpecTest {

    interface UserNameKey : FragmentRef<String>

    private object UserNameFragment : RelayFragment<UserNameKey, String> {
        override val fragment = ReaderFragment(
            name = "UserName_user",
            type = "User",
            selections = listOf(ReaderSelection.ScalarField("name")),
        )

        override fun parseData(raw: Map<String, Any?>): String = (raw["name"] as? String).orEmpty()
    }

    private data class UserQueryData(
        val id: String,
        val userRef: UserNameKey,
    )

    private object UserQuery : RelayQuery<UserQueryData> {
        override val request = ConcreteRequest(
            params = RequestParameters("UserQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "UserQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "user",
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("name"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                name = "UserQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "user",
                        selections = listOf(
                            ReaderSelection.ScalarField("id"),
                            ReaderSelection.FragmentSpread("UserName_user"),
                        ),
                    ),
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        override fun parseData(raw: Map<String, Any?>): UserQueryData {
            val user = raw["user"] as Map<String, Any?>
            val ref = DefaultFragmentRef<String>(
                __id = user["__id"] as String,
                __fragments = user["__fragments"] as Map<String, Map<String, Any?>>,
            )
            return UserQueryData(
                id = user["id"] as String,
                userRef = object : UserNameKey, FragmentRef<String> by ref {},
            )
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun useLazyLoadQueryAndUseFragmentRenderAndReactToStoreUpdates() = runComposeUiTest {
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(
                        data = mapOf(
                            "user" to mapOf("id" to "u1", "name" to "Alice"),
                        ),
                    )
                },
            ),
        )

        var latestResult: QueryResult<UserQueryData>? = null
        var latestFragmentName: String? = null

        setContent {
            RelayEnvironmentProvider(env) {
                val res = useLazyLoadQuery(UserQuery, fetchPolicy = FetchPolicy.STORE_OR_NETWORK)
                latestResult = res
                if (res is QueryResult.Success) {
                    latestFragmentName = useFragment(UserNameFragment, res.data.userRef)
                }
            }
        }

        waitUntil(timeoutMillis = 5_000) {
            latestResult is QueryResult.Success<*>
        }
        val success = assertIs<QueryResult.Success<UserQueryData>>(latestResult)
        assertEquals("u1", success.data.id)
        assertEquals("Alice", latestFragmentName)

        // Mutate store directly -> useFragment should reactively update
        env.commitUpdate { proxy ->
            proxy.get("u1")?.setValue("Alice Updated", "name")
        }
        waitUntil(timeoutMillis = 5_000) {
            latestFragmentName == "Alice Updated"
        }
        assertEquals("Alice Updated", latestFragmentName)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun useFragmentThrowsActionableDiagnosticWhenSpreadIsMissing() = runComposeUiTest {
        val env = RelayEnvironment(network = Network.create(fetchFn = { _, _ -> GraphQLResponse() }))
        val wrongRef = DefaultFragmentRef<String>("u1", mapOf("SomeOther_fragment" to emptyMap()))
        val badKey = object : UserNameKey, FragmentRef<String> by wrongRef {}

        val ex = kotlin.test.assertFailsWith<IllegalArgumentException> {
            setContent {
                RelayEnvironmentProvider(env) {
                    useFragment(UserNameFragment, badKey)
                }
            }
            waitForIdle()
        }
        val msg = ex.message.orEmpty()
        kotlin.test.assertTrue(msg.contains("...UserName_user"), "Expected actionable spread diagnostic, got: $msg")
    }
}
