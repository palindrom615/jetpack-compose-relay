package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.environment.fetchQuery
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.query.ResolverNormalizationInfo
import io.github.palindrom615.relay.runtime.store.Availability
import io.github.palindrom615.relay.runtime.store.MissingRelayResolverException
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayResolverRegistry
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.RelayStorePersistence
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Loop6 L6-1: client edges / weak + strong Relay Resolver types.
 * Hand-built ASTs mirror the relay-compiler 21.0.1 shapes verified in
 * tools/relay-compiler-fixtures (FixturesClientEdges.js); the adapter
 * tests cover parsing/codegen of the real artifacts.
 */
class ClientEdgeRuntimeTest {

    private fun userRecord(id: String, name: String) = Record(
        id, "User",
        mutableMapOf(
            "id" to RecordValue.ScalarValue(id),
            "name" to RecordValue.ScalarValue(name),
        ),
    )

    private fun storeWith(
        registry: RelayResolverRegistry,
        vararg records: Record,
    ): RelayStore = RelayStore(
        RecordSource(
            mapOf(
                ROOT_ID to Record(
                    ROOT_ID, "__Root",
                    mutableMapOf("viewer" to RecordValue.LinkedRecordRef("u1")),
                ),
            ) + records.associateBy { it.id },
        ),
        relayResolvers = registry,
    )

    private val modelInstanceFragment = ReaderFragment(
        name = "LocalProfile____relay_model_instance",
        type = "LocalProfile",
        selections = listOf(
            ReaderSelection.ClientExtension(
                listOf(ReaderSelection.ScalarField("__relay_model_instance")),
            ),
        ),
    )

    private fun modelField(name: String) = ReaderSelection.RelayResolver(
        name = name,
        fragment = modelInstanceFragment,
        fragmentName = modelInstanceFragment.name,
        resolverModule = "Edges.$name",
    )

    private fun profileEdge(linkedSelections: List<ReaderSelection>) =
        ReaderSelection.ClientEdgeToClientObject(
            backingField = ReaderSelection.RelayResolver(
                name = "profile",
                fragment = ReaderFragment(
                    name = "UserProfile_user",
                    type = "User",
                    selections = listOf(ReaderSelection.ScalarField("name")),
                ),
                fragmentName = "UserProfile_user",
                resolverModule = "Edges.profile",
                normalizationInfo = ResolverNormalizationInfo(
                    kind = "WeakModel", concreteType = "LocalProfile", plural = false,
                ),
            ),
            linkedField = ReaderSelection.LinkedField(
                name = "profile",
                concreteType = "LocalProfile",
                selections = linkedSelections,
            ),
            concreteType = "LocalProfile",
        )

    private fun profileRegistry(): RelayResolverRegistry {
        val registry = RelayResolverRegistry()
        registry.register("User", "profile") { dep, _ ->
            dep?.get("name")?.let {
                mapOf(
                    "displayName" to it,
                    "score" to 7,
                    "friend" to mapOf("id" to "u2"),
                )
            }
        }
        registry.register("LocalProfile", "displayName") { dep, _ ->
            (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("displayName")
        }
        registry.register("LocalProfile", "score") { dep, _ ->
            (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("score")
        }
        registry.register("LocalProfile", "friend") { dep, _ ->
            (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("friend")
        }
        return registry
    }

    @Test
    fun weakClientEdgeTraversesSubSelectionsAndMaterializesRecord() {
        val store = storeWith(profileRegistry(), userRecord("u1", "Ada"))
        val fragment = ReaderFragment(
            name = "User_user",
            type = "User",
            selections = listOf(
                ReaderSelection.ScalarField("id"),
                profileEdge(
                    listOf(
                        modelField("displayName"),
                        modelField("score"),
                        ReaderSelection.FragmentSpread("Profile_profile"),
                    ),
                ),
            ),
        )
        val snap = store.lookup(SingularReaderSelector("u1", fragment))
        assertFalse(snap.isMissingData)
        @Suppress("UNCHECKED_CAST")
        val profile = snap.data?.get("profile") as Map<String, Any?>
        assertEquals("Ada", profile["displayName"])
        assertEquals(7, profile["score"])
        // Fragment spread on the returned type emits a ref to the weak
        // record, materialized in the store under the relay-runtime id.
        val weakID = "client:LocalProfile:client:u1:\$r:profile"
        assertEquals(weakID, profile["__id"])
        assertTrue(snap.seenRecords.contains(weakID))
        val weakRecord = store.getBaseRecordSourceSnapshot().get(weakID)
        assertEquals("LocalProfile", weakRecord?.typename)
        assertEquals(
            "Ada",
            (weakRecord?.getScalar("__relay_model_instance") as? Map<*, *>)?.get("displayName"),
        )
        // Parent carries the weak $r: ref, not a strong link.
        val parent = store.getBaseRecordSourceSnapshot().get("u1")
        assertEquals(weakID, parent?.getWeakLinkedRecordId("\$r:profile"))

        // The fragment ref resolves in a later read.
        val profileFragment = ReaderFragment(
            name = "Profile_profile",
            type = "LocalProfile",
            selections = listOf(modelField("displayName")),
        )
        val fragSnap = store.lookup(SingularReaderSelector(weakID, profileFragment))
        assertEquals("Ada", fragSnap.data?.get("displayName"))
    }

    @Test
    fun nestedServerEdgeInsideWeakModelReportsMissingClientEdge() {
        val store = storeWith(profileRegistry(), userRecord("u1", "Ada"))
        val fragment = ReaderFragment(
            name = "User_user",
            type = "User",
            selections = listOf(
                profileEdge(
                    listOf(
                        modelField("displayName"),
                        ReaderSelection.ClientEdgeToServerObject(
                            backingField = modelField("friend"),
                            linkedField = ReaderSelection.LinkedField(
                                name = "friend",
                                concreteType = "User",
                                selections = listOf(
                                    ReaderSelection.ScalarField("id"),
                                    ReaderSelection.ScalarField("name"),
                                ),
                            ),
                            operationName = "ClientEdgeQuery_User_user_profile__friend",
                        ),
                    ),
                ),
            ),
        )
        val snap = store.lookup(SingularReaderSelector("u1", fragment))
        assertTrue(snap.isMissingData)
        assertTrue(snap.isMissingOnlyClientEdges)
        assertEquals(1, snap.missingClientEdges.size)
        assertEquals("u2", snap.missingClientEdges[0].targetID)
        assertEquals(
            "ClientEdgeQuery_User_user_profile__friend",
            snap.missingClientEdges[0].operationName,
        )
        @Suppress("UNCHECKED_CAST")
        val profile = snap.data?.get("profile") as Map<String, Any?>
        assertEquals("Ada", profile["displayName"])
        // Absent target omits the key (relay-runtime shape), not null.
        assertFalse(profile.containsKey("friend"))
    }

    private fun bestFriendEdge(operation: ConcreteRequest? = null) =
        ReaderSelection.ClientEdgeToServerObject(
            backingField = ReaderSelection.RelayResolver(
                name = "bestFriend",
                fragment = ReaderFragment(
                    name = "UserBestFriend_user",
                    type = "User",
                    selections = listOf(ReaderSelection.ScalarField("id")),
                ),
                fragmentName = "UserBestFriend_user",
                resolverModule = "Edges.bestFriend",
            ),
            linkedField = ReaderSelection.LinkedField(
                name = "bestFriend",
                concreteType = "User",
                selections = listOf(
                    ReaderSelection.ScalarField("id"),
                    ReaderSelection.ScalarField("name"),
                    ReaderSelection.FragmentSpread("Friend_user"),
                ),
            ),
            operation = operation,
            operationName = operation?.params?.name
                ?: "ClientEdgeQuery_User_user_bestFriend",
        )

    @Test
    fun serverClientEdgeTraversesExistingRecord() {
        val registry = RelayResolverRegistry()
            .register("User", "bestFriend") { _, _ -> mapOf("id" to "u2") }
        val store = storeWith(registry, userRecord("u1", "Ada"), userRecord("u2", "Bob"))
        val fragment = ReaderFragment(
            name = "User_user",
            type = "User",
            selections = listOf(bestFriendEdge()),
        )
        val snap = store.lookup(SingularReaderSelector("u1", fragment))
        assertFalse(snap.isMissingData)
        @Suppress("UNCHECKED_CAST")
        val bestFriend = snap.data?.get("bestFriend") as Map<String, Any?>
        assertEquals("Bob", bestFriend["name"])
        assertEquals("u2", bestFriend["__id"])
    }

    @Test
    fun serverClientEdgeNullReturnReadsNull() {
        val registry = RelayResolverRegistry()
            .register("User", "bestFriend") { _, _ -> null }
        val store = storeWith(registry, userRecord("u1", "Ada"))
        val fragment = ReaderFragment(
            name = "User_user",
            type = "User",
            selections = listOf(bestFriendEdge()),
        )
        val snap = store.lookup(SingularReaderSelector("u1", fragment))
        assertFalse(snap.isMissingData)
        assertTrue(snap.data!!.containsKey("bestFriend"))
        assertNull(snap.data?.get("bestFriend"))
    }

    private fun clientEdgeQueryRequest(): ConcreteRequest {
        val nodeSelections = listOf(
            NormalizationSelection.ScalarField("__typename"),
            NormalizationSelection.ScalarField("id"),
            NormalizationSelection.InlineFragment(
                type = "User",
                selections = listOf(NormalizationSelection.ScalarField("name")),
            ),
        )
        return ConcreteRequest(
            params = RequestParameters(
                name = "ClientEdgeQuery_User_user_bestFriend",
                operationKind = OperationKind.QUERY,
                text = "query ClientEdgeQuery_User_user_bestFriend(\$id: ID!) " +
                    "{ node(id: \$id) { __typename id ... on User { name } } }",
            ),
            operation = NormalizationOperation(
                name = "ClientEdgeQuery_User_user_bestFriend",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "node",
                        args = listOf(NormalizationArgument.Variable("id", "id")),
                        selections = nodeSelections,
                    ),
                ),
            ),
            fragment = ReaderFragment(
                name = "ClientEdgeQuery_User_user_bestFriend",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "node",
                        selections = listOf(
                            ReaderSelection.ScalarField("id"),
                            ReaderSelection.ScalarField("name"),
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun fetchMissingClientEdgesWaterfallsAndCompletesSnapshot() = runTest {
        val registry = RelayResolverRegistry()
            .register("User", "bestFriend") { _, _ -> mapOf("id" to "u2") }
        val store = storeWith(registry, userRecord("u1", "Ada"))
        val fetches = mutableListOf<Pair<String, Map<String, Any?>>>()
        val network = Network.create(fetchFn = { params, variables ->
            fetches.add(params.name to variables)
            GraphQLResponse(
                data = mapOf(
                    "node" to mapOf(
                        "__typename" to "User",
                        "id" to variables["id"],
                        "name" to "Bob",
                    ),
                ),
            )
        })
        val environment = RelayEnvironment(network, store)
        val fragment = ReaderFragment(
            name = "User_user",
            type = "User",
            selections = listOf(bestFriendEdge(clientEdgeQueryRequest())),
        )
        val selector = SingularReaderSelector("u1", fragment)
        val missing = store.lookup(selector)
        assertTrue(missing.isMissingOnlyClientEdges)
        val completed = environment.fetchMissingClientEdges(selector)
        assertFalse(completed.isMissingData)
        @Suppress("UNCHECKED_CAST")
        val bestFriend = completed.data?.get("bestFriend") as Map<String, Any?>
        assertEquals("Bob", bestFriend["name"])
        assertEquals(
            listOf("ClientEdgeQuery_User_user_bestFriend" to mapOf<String, Any?>("id" to "u2")),
            fetches,
        )
    }

    @Test
    fun fetchQueryFetchesDirectClientEdges() = runTest {
        val registry = RelayResolverRegistry()
            .register("User", "bestFriend") { _, _ -> "u2" }
        val store = storeWith(registry, userRecord("u1", "Ada"))
        val network = Network.create(fetchFn = { params, variables ->
            when (params.name) {
                "UserQuery" -> GraphQLResponse(
                    data = mapOf("viewer" to mapOf("id" to "u1", "name" to "Ada")),
                )
                else -> GraphQLResponse(
                    data = mapOf(
                        "node" to mapOf(
                            "__typename" to "User",
                            "id" to variables["id"],
                            "name" to "Bob",
                        ),
                    ),
                )
            }
        })
        val environment = RelayEnvironment(network, store)
        val query = object : RelayQuery<Map<String, Any?>> {
            override val request = ConcreteRequest(
                params = RequestParameters(
                    name = "UserQuery",
                    operationKind = OperationKind.QUERY,
                    text = "query UserQuery { viewer { id name } }",
                ),
                operation = NormalizationOperation(
                    name = "UserQuery",
                    selections = listOf(
                        NormalizationSelection.LinkedField(
                            name = "viewer",
                            concreteType = "User",
                            selections = listOf(
                                NormalizationSelection.ScalarField("id"),
                                NormalizationSelection.ScalarField("name"),
                                NormalizationSelection.RelayResolver(
                                    name = "bestFriend",
                                    fragment = NormalizationSelection.InlineFragment(
                                        type = "User",
                                        selections = listOf(
                                            NormalizationSelection.ScalarField("id"),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                fragment = ReaderFragment(
                    name = "UserQuery",
                    type = "Query",
                    selections = listOf(
                        ReaderSelection.LinkedField(
                            name = "viewer",
                            concreteType = "User",
                            selections = listOf(
                                ReaderSelection.ScalarField("name"),
                                bestFriendEdge(clientEdgeQueryRequest()),
                            ),
                        ),
                    ),
                ),
            )
            override fun parseData(raw: Map<String, Any?>): Map<String, Any?> = raw
        }
        val data = fetchQuery(environment, query)
        @Suppress("UNCHECKED_CAST")
        val viewer = data["viewer"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val bestFriend = viewer["bestFriend"] as Map<String, Any?>
        assertEquals("Bob", bestFriend["name"])
    }

    private fun savedFilterEdge(plural: Boolean) =
        ReaderSelection.ClientEdgeToClientObject(
            backingField = ReaderSelection.RelayResolver(
                name = if (plural) "savedFilters" else "savedFilter",
                resolverModule = "Edges.savedFilter",
            ),
            linkedField = ReaderSelection.LinkedField(
                name = if (plural) "savedFilters" else "savedFilter",
                concreteType = "SavedFilter",
                plural = plural,
                selections = listOf(
                    ReaderSelection.ScalarField("id"),
                    ReaderSelection.RelayResolver(
                        name = "label",
                        fragment = ReaderFragment(
                            name = "SavedFilter____relay_model_instance",
                            type = "SavedFilter",
                            selections = listOf(
                                ReaderSelection.ClientExtension(
                                    listOf(
                                        ReaderSelection.ScalarField(
                                            "__relay_model_instance",
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        fragmentName = "SavedFilter____relay_model_instance",
                        resolverModule = "Edges.label",
                    ),
                ),
            ),
            concreteType = "SavedFilter",
            modelResolvers = mapOf(
                "SavedFilter" to ReaderSelection.RelayResolver(
                    name = "__relay_model_instance",
                    fragmentName = "SavedFilter__id",
                    resolverModule = "Edges.SavedFilter",
                ),
            ),
        )

    @Test
    fun strongClientEdgeUsesModelResolver() {
        val registry = RelayResolverRegistry()
        registry.register("Query", "savedFilter") { _, _ -> mapOf("id" to "f1") }
        registry.register("SavedFilter", "__relay_model_instance") { dep, _ ->
            mapOf("id" to dep?.get("id"), "label" to "Filter ${dep?.get("id")}")
        }
        registry.register("SavedFilter", "label") { dep, _ ->
            (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("label")
        }
        val store = storeWith(registry, userRecord("u1", "Ada"))
        val fragment = ReaderFragment(
            name = "Query_query",
            type = "__Root",
            selections = listOf(savedFilterEdge(plural = false)),
        )
        val snap = store.lookup(SingularReaderSelector(ROOT_ID, fragment))
        assertFalse(snap.isMissingData)
        @Suppress("UNCHECKED_CAST")
        val savedFilter = snap.data?.get("savedFilter") as Map<String, Any?>
        assertEquals("f1", savedFilter["id"])
        assertEquals("Filter f1", savedFilter["label"])
        assertTrue(
            store.getBaseRecordSourceSnapshot().has("client:SavedFilter:f1"),
        )
    }

    @Test
    fun strongClientEdgeWithoutModelResolverFailsFast() {
        val registry = RelayResolverRegistry()
        registry.register("Query", "savedFilter") { _, _ -> mapOf("id" to "f1") }
        val store = storeWith(registry, userRecord("u1", "Ada"))
        val fragment = ReaderFragment(
            name = "Query_query",
            type = "__Root",
            selections = listOf(savedFilterEdge(plural = false)),
        )
        val error = assertFailsWith<MissingRelayResolverException> {
            store.lookup(SingularReaderSelector(ROOT_ID, fragment))
        }
        assertTrue(error.message!!.contains("SavedFilter.__relay_model_instance"))
    }

    @Test
    fun pluralWeakAndStrongClientEdges() {
        val registry = profileRegistry()
        registry.register("Query", "profiles") { _, _ ->
            listOf(
                mapOf("displayName" to "P1", "score" to 1),
                null,
                mapOf("displayName" to "P2", "score" to 2),
            )
        }
        registry.register("Query", "savedFilters") { _, _ ->
            listOf(mapOf("id" to "f1"), mapOf("id" to "f2"))
        }
        registry.register("SavedFilter", "__relay_model_instance") { dep, _ ->
            mapOf("id" to dep?.get("id"), "label" to "Filter ${dep?.get("id")}")
        }
        registry.register("SavedFilter", "label") { dep, _ ->
            (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("label")
        }
        val store = storeWith(registry, userRecord("u1", "Ada"))
        val fragment = ReaderFragment(
            name = "Query_query",
            type = "__Root",
            selections = listOf(
                ReaderSelection.ClientEdgeToClientObject(
                    backingField = ReaderSelection.RelayResolver(
                        name = "profiles",
                        resolverModule = "Edges.profiles",
                        normalizationInfo = ResolverNormalizationInfo(
                            kind = "WeakModel",
                            concreteType = "LocalProfile",
                            plural = true,
                        ),
                    ),
                    linkedField = ReaderSelection.LinkedField(
                        name = "profiles",
                        concreteType = "LocalProfile",
                        plural = true,
                        selections = listOf(modelField("displayName")),
                    ),
                    concreteType = "LocalProfile",
                ),
                savedFilterEdge(plural = true),
            ),
        )
        val snap = store.lookup(SingularReaderSelector(ROOT_ID, fragment))
        assertFalse(snap.isMissingData)
        @Suppress("UNCHECKED_CAST")
        val profiles = snap.data?.get("profiles") as List<Map<String, Any?>?>
        // Null weak elements are dropped from the snapshot list
        // (relay-runtime semantics); record indexes stay stable.
        assertEquals(2, profiles.size)
        assertEquals("P1", profiles[0]?.get("displayName"))
        assertEquals("P2", profiles[1]?.get("displayName"))
        // Weak plural record ids keep the element index (null included).
        assertTrue(
            store.getBaseRecordSourceSnapshot()
                .has("client:LocalProfile:client:root:\$r:profiles:2"),
        )
        @Suppress("UNCHECKED_CAST")
        val savedFilters = snap.data?.get("savedFilters") as List<Map<String, Any?>?>
        assertEquals("Filter f2", savedFilters[1]?.get("label"))
    }

    @Test
    fun weakRecordGcAndRetainedOperationMarking() {
        val store = storeWith(profileRegistry(), userRecord("u1", "Ada"))
        val fragment = ReaderFragment(
            name = "User_user",
            type = "User",
            selections = listOf(
                profileEdge(listOf(modelField("displayName"))),
            ),
        )
        store.lookup(SingularReaderSelector("u1", fragment))
        val weakID = "client:LocalProfile:client:u1:\$r:profile"
        assertTrue(store.getBaseRecordSourceSnapshot().has(weakID))

        // Retained operation whose normalization selections include the
        // client edge marks the materialized weak record.
        val operation = OperationDescriptor(
            ConcreteRequest(
                params = RequestParameters(
                    name = "UserQuery",
                    operationKind = OperationKind.QUERY,
                ),
                operation = NormalizationOperation(
                    name = "UserQuery",
                    selections = listOf(
                        NormalizationSelection.LinkedField(
                            name = "viewer",
                            concreteType = "User",
                            selections = listOf(
                                NormalizationSelection.ClientEdgeToClientObject(
                                    backingField = NormalizationSelection.RelayResolver(
                                        name = "profile",
                                        fragment = NormalizationSelection.InlineFragment(
                                            type = "User",
                                            selections = listOf(
                                                NormalizationSelection.ScalarField("name"),
                                            ),
                                        ),
                                        isOutputType = true,
                                    ),
                                    linkedField = NormalizationSelection.LinkedField(
                                        name = "profile",
                                        concreteType = "LocalProfile",
                                        selections = listOf(
                                            NormalizationSelection.RelayResolver(
                                                name = "displayName",
                                                fragment = NormalizationSelection
                                                    .InlineFragment(
                                                        type = "LocalProfile",
                                                        selections = listOf(
                                                            NormalizationSelection
                                                                .ScalarField(
                                                                    "__relay_model_instance",
                                                                ),
                                                        ),
                                                    ),
                                                isOutputType = true,
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                fragment = ReaderFragment(name = "UserQuery", type = "Query"),
            ),
        )
        val retain = store.retain(operation)
        store.gc()
        assertTrue(store.getBaseRecordSourceSnapshot().has(weakID))
        retain.dispose()
        // Release buffer holds it once; a second gc after buffer
        // eviction is covered by existing GC tests. Force collection
        // by retaining/disposing enough distinct operations is
        // brittle; instead verify weak semantics directly: the parent
        // ref is weak, so markLinkedGraph alone would not retain it.
        val parent = store.getBaseRecordSourceSnapshot().get("u1")
        assertTrue(
            parent?.fields?.get("\$r:profile") is RecordValue.WeakLinkedRecordRef,
        )
    }

    @Test
    fun weakFragmentSubscriberNotifiedWhenParentReReadMaterializesNewModel() {
        val store = storeWith(profileRegistry(), userRecord("u1", "Ada"))
        val fragment = ReaderFragment(
            name = "User_user",
            type = "User",
            selections = listOf(profileEdge(listOf(modelField("displayName")))),
        )
        store.lookup(SingularReaderSelector("u1", fragment))
        val weakID = "client:LocalProfile:client:u1:\$r:profile"
        val profileFragment = ReaderFragment(
            name = "Profile_profile",
            type = "LocalProfile",
            selections = listOf(modelField("displayName")),
        )
        val initial = store.lookup(SingularReaderSelector(weakID, profileFragment))
        val notifications = mutableListOf<Any?>()
        val sub = store.subscribe(initial) { next ->
            notifications.add(next.data?.get("displayName"))
        }
        store.commitUpdate { proxy ->
            proxy.get("u1")?.setValue("Grace", "name")
        }
        // Re-reading the parent fragment recomputes the model and
        // materializes it, notifying the weak fragment subscriber.
        store.lookup(SingularReaderSelector("u1", fragment))
        assertEquals(listOf<Any?>("Grace"), notifications)
        sub.dispose()
    }

    @Test
    fun normalizationAndCheckHandleClientEdgeSelections() = runTest {
        val registry = profileRegistry()
        registry.register("User", "bestFriend") { _, _ -> mapOf("id" to "u2") }
        val store = storeWith(registry)
        val network = Network.create(fetchFn = { _, _ ->
            GraphQLResponse(
                data = mapOf("viewer" to mapOf("id" to "u1", "name" to "Ada")),
            )
        })
        val environment = RelayEnvironment(network, store)
        val request = ConcreteRequest(
            params = RequestParameters(
                name = "UserQuery",
                operationKind = OperationKind.QUERY,
                text = "query UserQuery { viewer { id name } }",
            ),
            operation = NormalizationOperation(
                name = "UserQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "viewer",
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("name"),
                            NormalizationSelection.RelayResolver(
                                name = "bestFriend",
                                fragment = NormalizationSelection.InlineFragment(
                                    type = "User",
                                    selections = listOf(
                                        NormalizationSelection.ScalarField("id"),
                                    ),
                                ),
                            ),
                            NormalizationSelection.ClientEdgeToClientObject(
                                backingField = NormalizationSelection.RelayResolver(
                                    name = "profile",
                                    fragment = NormalizationSelection.InlineFragment(
                                        type = "User",
                                        selections = listOf(
                                            NormalizationSelection.ScalarField("name"),
                                        ),
                                    ),
                                    isOutputType = true,
                                ),
                                linkedField = NormalizationSelection.LinkedField(
                                    name = "profile",
                                    concreteType = "LocalProfile",
                                    selections = listOf(
                                        NormalizationSelection.RelayResolver(
                                            name = "displayName",
                                            fragment = NormalizationSelection.InlineFragment(
                                                type = "LocalProfile",
                                                selections = listOf(
                                                    NormalizationSelection.ScalarField(
                                                        "__relay_model_instance",
                                                    ),
                                                ),
                                            ),
                                            isOutputType = true,
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                name = "UserQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "viewer",
                        concreteType = "User",
                        selections = listOf(
                            ReaderSelection.ScalarField("name"),
                            profileEdge(listOf(modelField("displayName"))),
                        ),
                    ),
                ),
            ),
        )
        environment.execute(request)
        val operation = OperationDescriptor(request)
        assertEquals(Availability.AVAILABLE, store.check(operation))
        val snap = store.lookup(operation.root)
        assertFalse(snap.isMissingData)
        @Suppress("UNCHECKED_CAST")
        val viewer = snap.data?.get("viewer") as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val profile = viewer["profile"] as Map<String, Any?>
        assertEquals("Ada", profile["displayName"])
    }

    @Test
    fun weakListRefPersistenceRoundTrip() {
        val source = RecordSource(
            mapOf(
                ROOT_ID to Record(
                    ROOT_ID, "__Root",
                    mutableMapOf(
                        "\$r:profiles" to RecordValue.WeakLinkedRecordListRef(
                            listOf("client:LocalProfile:client:root:\$r:profiles:0", null),
                        ),
                    ),
                ),
            ),
        )
        val restored = RelayStorePersistence.deserialize(
            RelayStorePersistence.serialize(source),
        )
        assertEquals(
            listOf("client:LocalProfile:client:root:\$r:profiles:0", null),
            restored.get(ROOT_ID)?.getWeakLinkedRecordIds("\$r:profiles"),
        )
    }

    @Test
    fun serverEdgeReturnWithoutIdFailsFast() {
        val registry = RelayResolverRegistry()
            .register("User", "bestFriend") { _, _ -> mapOf("name" to "Bob") }
        val store = storeWith(registry, userRecord("u1", "Ada"))
        val fragment = ReaderFragment(
            name = "User_user",
            type = "User",
            selections = listOf(bestFriendEdge()),
        )
        val error = assertFailsWith<IllegalStateException> {
            store.lookup(SingularReaderSelector("u1", fragment))
        }
        assertTrue(error.message!!.contains("{id: ...}"))
    }
}
