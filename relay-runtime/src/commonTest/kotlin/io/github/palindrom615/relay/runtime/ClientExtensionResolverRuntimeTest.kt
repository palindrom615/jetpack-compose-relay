package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.environment.readClientQuery
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.DefaultFragmentRef
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderArgument
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayFragment
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.MissingRelayResolverException
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayResolverRegistry
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import io.github.palindrom615.relay.runtime.store.readInlineData
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Parity item 16: resolver registry, @inline spreads, useClientQuery core. */
class ClientExtensionResolverRuntimeTest {

    private fun storeWithUser(registry: RelayResolverRegistry): RelayStore = RelayStore(
        RecordSource(
            mapOf(
                ROOT_ID to Record(
                    ROOT_ID, "Query",
                    mutableMapOf("viewer" to RecordValue.LinkedRecordRef("u1")),
                ),
                "u1" to Record(
                    "u1", "User",
                    mutableMapOf(
                        "id" to RecordValue.ScalarValue("u1"),
                        "name" to RecordValue.ScalarValue("Ada"),
                    ),
                ),
            ),
        ),
        relayResolvers = registry,
    )

    private val greetingFragment = ReaderFragment(
        name = "UserCard_user",
        type = "User",
        selections = listOf(
            ReaderSelection.ScalarField("name"),
            ReaderSelection.RelayResolver(
                name = "greeting",
                fragment = ReaderFragment(
                    name = "UserGreeting_user",
                    type = "User",
                    selections = listOf(ReaderSelection.ScalarField("name")),
                ),
                fragmentName = "UserGreeting_user",
                resolverModule = "FixturesClient.greeting",
                args = listOf(ReaderArgument.Literal("punct", "!")),
            ),
        ),
    )

    @Test
    fun registryResolvesByTypeFieldWithDepDataAndArgs() {
        val registry = RelayResolverRegistry().register<String>("User", "greeting") { dep, args ->
            "Hello, ${dep?.get("name")}${args["punct"]}"
        }
        val snap = storeWithUser(registry)
            .lookup(SingularReaderSelector("u1", greetingFragment))
        assertEquals("Hello, Ada!", snap.data?.get("greeting"))
    }

    @Test
    fun registryResolvesByModuleAndTypeFieldWins() {
        val registry = RelayResolverRegistry()
        registry.registerModule("FixturesClient.greeting") { _, _ -> "from-module" }
        val store = storeWithUser(registry)
        assertEquals(
            "from-module",
            store.lookup(SingularReaderSelector("u1", greetingFragment)).data?.get("greeting"),
        )
        registry.register<String>("User", "greeting") { _, _ -> "from-type-field" }
        assertEquals(
            "from-type-field",
            store.lookup(SingularReaderSelector("u1", greetingFragment)).data?.get("greeting"),
        )
    }

    @Test
    fun unregisteredResolverThrowsWithRegistrationGuidance() {
        val store = storeWithUser(RelayResolverRegistry())
        val error = assertFailsWith<MissingRelayResolverException> {
            store.lookup(SingularReaderSelector("u1", greetingFragment))
        }
        assertTrue(error.message!!.contains("User.greeting"))
        assertTrue(error.message!!.contains("FixturesClient.greeting"))
    }

    @Test
    fun inlineSpreadReadsInlineAndSupportsReadInlineData() {
        val inlineFragment = object : RelayFragment<FragmentRef<Map<String, Any?>>, Map<String, Any?>> {
            override val fragment = ReaderFragment(
                name = "InlineUser_user",
                type = "User",
                selections = listOf(
                    ReaderSelection.ScalarField("id"),
                    ReaderSelection.ScalarField("name"),
                ),
            )
            override fun parseData(raw: Map<String, Any?>): Map<String, Any?> = raw
        }
        val parent = ReaderFragment(
            name = "ParentQuery",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "viewer",
                    concreteType = "User",
                    selections = listOf(
                        ReaderSelection.InlineDataFragmentSpread(
                            name = "InlineUser_user",
                            selections = inlineFragment.fragment.selections,
                        ),
                    ),
                ),
            ),
        )
        val store = storeWithUser(RelayResolverRegistry())
        val snap = store.lookup(SingularReaderSelector(ROOT_ID, parent))
        @Suppress("UNCHECKED_CAST")
        val viewer = snap.data?.get("viewer") as Map<String, Any?>
        // @inline fields are not merged into the parent snapshot...
        assertNull(viewer["name"])
        assertEquals("u1", viewer["__id"])
        // ...readInlineData reads them synchronously via the ref.
        @Suppress("UNCHECKED_CAST")
        val ref = DefaultFragmentRef<Map<String, Any?>>(
            viewer["__id"] as String,
            viewer["__fragments"] as Map<String, Map<String, Any?>>,
        )
        assertEquals("Ada", readInlineData(store, inlineFragment, ref)["name"])
    }

    @Test
    fun readClientQueryReadsClientFieldsAndResolverWithoutNetwork() = runTest {
        var networkCalls = 0
        val network = Network.create(fetchFn = { _, _ ->
            networkCalls++
            GraphQLResponse(data = mapOf("viewer" to mapOf("id" to "u1", "name" to "Ada")))
        })
        val registry = RelayResolverRegistry().register<String>("User", "greeting") { dep, _ ->
            "Hello, ${dep?.get("name")}"
        }
        val store = storeWithUser(registry)
        val environment = RelayEnvironment(network = network, store = store)

        val request = ConcreteRequest(
            params = RequestParameters("ClientQuery", OperationKind.QUERY),
            operation = NormalizationOperation("ClientQuery"),
            fragment = ReaderFragment(
                name = "ClientQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "viewer",
                        concreteType = "User",
                        selections = listOf(
                            ReaderSelection.ScalarField("name"),
                            ReaderSelection.ClientExtension(
                                listOf(ReaderSelection.ScalarField("isSelected")),
                            ),
                            ReaderSelection.RelayResolver(
                                name = "greeting",
                                fragment = ReaderFragment(
                                    name = "UserGreeting_user",
                                    type = "User",
                                    selections = listOf(ReaderSelection.ScalarField("name")),
                                ),
                            ),
                        ),
                    ),
                    ReaderSelection.ClientExtension(
                        listOf(ReaderSelection.ScalarField("localCounter")),
                    ),
                ),
            ),
        )
        val query = object : RelayQuery<Map<String, Any?>> {
            override val request = request
            override fun parseData(raw: Map<String, Any?>): Map<String, Any?> = raw
        }

        // Unwritten client fields read as null, not missing.
        var data = readClientQuery(environment, query)
        @Suppress("UNCHECKED_CAST")
        var viewer = data["viewer"] as Map<String, Any?>
        assertNull(viewer["isSelected"])
        assertNull(data["localCounter"])
        assertEquals("Hello, Ada", viewer["greeting"])

        environment.store.commitUpdate { proxy ->
            proxy.get("u1")?.setValue(true, "isSelected")
            proxy.get(ROOT_ID)?.setValue(3, "localCounter")
        }
        data = readClientQuery(environment, query)
        @Suppress("UNCHECKED_CAST")
        viewer = data["viewer"] as Map<String, Any?>
        assertEquals(true, viewer["isSelected"])
        assertEquals(3, data["localCounter"])
        assertEquals(0, networkCalls)
    }

    @Test
    fun readClientQueryThrowsOnMissingServerData() {
        val network = Network.create(fetchFn = { _, _ -> GraphQLResponse(data = emptyMap()) })
        val environment = RelayEnvironment(network = network, store = RelayStore())
        val request = ConcreteRequest(
            params = RequestParameters("ClientQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                "ClientQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "viewer",
                        concreteType = "User",
                        selections = listOf(NormalizationSelection.ScalarField("name")),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                name = "ClientQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "viewer",
                        concreteType = "User",
                        selections = listOf(ReaderSelection.ScalarField("name")),
                    ),
                ),
            ),
        )
        val query = object : RelayQuery<Map<String, Any?>> {
            override val request = request
            override fun parseData(raw: Map<String, Any?>): Map<String, Any?> = raw
        }
        assertFailsWith<IllegalStateException> { readClientQuery(environment, query) }
    }
}
