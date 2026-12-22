package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.environment.RelayLogEvent
import io.github.palindrom615.relay.runtime.environment.RelayLogger
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.network.GraphQLErrorPolicy
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.CatchTo
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.FieldErrorException
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayResult
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.query.RequiredAction
import io.github.palindrom615.relay.runtime.query.RequiredFieldMissingException
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayReader
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Loop6 L6-4/L6-5: `@throwOnFieldError` / semantic nullability read
 * behavior and `@required` action-aware reading. Semantics verified
 * against relay-runtime 21.0.1 (JS): THROW throws with path+owner,
 * LOG logs `missing_required_field.log` and nulls the parent, NONE
 * nulls the parent silently, `@throwOnFieldError` throws on any
 * stored field error, and `@catch` converts field errors even under
 * `@throwOnFieldError`.
 */
class SemanticNullabilityRequiredTest {

    private fun userSource(
        bio: Any? = "hi",
        nickname: Any? = "annie",
        errors: Map<String, List<Map<String, Any?>>>? = null,
    ): RecordSource {
        val fields = mutableMapOf<String, RecordValue>(
            "id" to RecordValue.ScalarValue("u1"),
            "bio" to RecordValue.ScalarValue(bio),
            "nickname" to RecordValue.ScalarValue(nickname),
            "viewer" to RecordValue.LinkedRecordRef("u1"),
        )
        if (errors != null) fields["__errors"] = RecordValue.ScalarValue(errors)
        return RecordSource(
            mapOf(
                ROOT_ID to Record(
                    ROOT_ID, ROOT_TYPE,
                    mutableMapOf("viewer" to RecordValue.LinkedRecordRef("u1")),
                ),
                "u1" to Record("u1", "User", fields),
            ),
        )
    }

    private fun requiredQuery(action: RequiredAction): ReaderFragment = ReaderFragment(
        name = "RequiredQuery",
        type = "Query",
        selections = listOf(
            ReaderSelection.LinkedField(
                name = "viewer",
                concreteType = "User",
                selections = listOf(
                    ReaderSelection.ScalarField("id"),
                    ReaderSelection.RequiredField(
                        field = ReaderSelection.ScalarField("bio"),
                        action = action,
                        path = "",
                    ),
                ),
            ),
        ),
    )

    @Test
    fun requiredLogLogsAndNullsParent() {
        val events = mutableListOf<RelayLogEvent>()
        val snap = RelayReader(userSource(bio = null), logger = RelayLogger { events.add(it) })
            .read(SingularReaderSelector(ROOT_ID, requiredQuery(RequiredAction.LOG)))
        assertEquals(mapOf<String, Any?>("viewer" to null), snap.data)
        assertEquals<List<RelayLogEvent>>(
            listOf(RelayLogEvent.MissingRequiredField("viewer.bio", "RequiredQuery")),
            events,
        )
    }

    @Test
    fun requiredLogWithoutLoggerNullsParentSilently() {
        val snap = RelayReader(userSource(bio = null))
            .read(SingularReaderSelector(ROOT_ID, requiredQuery(RequiredAction.LOG)))
        assertEquals(mapOf<String, Any?>("viewer" to null), snap.data)
    }

    @Test
    fun requiredNoneNullsParentWithoutLogging() {
        val events = mutableListOf<RelayLogEvent>()
        val snap = RelayReader(userSource(bio = null), logger = RelayLogger { events.add(it) })
            .read(SingularReaderSelector(ROOT_ID, requiredQuery(RequiredAction.NONE)))
        assertEquals(mapOf<String, Any?>("viewer" to null), snap.data)
        assertTrue(events.isEmpty(), "NONE must not log: $events")
    }

    @Test
    fun requiredThrowThrowsWithPathAndOwner() {
        val ex = assertFailsWith<RequiredFieldMissingException> {
            RelayReader(userSource(bio = null))
                .read(SingularReaderSelector(ROOT_ID, requiredQuery(RequiredAction.THROW)))
        }
        assertEquals("viewer.bio", ex.path)
        assertEquals("RequiredQuery", ex.owner)
        assertEquals(
            "Relay: Missing @required value at path 'viewer.bio' in 'RequiredQuery'.",
            ex.message,
        )
    }

    @Test
    fun requiredDangerouslyThrowBehavesLikeThrow() {
        assertFailsWith<RequiredFieldMissingException> {
            RelayReader(userSource(bio = null)).read(
                SingularReaderSelector(
                    ROOT_ID,
                    requiredQuery(RequiredAction.DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD),
                ),
            )
        }
    }

    @Test
    fun requiredPresentValueReadsNormallyForEveryAction() {
        for (action in RequiredAction.entries) {
            val snap = RelayReader(userSource())
                .read(SingularReaderSelector(ROOT_ID, requiredQuery(action)))
            @Suppress("UNCHECKED_CAST")
            val viewer = snap.data?.get("viewer") as Map<String, Any?>
            assertEquals("hi", viewer["bio"], "action $action")
        }
    }

    private fun nicknameFragment(
        throwOnFieldError: Boolean = false,
        fieldThrowOnFieldError: Boolean = false,
        catchTo: CatchTo? = null,
    ): ReaderFragment {
        val field = ReaderSelection.ScalarField(
            "nickname",
            throwOnFieldError = fieldThrowOnFieldError,
        )
        return ReaderFragment(
            name = "Nickname_user",
            type = "User",
            selections = listOf(
                ReaderSelection.ScalarField("id"),
                if (catchTo != null) ReaderSelection.CatchField(field, catchTo) else field,
            ),
            throwOnFieldError = throwOnFieldError,
        )
    }

    private fun erroredSource(): RecordSource = userSource(
        nickname = null,
        errors = mapOf("nickname" to listOf(mapOf("message" to "nickname failed"))),
    )

    @Test
    fun throwOnFieldErrorFragmentThrowsOnStoredFieldError() {
        val ex = assertFailsWith<FieldErrorException> {
            RelayReader(erroredSource()).read(
                SingularReaderSelector("u1", nicknameFragment(throwOnFieldError = true)),
            )
        }
        assertEquals("nickname", ex.fieldPath)
        assertEquals(listOf("nickname failed"), ex.errors)
        assertEquals(
            "Relay: Unexpected response payload - check server logs for details.",
            ex.message,
        )
    }

    @Test
    fun fieldErrorReadsAsNullWithoutThrowOnFieldError() {
        val snap = RelayReader(erroredSource())
            .read(SingularReaderSelector("u1", nicknameFragment()))
        assertNull(snap.data?.get("nickname"))
    }

    @Test
    fun fieldLevelThrowOnFieldErrorThrowsWithoutFragmentFlag() {
        assertFailsWith<FieldErrorException> {
            RelayReader(erroredSource()).read(
                SingularReaderSelector("u1", nicknameFragment(fieldThrowOnFieldError = true)),
            )
        }
    }

    @Test
    fun catchResultConvertsFieldErrorWithAndWithoutThrowOnFieldError() {
        for (flag in listOf(false, true)) {
            val snap = RelayReader(erroredSource()).read(
                SingularReaderSelector(
                    "u1",
                    nicknameFragment(throwOnFieldError = flag, catchTo = CatchTo.RESULT),
                ),
            )
            val result = assertIs<RelayResult.Err>(snap.data?.get("nickname"))
            val error = assertIs<FieldErrorException>(result.errors.single())
            assertEquals(listOf("nickname failed"), error.errors)
        }
    }

    @Test
    fun catchNullConvertsFieldErrorUnderThrowOnFieldError() {
        val snap = RelayReader(erroredSource()).read(
            SingularReaderSelector(
                "u1",
                nicknameFragment(throwOnFieldError = true, catchTo = CatchTo.NULL),
            ),
        )
        assertNull(snap.data?.get("nickname"))
        assertEquals("u1", snap.data?.get("id"))
    }

    @Test
    fun throwOnFieldErrorThrowsForNestedLinkedFieldError() {
        val frag = ReaderFragment(
            name = "NestedQuery",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "viewer",
                    concreteType = "User",
                    selections = listOf(ReaderSelection.ScalarField("nickname")),
                ),
            ),
            throwOnFieldError = true,
        )
        val ex = assertFailsWith<FieldErrorException> {
            RelayReader(erroredSource()).read(SingularReaderSelector(ROOT_ID, frag))
        }
        assertEquals("viewer.nickname", ex.fieldPath)
    }

    @Test
    fun environmentWiresLoggerAndFieldErrorsThroughPublishAndLookup() = runTest {
        val events = mutableListOf<RelayLogEvent>()
        val request = ConcreteRequest(
            params = RequestParameters("EnvSemanticQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                "EnvSemanticQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "viewer",
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("bio"),
                            NormalizationSelection.ScalarField("nickname"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                name = "EnvSemanticQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "viewer",
                        concreteType = "User",
                        selections = listOf(
                            ReaderSelection.ScalarField("id"),
                            ReaderSelection.RequiredField(
                                field = ReaderSelection.ScalarField("bio"),
                                action = RequiredAction.LOG,
                                path = "",
                            ),
                            ReaderSelection.ScalarField("nickname"),
                        ),
                    ),
                ),
                throwOnFieldError = true,
            ),
        )
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(
                        data = mapOf(
                            "viewer" to mapOf(
                                "id" to "u1",
                                "bio" to null,
                                "nickname" to "annie",
                            ),
                        ),
                    )
                },
            ),
            logger = RelayLogger { events.add(it) },
            graphQLErrorPolicy = GraphQLErrorPolicy.DELIVER,
        )
        env.execute(request)
        // LOG required field: parent (viewer) reads as null and the
        // environment logger received the event via the store reader.
        val snap = env.store.lookup(SingularReaderSelector(ROOT_ID, request.fragment))
        assertEquals(mapOf<String, Any?>("viewer" to null), snap.data)
        assertTrue(
            events.contains(
                RelayLogEvent.MissingRequiredField("viewer.bio", "EnvSemanticQuery"),
            ),
            "expected MissingRequiredField event, got $events",
        )

        // Field error under @throwOnFieldError: publish stores
        // __errors (DELIVER keeps partial data), lookup throws.
        val errorEnv = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(
                        data = mapOf(
                            "viewer" to mapOf(
                                "id" to "u1",
                                "bio" to "hi",
                                "nickname" to null,
                            ),
                        ),
                        errors = listOf(
                            GraphQLError(
                                message = "nickname failed",
                                path = listOf("viewer", "nickname"),
                            ),
                        ),
                    )
                },
            ),
            graphQLErrorPolicy = GraphQLErrorPolicy.DELIVER,
        )
        errorEnv.execute(request)
        val ex = assertFailsWith<FieldErrorException> {
            errorEnv.store.lookup(SingularReaderSelector(ROOT_ID, request.fragment))
        }
        assertEquals("viewer.nickname", ex.fieldPath)
        assertEquals(listOf("nickname failed"), ex.errors)
    }
}
