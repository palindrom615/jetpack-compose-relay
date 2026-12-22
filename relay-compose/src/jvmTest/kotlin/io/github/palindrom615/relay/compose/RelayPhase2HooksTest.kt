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
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayRefetchableFragment
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Ported from Meta Relay `useRefetchableFragment-test.js` & `usePreloadedQuery-test.js`.
 */
@OptIn(ExperimentalTestApi::class)
class RelayPhase2HooksTest {

    interface StatusKey : FragmentRef<String>

    @Test
    fun useRefetchableFragmentRefetchesAndUpdatesData() = runComposeUiTest {
        var version = 1
        val refetchQuery = object : RelayQuery<String> {
            override val request = ConcreteRequest(
                params = RequestParameters("StatusRefetchQuery", OperationKind.QUERY),
                operation = NormalizationOperation("StatusRefetchQuery", selections = listOf(NormalizationSelection.ScalarField("status"))),
                fragment = ReaderFragment("StatusRefetchQuery", "Query", selections = listOf(ReaderSelection.ScalarField("status"))),
            )
            override fun parseData(raw: Map<String, Any?>): String = (raw["status"] as? String).orEmpty()
        }

        val fragment = object : RelayRefetchableFragment<StatusKey, String> {
            override val refetchQuery = refetchQuery
            override val fragment = ReaderFragment("Status_root", "Query", selections = listOf(ReaderSelection.ScalarField("status")))
            override fun parseData(raw: Map<String, Any?>): String = (raw["status"] as? String).orEmpty()
        }

        val store = RelayStore(
            RecordSource(mapOf(ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("status" to RecordValue.ScalarValue("v1"))))),
        )
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                version++
                GraphQLResponse(data = mapOf("status" to "v$version"))
            }),
            store = store,
        )

        val ref = DefaultFragmentRef<String>(ROOT_ID, mapOf("Status_root" to emptyMap()))
        val key = object : StatusKey, FragmentRef<String> by ref {}
        var latestStatus = ""
        var refetchFn: RefetchFn? = null

        setContent {
            RelayEnvironmentProvider(env) {
                val (status, refetch) = useRefetchableFragment(fragment, key)
                latestStatus = status
                refetchFn = refetch
            }
        }
        waitForIdle()
        assertEquals("v1", latestStatus)

        refetchFn!!.invoke(emptyMap(), FetchPolicy.NETWORK_ONLY)
        waitUntil(timeoutMillis = 5_000L) { latestStatus == "v2" }
        assertEquals("v2", latestStatus)
    }

    @Test
    fun loadQueryAndUsePreloadedQueryRenderAsYouFetch() = runComposeUiTest {
        val query = object : RelayQuery<String> {
            override val request = ConcreteRequest(
                params = RequestParameters("PreloadQuery", OperationKind.QUERY),
                operation = NormalizationOperation("PreloadQuery", selections = listOf(NormalizationSelection.ScalarField("title"))),
                fragment = ReaderFragment("PreloadQuery", "Query", selections = listOf(ReaderSelection.ScalarField("title"))),
            )
            override fun parseData(raw: Map<String, Any?>): String = (raw["title"] as? String).orEmpty()
        }

        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> GraphQLResponse(data = mapOf("title" to "Preloaded!")) }),
        )

        val preloaded = loadQuery(env, CoroutineScope(Dispatchers.Default), query)
        var result: QueryResult<String>? = null

        setContent {
            RelayEnvironmentProvider(env) {
                result = usePreloadedQuery(query, preloaded)
            }
        }
        waitForIdle()
        assertEquals("Preloaded!", assertIs<QueryResult.Success<String>>(result).data)
        preloaded.dispose()
    }

    @Test
    fun useQueryLoaderLoadsAndDisposesPreloadedQueryOnDemand() = runComposeUiTest {
        val query = object : RelayQuery<String> {
            override val request = ConcreteRequest(
                params = RequestParameters("LoaderQuery", OperationKind.QUERY),
                operation = NormalizationOperation("LoaderQuery", selections = listOf(NormalizationSelection.ScalarField("msg"))),
                fragment = ReaderFragment("LoaderQuery", "Query", selections = listOf(ReaderSelection.ScalarField("msg"))),
            )
            override fun parseData(raw: Map<String, Any?>): String = (raw["msg"] as? String).orEmpty()
        }
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> GraphQLResponse(data = mapOf("msg" to "Loaded via loader!")) }),
        )

        var loader: QueryLoader<String>? = null
        var result: QueryResult<String>? = null

        setContent {
            RelayEnvironmentProvider(env) {
                val ql = useQueryLoader(query)
                loader = ql
                ql.queryRef?.let { ref ->
                    result = usePreloadedQuery(query, ref)
                }
            }
        }
        waitForIdle()
        kotlin.test.assertNull(loader!!.queryRef)

        loader!!.loadQuery(emptyMap(), FetchPolicy.NETWORK_ONLY)
        waitUntil(timeoutMillis = 5_000L) { result is QueryResult.Success }
        assertEquals("Loaded via loader!", assertIs<QueryResult.Success<String>>(result).data)

        loader!!.disposeQuery()
        waitForIdle()
        kotlin.test.assertNull(loader!!.queryRef)
    }
}
