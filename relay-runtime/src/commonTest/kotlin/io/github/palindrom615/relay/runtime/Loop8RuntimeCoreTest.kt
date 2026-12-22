package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.environment.RelayLogEvent
import io.github.palindrom615.relay.runtime.handlers.AppendNodeHandler
import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.IncrementalPayload
import io.github.palindrom615.relay.runtime.network.IncrementalPending
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.network.QueryResponseCache
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.Availability
import io.github.palindrom615.relay.runtime.store.GcScheduler
import io.github.palindrom615.relay.runtime.store.HandleFieldPayload
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.OperationTracker
import io.github.palindrom615.relay.runtime.store.OptimisticUpdate
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordSourceProxy
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.RelayStorePersistence
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import io.github.palindrom615.relay.runtime.store.StorageKey
import io.github.palindrom615.relay.runtime.store.StreamingJsonNormalizer
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Loop8 runtime-core regression tests: subscriber/callback isolation,
 * absent-field normalization, resolver missing propagation, cache-key
 * collisions, GC/schedule edges, handler atomicity, incremental
 * integrity, and the LOW hardening items.
 */
class Loop8RuntimeCoreTest {

    private fun userFragment() = ReaderFragment(
        name = "Loop8User",
        type = "User",
        selections = listOf(
            ReaderSelection.ScalarField("id"),
            ReaderSelection.ScalarField("name"),
        ),
    )

    private fun storeWithUser(): RelayStore = RelayStore(
        RecordSource(
            mapOf(
                "u1" to Record(
                    "u1", "User",
                    mutableMapOf(
                        "id" to RecordValue.ScalarValue("u1"),
                        "name" to RecordValue.ScalarValue("Alice"),
                    ),
                ),
            ),
        ),
    )

    // ---- HIGH 1: subscriber/callback isolation ----

    @Test
    fun throwingSubscriberCallbackDoesNotBlockOthersOrPublishQueue() {
        val store = storeWithUser()
        val snap = store.lookup(SingularReaderSelector("u1", userFragment()))
        var goodCalls = 0
        store.subscribe(snap) { throw IllegalStateException("callback boom") }
        store.subscribe(snap) { goodCalls++ }

        store.publishQueue.commitUpdate { it.get("u1")?.setValue("Alicia", "name") }
        store.publishQueue.commitUpdate { it.get("u1")?.setValue("Alicia2", "name") }
        store.publishQueue.run()

        assertEquals(1, goodCalls, "second subscriber must still be notified")
        assertEquals(
            "Alicia2",
            store.lookup(SingularReaderSelector("u1", userFragment())).data?.get("name"),
            "queued follow-up work must still drain",
        )
    }

    @Test
    fun throwingSubscriberReadDoesNotLoseMergeOrOptimisticDisposable() {
        val store = storeWithUser()
        var failRead = false
        val frag = ReaderFragment(
            name = "Loop8Throwing",
            type = "User",
            selections = listOf(
                ReaderSelection.RelayResolver(
                    name = "greeting",
                    fragment = ReaderFragment(
                        "Loop8Throwing_dep", "User",
                        selections = listOf(ReaderSelection.ScalarField("name")),
                    ),
                    resolverFunction = {
                        if (failRead) throw IllegalStateException("resolver boom")
                        "hi ${it?.get("name")}"
                    },
                ),
            ),
        )
        val snap = store.lookup(SingularReaderSelector("u1", frag))
        var goodCalls = 0
        store.subscribe(snap) { }
        val goodSnap = store.lookup(SingularReaderSelector("u1", userFragment()))
        store.subscribe(goodSnap) { goodCalls++ }

        failRead = true
        // Merge applies, the throwing re-read is isolated, the other
        // subscriber still fires, and applyOptimisticUpdate returns a
        // Disposable that actually removes the layer.
        val disposable = store.applyOptimisticUpdate(
            OptimisticUpdate { it.get("u1")?.setValue("Optimistic", "name") },
        )
        assertEquals(1, goodCalls)
        assertEquals(
            "Optimistic",
            store.getRecordSourceSnapshot().get("u1")?.getScalar("name"),
        )
        failRead = false
        disposable.dispose()
        assertEquals(
            "Alice",
            store.getRecordSourceSnapshot().get("u1")?.getScalar("name"),
            "optimistic layer must be removable after isolated failure",
        )
    }

    @Test
    fun subscriberErrorsAreLoggedThroughEnvironmentLogger() = runTest {
        val events = mutableListOf<RelayLogEvent>()
        val network = Network.create(fetchFn = { _, _ -> GraphQLResponse() })
        val store = storeWithUser()
        RelayEnvironment(network, store, logger = { events.add(it) })
        val snap = store.lookup(SingularReaderSelector("u1", userFragment()))
        store.subscribe(snap) { throw IllegalStateException("callback boom") }
        store.commitUpdate { it.get("u1")?.setValue("Alicia", "name") }
        val errors = events.filterIsInstance<RelayLogEvent.StoreError>()
        assertEquals(1, errors.size)
        assertEquals("subscriber-callback", errors[0].context)
    }

    // ---- HIGH 2: absent fields ----

    private fun userOperation() = NormalizationOperation(
        name = "Loop8Query",
        selections = listOf(
            NormalizationSelection.LinkedField(
                name = "user",
                concreteType = "User",
                selections = listOf(
                    NormalizationSelection.ScalarField("id"),
                    NormalizationSelection.ScalarField("name"),
                    NormalizationSelection.ScalarField("bio"),
                    NormalizationSelection.LinkedField(
                        name = "friends", plural = true, concreteType = "User",
                        selections = listOf(NormalizationSelection.ScalarField("id")),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun absentFieldsAreNotWrittenByTreeNormalizer() {
        val source = RecordSource()
        RelayResponseNormalizer(source).normalize(
            userOperation(), emptyMap(),
            mapOf("user" to mapOf("id" to "u1", "name" to "Alice", "bio" to "hi")),
        )
        // Partial payload: bio/friends absent must not wipe the cache.
        RelayResponseNormalizer(source).normalize(
            userOperation(), emptyMap(),
            mapOf("user" to mapOf("id" to "u1", "name" to "Alicia")),
        )
        val record = source.get("u1")!!
        assertEquals("Alicia", record.getScalar("name"))
        assertEquals("hi", record.getScalar("bio"), "absent scalar must keep cached value")
        assertFalse(record.fields.containsKey("friends"), "absent plural must not write []")
    }

    @Test
    fun absentFieldsAreNotWrittenByStreamingNormalizer() {
        val source = RecordSource()
        val normalizer = StreamingJsonNormalizer(source)
        normalizer.normalizeDataJson(
            userOperation(), emptyMap(),
            """{"user":{"id":"u1","name":"Alice","bio":"hi","friends":[{"id":"u2"}]}}""",
        )
        normalizer.normalizeDataJson(
            userOperation(), emptyMap(),
            """{"user":{"id":"u1","name":"Alicia"}}""",
        )
        val record = source.get("u1")!!
        assertEquals("hi", record.getScalar("bio"))
        assertEquals(listOf("u2"), record.getLinkedRecordIds("friends"))
    }

    @Test
    fun explicitNullStillClearsAndPluralNullReadsAsNull() {
        val source = RecordSource()
        RelayResponseNormalizer(source).normalize(
            userOperation(), emptyMap(),
            mapOf(
                "user" to mapOf(
                    "id" to "u1", "name" to "Alice", "bio" to null, "friends" to null,
                ),
            ),
        )
        val record = source.get("u1")!!
        assertTrue(record.fields.containsKey("bio"))
        assertNull(record.getScalar("bio"))
        assertTrue(record.fields.containsKey("friends"))
        assertNull(record.getLinkedRecordIds("friends"), "explicit null plural is not []")

        val streamingSource = RecordSource()
        StreamingJsonNormalizer(streamingSource).normalizeDataJson(
            userOperation(), emptyMap(),
            """{"user":{"id":"u1","name":"Alice","bio":null,"friends":null}}""",
        )
        val streamed = streamingSource.get("u1")!!
        assertEquals(record.fields.keys, streamed.fields.keys)
        assertNull(streamed.getLinkedRecordIds("friends"))
    }

    @Test
    fun checkReportsMissingForAbsentField() {
        val request = ConcreteRequest(
            params = RequestParameters("Loop8Query", OperationKind.QUERY),
            operation = userOperation(),
            fragment = ReaderFragment(
                "Loop8Query", "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "user",
                        selections = listOf(
                            ReaderSelection.ScalarField("id"),
                            ReaderSelection.ScalarField("name"),
                            ReaderSelection.ScalarField("bio"),
                        ),
                    ),
                ),
            ),
        )
        val store = RelayStore()
        val source = RecordSource()
        RelayResponseNormalizer(source).normalize(
            userOperation(), emptyMap(),
            mapOf("user" to mapOf("id" to "u1", "name" to "Alice")),
        )
        store.publish(source)
        assertEquals(
            Availability.MISSING,
            store.check(OperationDescriptor(request)),
            "absent bio must be missing, not present-as-null",
        )
    }

    // ---- HIGH 3: resolver root fragment missing ----

    @Test
    fun resolverDependencyMissingPropagatesToSnapshot() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "u1" to Record(
                        "u1", "User",
                        mutableMapOf("id" to RecordValue.ScalarValue("u1")),
                    ),
                ),
            ),
        )
        val frag = ReaderFragment(
            name = "Loop8Resolver",
            type = "User",
            selections = listOf(
                ReaderSelection.RelayResolver(
                    name = "greeting",
                    fragment = ReaderFragment(
                        "Loop8Resolver_dep", "User",
                        selections = listOf(ReaderSelection.ScalarField("name")),
                    ),
                    resolverFunction = { "hi ${it?.get("name")}" },
                ),
            ),
        )
        val snap = store.lookup(SingularReaderSelector("u1", frag))
        assertTrue(snap.isMissingData, "absent resolver dependency must mark snapshot missing")
        assertFalse(snap.isMissingOnlyClientEdges)
    }

    // ---- HIGH 4: cache/dedup key collisions ----

    @Test
    fun storageKeyEscapesQuotes() {
        val a = StorageKey.format("f", mapOf("a" to "x\",b:\"y"))
        val b = StorageKey.format("f", mapOf("a" to "x", "b" to "y"))
        assertFalse(a == b, "escaped storage keys must not collide: $a vs $b")
        assertEquals(
            "f(a:\"x\\\",b:\\\"y\")", a,
        )
    }

    @Test
    fun queryCacheDistinguishesNullArgFromAbsentAndQuoteInjection() {
        val cache = QueryResponseCache(size = 10, ttlMs = 60_000)
        val response = GraphQLResponse(data = mapOf("ok" to true))
        cache.set("Q", mapOf("a" to null), response)
        assertNull(cache.get("Q", emptyMap()), "{a:null} must not hit {} entry")
        assertNotNull(cache.get("Q", mapOf("a" to null)))
        cache.set("Q", mapOf("a" to "x\",b:\"y"), response)
        assertNull(cache.get("Q", mapOf("a" to "x", "b" to "y")))
    }

    // ---- MEDIUM: GC / schedule / typename ----

    @Test
    fun gcSweepsUnretainedQueryRootLikeRelayRuntime() {
        // relay-runtime 21.0.1 RelayModernStore._collect marks only
        // retained operation roots (plus release buffer); the query root
        // created by initializeRecordSource at construction is swept
        // when nothing retains it (golden trace gc-retain steps 8-9:
        // store {} and check=missing). Loop8 seeded GC with ROOT_ID,
        // which preserved the root record with dangling refs to swept
        // records instead. Local/client-extension state on the root is
        // swept with it, exactly as in JS; retaining the operation (or
        // an active subscriber, a Kotlin-only protection) keeps it.
        val operation = NormalizationOperation(
            name = "Loop8GcRootQuery",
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
        )
        val request = ConcreteRequest(
            params = RequestParameters("Loop8GcRootQuery", OperationKind.QUERY),
            operation = operation,
            fragment = ReaderFragment(
                "Loop8GcRootQuery", "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "user",
                        selections = listOf(
                            ReaderSelection.ScalarField("id"),
                            ReaderSelection.ScalarField("name"),
                        ),
                    ),
                ),
            ),
        )
        fun publishUser(store: RelayStore) {
            val source = RecordSource()
            RelayResponseNormalizer(source).normalize(
                operation, emptyMap(),
                mapOf("user" to mapOf("id" to "u1", "name" to "Alice")),
            )
            store.publish(source)
        }
        val store = RelayStore(gcReleaseBufferSize = 0)
        publishUser(store)
        store.commitUpdate { it.getRoot().setValue(3, "localCounter") }
        assertEquals(Availability.AVAILABLE, store.check(OperationDescriptor(request)))

        // Retained: root and its selected graph survive GC.
        val retain = store.retain(OperationDescriptor(request))
        store.gc()
        assertNotNull(store.getRecordSourceSnapshot().get(ROOT_ID))
        assertNotNull(store.getRecordSourceSnapshot().get("u1"))
        retain.dispose()

        // Unretained: root (with localCounter) and u1 are swept; no
        // dangling root record remains.
        store.gc()
        assertNull(store.getRecordSourceSnapshot().get(ROOT_ID))
        assertNull(store.getRecordSourceSnapshot().get("u1"))
        assertEquals(0, store.getRecordSourceSnapshot().size())

        // Reads/checks against a swept root report missing, not crash.
        val snap = store.lookup(SingularReaderSelector(ROOT_ID, request.fragment))
        assertTrue(snap.isMissingData)
        assertEquals(Availability.MISSING, store.check(OperationDescriptor(request)))

        // Next publish recreates the root (normalizer + merge create
        // absent records), as in JS.
        publishUser(store)
        assertNotNull(store.getRecordSourceSnapshot().get(ROOT_ID))
        assertEquals(Availability.AVAILABLE, store.check(OperationDescriptor(request)))

        // After another sweep, commitUpdate's getRoot() recreates it,
        // mirroring RelayRecordSourceProxy.getRoot in JS.
        store.gc()
        assertNull(store.getRecordSourceSnapshot().get(ROOT_ID))
        store.commitUpdate { it.getRoot().setValue(42, "localCounter") }
        assertEquals(
            42,
            store.getRecordSourceSnapshot().get(ROOT_ID)?.getScalar("localCounter"),
        )
    }

    @Test
    fun scheduledGcDefersWhenHoldTakenAfterScheduling() {
        val tasks = mutableListOf<() -> Unit>()
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "orphan" to Record("orphan", "User", mutableMapOf()),
                ),
            ),
            gcScheduler = GcScheduler { tasks.add(it) },
        )
        store.scheduleGC()
        val hold = store.holdGC()
        tasks.removeAt(0).invoke()
        assertNotNull(
            store.getRecordSourceSnapshot().get("orphan"),
            "hold taken after scheduling must defer the scheduled GC",
        )
        hold.dispose()
        // Hold release reschedules; running it sweeps the orphan.
        assertEquals(1, tasks.size)
        tasks.removeAt(0).invoke()
        assertNull(store.getRecordSourceSnapshot().get("orphan"))
        // Unretained query root is swept too (relay-runtime parity;
        // see gcSweepsUnretainedQueryRootLikeRelayRuntime).
        assertNull(store.getRecordSourceSnapshot().get(ROOT_ID))
    }

    @Test
    fun throwingGcSchedulerDoesNotStickScheduledFlag() {
        var attempts = 0
        val tasks = mutableListOf<() -> Unit>()
        val store = RelayStore(
            gcScheduler = GcScheduler { task ->
                attempts++
                if (attempts == 1) throw IllegalStateException("scheduler boom")
                tasks.add(task)
            },
        )
        store.scheduleGC()
        store.scheduleGC()
        assertEquals(2, attempts, "second scheduleGC must retry after scheduler failure")
        assertEquals(1, tasks.size)
    }

    @Test
    fun typenameChangeOnRepublishIsApplied() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "n1" to Record(
                        "n1", "User",
                        mutableMapOf("name" to RecordValue.ScalarValue("Alice")),
                    ),
                ),
            ),
        )
        store.publish(
            RecordSource(
                mapOf(
                    "n1" to Record(
                        "n1", "AdminUser",
                        mutableMapOf(
                            "__typename" to RecordValue.ScalarValue("AdminUser"),
                            "level" to RecordValue.ScalarValue(3),
                        ),
                    ),
                ),
            ),
        )
        val record = store.getRecordSourceSnapshot().get("n1")!!
        assertEquals("AdminUser", record.typename)
        assertEquals("Alice", record.getScalar("name"), "merged fields are preserved")
        assertEquals(3, record.getScalar("level"))
    }

    // ---- MEDIUM: handlers ----

    @Test
    fun connectionRejectionLeavesClientConnectionUntouched() {
        val source = RecordSource(
            mapOf(
                ROOT_ID to Record(
                    ROOT_ID, ROOT_TYPE,
                    mutableMapOf("friends(first:2)" to RecordValue.LinkedRecordRef("conn1")),
                ),
                "conn1" to Record(
                    "conn1", "FriendsConnection",
                    mutableMapOf(
                        "edges" to RecordValue.LinkedRecordListRef(listOf("e1")),
                        "pageInfo" to RecordValue.LinkedRecordRef("pi1"),
                        "totalCount" to RecordValue.ScalarValue(10),
                    ),
                ),
                "e1" to Record(
                    "e1", "FriendsEdge",
                    mutableMapOf(
                        "cursor" to RecordValue.ScalarValue("c1"),
                        "node" to RecordValue.LinkedRecordRef("n1"),
                    ),
                ),
                "n1" to Record("n1", "User", mutableMapOf("id" to RecordValue.ScalarValue("n1"))),
                "pi1" to Record(
                    "pi1", "PageInfo",
                    mutableMapOf(
                        "hasNextPage" to RecordValue.ScalarValue(true),
                        "endCursor" to RecordValue.ScalarValue("c1"),
                        "hasPreviousPage" to RecordValue.ScalarValue(false),
                        "startCursor" to RecordValue.ScalarValue("c1"),
                    ),
                ),
            ),
        )
        val proxy = RecordSourceProxy(source)
        ConnectionHandler.update(
            proxy,
            HandleFieldPayload(
                dataID = ROOT_ID,
                fieldKey = "friends(first:2)",
                handleKey = "__Friends_friends_connection",
                handle = ConnectionHandler.HANDLE_NAME,
                args = mapOf("first" to 2),
                filters = null,
            ),
        )
        val clientConnID = ConnectionHandler.getConnectionID(ROOT_ID, "Friends_friends")
        val beforeIDs = source.getRecordIDs()
        val counterBefore = source.get(clientConnID)?.getScalar("__connection_next_edge_index")

        // Second page fetched from the wrong cursor: rejected.
        source.set("n2", Record("n2", "User", mutableMapOf("id" to RecordValue.ScalarValue("n2"))))
        source.set(
            "e2", Record(
                "e2", "FriendsEdge",
                mutableMapOf(
                    "cursor" to RecordValue.ScalarValue("c2"),
                    "node" to RecordValue.LinkedRecordRef("n2"),
                ),
            ),
        )
        source.set(
            "pi2", Record(
                "pi2", "PageInfo",
                mutableMapOf(
                    "hasNextPage" to RecordValue.ScalarValue(false),
                    "endCursor" to RecordValue.ScalarValue("c2"),
                ),
            ),
        )
        source.set(
            "conn2", Record(
                "conn2", "FriendsConnection",
                mutableMapOf(
                    "edges" to RecordValue.LinkedRecordListRef(listOf("e2")),
                    "pageInfo" to RecordValue.LinkedRecordRef("pi2"),
                    "totalCount" to RecordValue.ScalarValue(99),
                ),
            ),
        )
        source.get(ROOT_ID)!!.setLinkedRecordId("friends(after:\"wrong\",first:1)", "conn2")
        ConnectionHandler.update(
            proxy,
            HandleFieldPayload(
                dataID = ROOT_ID,
                fieldKey = "friends(after:\"wrong\",first:1)",
                handleKey = "__Friends_friends_connection",
                handle = ConnectionHandler.HANDLE_NAME,
                args = mapOf("after" to "wrong", "first" to 1),
                filters = null,
            ),
        )

        val clientConn = source.get(clientConnID)!!
        assertEquals(
            counterBefore, clientConn.getScalar("__connection_next_edge_index"),
            "rejection must not consume edge-index counter",
        )
        assertEquals(10, clientConn.getScalar("totalCount"), "rejection must not copy server fields")
        val orphanEdges = source.getRecordIDs() - beforeIDs - setOf("n2", "e2", "pi2", "conn2")
        assertTrue(orphanEdges.isEmpty(), "rejection must not clone orphan edges: $orphanEdges")
    }

    @Test
    fun appendNodeDoesNotDuplicateExistingNode() {
        val source = RecordSource(
            mapOf(
                ROOT_ID to Record(
                    ROOT_ID, ROOT_TYPE,
                    mutableMapOf("newFriend" to RecordValue.LinkedRecordRef("n1")),
                ),
                "conn" to Record(
                    "conn", "FriendsConnection",
                    mutableMapOf("edges" to RecordValue.LinkedRecordListRef(emptyList())),
                ),
                "n1" to Record("n1", "User", mutableMapOf("id" to RecordValue.ScalarValue("n1"))),
            ),
        )
        val proxy = RecordSourceProxy(source)
        val payload = HandleFieldPayload(
            dataID = ROOT_ID,
            fieldKey = "newFriend",
            handleKey = "__appendNode",
            handle = AppendNodeHandler.HANDLE_NAME,
            args = mapOf("connections" to listOf("conn"), "edgeTypeName" to "FriendsEdge"),
            filters = null,
        )
        AppendNodeHandler.update(proxy, payload)
        AppendNodeHandler.update(proxy, payload)
        assertEquals(1, source.get("conn")!!.getLinkedRecordIds("edges")!!.size)
    }

    // ---- MEDIUM: environment / reader ----

    @Test
    fun unknownHandlerFailsFast() = runTest {
        val request = ConcreteRequest(
            params = RequestParameters("Loop8HandleQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "Loop8HandleQuery",
                selections = listOf(
                    NormalizationSelection.ScalarField("id"),
                    NormalizationSelection.ScalarHandle(
                        name = "id", handle = "noSuchHandle", key = "id",
                    ),
                ),
            ),
            fragment = ReaderFragment("Loop8HandleQuery", "Query"),
        )
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse(data = mapOf("id" to "x1")) },
        )
        val env = RelayEnvironment(network)
        assertFailsWith<IllegalStateException> { env.execute(request) }
    }

    @Test
    fun catchRethrowsCancellation() {
        val store = storeWithUser()
        val frag = ReaderFragment(
            name = "Loop8Catch",
            type = "User",
            selections = listOf(
                ReaderSelection.CatchField(
                    field = ReaderSelection.RelayResolver(
                        name = "boom",
                        fragment = ReaderFragment(
                            "Loop8Catch_dep", "User",
                            selections = listOf(ReaderSelection.ScalarField("name")),
                        ),
                        resolverFunction = { throw CancellationException("cancelled") },
                    ),
                ),
            ),
        )
        assertFailsWith<CancellationException> {
            store.lookup(SingularReaderSelector("u1", frag))
        }
    }

    @Test
    fun duplicateFieldErrorsAreStoredOnce() = runTest {
        val request = ConcreteRequest(
            params = RequestParameters("Loop8ErrQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "Loop8ErrQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "user", concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("name"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment("Loop8ErrQuery", "Query"),
        )
        val error = GraphQLError(message = "name failed", path = listOf("user", "name"))
        val network = Network.create(
            fetchFn = { _, _ ->
                GraphQLResponse(
                    data = mapOf("user" to mapOf("id" to "u1", "name" to null)),
                    errors = listOf(error, error),
                )
            },
        )
        val env = RelayEnvironment(network)
        env.execute(request)
        @Suppress("UNCHECKED_CAST")
        val stored = env.store.getRecordSourceSnapshot().get("u1")
            ?.getScalar("__errors") as? Map<String, List<Map<String, Any?>>>
        assertEquals(1, stored?.get("name")?.size)
    }

    // ---- MEDIUM: incremental integrity ----

    private fun deferRequest() = ConcreteRequest(
        params = RequestParameters("Loop8DeferQuery", OperationKind.QUERY),
        operation = NormalizationOperation(
            name = "Loop8DeferQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "user", concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("name"),
                        NormalizationSelection.ScalarField("bio"),
                    ),
                ),
            ),
        ),
        fragment = ReaderFragment("Loop8DeferQuery", "Query"),
    )

    @Test
    fun truncatedIncrementalStreamFails() = runTest {
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flowOf(
                    GraphQLResponse(
                        data = mapOf("user" to mapOf("id" to "u1", "name" to "Alice")),
                        hasNext = true,
                    ),
                )
            },
        )
        val env = RelayEnvironment(network)
        assertFailsWith<IllegalStateException> {
            env.executeIncremental(deferRequest()).collect()
        }
    }

    @Test
    fun emptyIncrementalStreamFails() = runTest {
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ -> flowOf() },
        )
        val env = RelayEnvironment(network)
        assertFailsWith<IllegalStateException> {
            env.executeIncremental(deferRequest()).collect()
        }
    }

    @Test
    fun unknownPendingIdFailsInsteadOfMisMerging() = runTest {
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flowOf(
                    GraphQLResponse(
                        data = mapOf("user" to mapOf("id" to "u1", "name" to "Alice")),
                        hasNext = true,
                        pending = listOf(IncrementalPending(id = "0", path = listOf("user"))),
                    ),
                    GraphQLResponse(
                        incremental = listOf(
                            IncrementalPayload(id = "9", data = mapOf("bio" to "wrong")),
                        ),
                        hasNext = false,
                    ),
                )
            },
        )
        val env = RelayEnvironment(network)
        assertFailsWith<IllegalStateException> {
            env.executeIncremental(deferRequest()).collect()
        }
        assertNull(env.store.getRecordSourceSnapshot().get(ROOT_ID)?.getScalar("bio"))
    }

    @Test
    fun unresolvableIncrementalPathLeavesNoPhantomRecords() = runTest {
        val request = ConcreteRequest(
            params = RequestParameters("Loop8PhantomQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "Loop8PhantomQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "user", concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.LinkedField(
                                name = "bestFriend", concreteType = "User",
                                selections = listOf(
                                    NormalizationSelection.ScalarField("id"),
                                    NormalizationSelection.LinkedField(
                                        name = "friends", plural = true,
                                        concreteType = "User",
                                        selections = listOf(
                                            NormalizationSelection.ScalarField("id"),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment("Loop8PhantomQuery", "Query"),
        )
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flowOf(
                    GraphQLResponse(
                        data = mapOf("user" to mapOf("id" to "u1")),
                        hasNext = true,
                    ),
                    GraphQLResponse(
                        incremental = listOf(
                            // bestFriend is absent: path resolution would
                            // create+link it, then index 5 fails.
                            IncrementalPayload(
                                path = listOf("user", "bestFriend", "friends", 5),
                                data = mapOf("id" to "u9"),
                            ),
                        ),
                        hasNext = false,
                    ),
                )
            },
        )
        val env = RelayEnvironment(network)
        env.executeIncremental(request).collect()
        val snapshot = env.store.getRecordSourceSnapshot()
        assertNull(snapshot.get("u9"), "phantom record must not be created")
        assertNull(
            snapshot.get("u1")?.fields?.get("bestFriend"),
            "created-then-abandoned link must be rolled back",
        )
    }

    // ---- LOW ----

    @Test
    fun duplicateJsonKeyRunsHandlerOnce() {
        val operation = NormalizationOperation(
            name = "Loop8Dup",
            selections = listOf(
                NormalizationSelection.ScalarField("id"),
                NormalizationSelection.ScalarHandle(
                    name = "id", handle = "deleteRecord", key = "id",
                ),
            ),
        )
        val result = StreamingJsonNormalizer(RecordSource()).normalizeDataJson(
            operation, emptyMap(), """{"id":"a","id":"b"}""",
        )
        assertEquals(1, result.handlePayloads.size)
        assertEquals("b", result.handlePayloads[0].fieldValue)
    }

    @Test
    fun operationTrackerPrunesCompletedOwners() {
        val tracker = OperationTracker()
        val request = ConcreteRequest(
            params = RequestParameters("Loop8Track", OperationKind.QUERY),
            operation = NormalizationOperation("Loop8Track"),
            fragment = ReaderFragment("Loop8Track", "Query"),
        )
        val owner = OperationDescriptor(request)
        tracker.update(owner, setOf(owner))
        assertTrue(tracker.isPending(owner))
        tracker.complete(owner)
        assertFalse(tracker.isPending(owner))
        // A fresh flow is created on demand after pruning.
        assertTrue(tracker.getPendingOperationsAffectingOwner(owner).value.isEmpty())
    }

    @Test
    fun graphQLResponseToStringRedactsDataAndHeaders() {
        val response = GraphQLResponse(
            data = mapOf("secretField" to "s3cr3t-value"),
            httpHeaders = mapOf("set-cookie" to listOf("session=abc123")),
            httpStatus = 200,
        )
        val text = response.toString()
        assertFalse(text.contains("s3cr3t-value"), text)
        assertFalse(text.contains("abc123"), text)
    }

    @Test
    fun persistenceMalformedSnapshotThrowsIllegalArgument() {
        assertFailsWith<IllegalArgumentException> {
            RelayStorePersistence.deserialize("""{"version":99,"records":{}}""")
        }
        assertFailsWith<IllegalArgumentException> {
            RelayStorePersistence.deserialize(
                """{"version":2,"records":{"u1":{"typename":"User","fields":{"friends":{"k":"l","v":42}}}}}""",
            )
        }
    }

    @Test
    fun deeplyNestedJsonIsRejectedCleanly() {
        val nested = "[".repeat(20000) + "]".repeat(20000)
        val deep = "{\"version\":2,\"records\":{\"u1\":{\"typename\":\"User\"," +
            "\"fields\":{\"x\":{\"k\":\"s\",\"v\":{\"t\":\"list\",\"v\":" +
            nested + "}}}}}}"
        assertFailsWith<IllegalArgumentException> {
            RelayStorePersistence.deserialize(deep)
        }
    }

    @Test
    fun subscriptionIndexDoesNotLeakWhenSeenRecordsChangeWithSameData() {
        // bestFriend switches u2 -> u3 with identical selected data:
        // data is recycled-identical, but seenRecords change. The
        // stored snapshot must advance too, or dispose unindexes the
        // stale seen set and the disposed subscriber keeps firing.
        fun user(id: String, friend: String) = Record(
            id, "User",
            mutableMapOf(
                "id" to RecordValue.ScalarValue(id),
                "name" to RecordValue.ScalarValue("Same"),
                "bestFriend" to RecordValue.LinkedRecordRef(friend),
            ),
        )
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "u1" to user("u1", "u2"),
                    "u2" to user("u2", "u2"),
                    "u3" to user("u3", "u3"),
                ),
            ),
        )
        val frag = ReaderFragment(
            name = "Loop8Friend",
            type = "User",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "bestFriend",
                    selections = listOf(ReaderSelection.ScalarField("name")),
                ),
            ),
        )
        val snap = store.lookup(SingularReaderSelector("u1", frag))
        var calls = 0
        val sub = store.subscribe(snap) { calls++ }
        // Keep another subscriber registered: with zero subscribers
        // collectNotifications early-returns and hides the leak.
        store.subscribe(store.lookup(SingularReaderSelector("u2", userFragment()))) { }
        store.commitUpdate { proxy -> proxy.get("u1")?.setLinkedRecord(proxy.get("u3"), "bestFriend") }
        val callsAfterSwitch = calls
        sub.dispose()
        store.commitUpdate { it.get("u3")?.setValue("Changed", "name") }
        assertEquals(
            callsAfterSwitch, calls,
            "disposed subscriber must not fire via a leaked index entry",
        )
    }

    @Test
    fun copyFieldsFromDoesNotAliasSourceContainers() {
        val source = RecordSource()
        val proxy = RecordSourceProxy(source)
        val a = proxy.create("a", "User")
        a.setValue(mutableListOf("x"), "tags")
        a.setLinkedRecordIds(mutableListOf("u2"), "friends")
        val b = proxy.create("b", "User")
        b.copyFieldsFrom(a)
        @Suppress("UNCHECKED_CAST")
        (source.get("b")!!.getScalar("tags") as MutableList<String>).add("y")
        // The cloned linked list may be immutable after copying; either
        // way mutating it must not reach the source record.
        runCatching {
            @Suppress("UNCHECKED_CAST")
            (source.get("b")!!.getLinkedRecordIds("friends") as MutableList<String?>).add("u3")
        }
        assertEquals(listOf("x"), source.get("a")!!.getScalar("tags"))
        assertEquals(listOf("u2"), source.get("a")!!.getLinkedRecordIds("friends"))
    }

    @Test
    fun hugeIncrementalPathIndexDoesNotAllocateGiantList() = runTest {
        val request = ConcreteRequest(
            params = RequestParameters(
                "Loop8HugeIndexQuery", OperationKind.QUERY,
                text = "query Loop8HugeIndexQuery { user { ...F @defer } }",
            ),
            operation = deferRequest().operation,
            fragment = ReaderFragment("Loop8HugeIndexQuery", "Query"),
        )
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flowOf(
                    GraphQLResponse(
                        data = mapOf(
                            "user" to mapOf(
                                "id" to "u1", "name" to "Alice",
                                "friends" to listOf(mapOf("id" to "u2")),
                            ),
                        ),
                        hasNext = true,
                    ),
                    GraphQLResponse(
                        incremental = listOf(
                            IncrementalPayload(
                                path = listOf("user", "friends", 50_000_000),
                                data = mapOf("bio" to "x"),
                            ),
                        ),
                        hasNext = false,
                    ),
                )
            },
        )
        val env = RelayEnvironment(network)
        val merged = env.execute(request)
        @Suppress("UNCHECKED_CAST")
        val friends = (merged.data?.get("user") as? Map<String, Any?>)
            ?.get("friends") as? List<*>
        assertEquals(1, friends?.size, "huge index must not null-pad the merged list")
    }

}
