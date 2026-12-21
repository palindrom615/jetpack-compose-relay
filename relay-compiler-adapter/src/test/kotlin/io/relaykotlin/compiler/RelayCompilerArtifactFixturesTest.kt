package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderArgument
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.RequiredAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Consumes the **actual output of the official Meta relay-compiler 21.0.1**
 * committed under `tools/relay-compiler-fixtures/__generated__` (provenance:
 * `tools/relay-compiler-fixtures/regenerate.sh` — `npm ci` with the exact
 * pin, then `./node_modules/.bin/relay-compiler`). This replaces the earlier
 * hand-crafted imitations of the artifact shape; hash/cacheID computation,
 * SignedSource tokens, shared-variable factoring, `(vN/*:: as any*/)` casts
 * and `metadata.refetch.operation = require(...)` are now the compiler's own.
 *
 * Only the negative tests at the bottom use synthetic input: unknown
 * selection/argument kinds must fail fast instead of being silently dropped.
 */
class RelayCompilerArtifactFixturesTest {

    @Test
    fun allCommittedArtifactsParse() {
        val names = RelayCompilerFixtures.artifactNames()
        assertEquals(
            listOf(
                "ClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner.graphql.js",
                "ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend.graphql.js",
                "ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend.graphql.js",
                "FixturesClientEdgeFriend_user.graphql.js",
                "FixturesClientEdgeQuery.graphql.js",
                "FixturesClientEdgeUser_user.graphql.js",
                "FixturesClientQuery.graphql.js",
                "FixturesClientUser_user.graphql.js",
                "FixturesCreatePostMutation.graphql.js",
                "FixturesDeletePostMutation.graphql.js",
                "FixturesFeatured_posts.graphql.js",
                "FixturesFeedPaginationQuery.graphql.js",
                "FixturesFeedQuery.graphql.js",
                "FixturesFeed_query.graphql.js",
                "FixturesHardeningQuery.graphql.js",
                "FixturesHardening_hardening.graphql.js",
                "FixturesInlineQuery.graphql.js",
                "FixturesInlineUser_user.graphql.js",
                "FixturesLivePollingQuery.graphql.js",
                "FixturesLiveQuery.graphql.js",
                "FixturesLoop8Child_node.graphql.js",
                "FixturesLoop8Client_node.graphql.js",
                "FixturesLoop8Node_node.graphql.js",
                "FixturesLoop8Query.graphql.js",
                "FixturesLoop8User_user.graphql.js",
                "FixturesPlainSemanticQuery.graphql.js",
                "FixturesPollingQuery.graphql.js",
                "FixturesPostAddedSubscription.graphql.js",
                "FixturesPostCard_post.graphql.js",
                "FixturesQuery.graphql.js",
                "FixturesSemanticQuery.graphql.js",
                "FixturesSemantic_user.graphql.js",
                "FixturesUserBestFriend_user.graphql.js",
                "FixturesUserCard_user.graphql.js",
                "FixturesUserGreeting_user.graphql.js",
                "FixturesUserPostsPaginationQuery.graphql.js",
                "FixturesUserPostsQuery.graphql.js",
                "FixturesUserPosts_user.graphql.js",
                "FixturesUserProfile_user.graphql.js",
                "LocalProfile____relay_model_instance.graphql.js",
                "RefetchableClientEdgeQuery_FixturesClientEdgeQuery_savedFilter__owner.graphql.js",
                "RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend.graphql.js",
                "RefetchableClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend.graphql.js",
                "SavedFilter____relay_model_instance.graphql.js",
                "SavedFilter__id.graphql.js",
            ),
            names,
        )
        for (name in names) {
            val text = RelayCompilerFixtures.artifactText(name)
            assertTrue(text.contains("@generated SignedSource<<"), "$name must carry a SignedSource token")
            // Client-type model-instance/id fragments (loop6 L6-1) are
            // compiler-generated without a node.hash stamp.
            if (!name.contains("____relay_model_instance") &&
                !name.endsWith("__id.graphql.js")
            ) {
                assertTrue(text.contains("node.hash = \""), "$name must carry the compiler hash stamp")
            }
            RelayCompilerFixtures.parse(name) // must not throw
        }
    }

    @Test
    fun queryArtifactCarriesCacheIdAbstractKeysConditionsAndSpreadArgs() {
        val parsed = RelayCompilerFixtures.parse("FixturesQuery.graphql.js")
        val request = assertIs<ParsedRelayArtifact.RequestArtifact>(parsed).request

        assertEquals("FixturesQuery", request.params.name)
        assertEquals(OperationKind.QUERY, request.params.operationKind)
        assertEquals(null, request.params.id)
        val cacheID = assertNotNull(request.params.cacheID, "real compiler emits params.cacheID")
        assertTrue(cacheID.matches(Regex("[0-9a-f]{32}")), "cacheID is an md5 hex string: $cacheID")
        // @arguments spreads are renamed with a hash suffix in operation text.
        assertTrue(request.params.text!!.contains("...FixturesUserCard_user_"))
        assertEquals(
            setOf("userId", "showBio", "searchText"),
            request.operation.argumentDefinitions.map { it.name }.toSet(),
        )

        // Normalization: abstract inline fragments carry abstractKey; the
        // compiler emits no TypeDiscriminator for these documents (the
        // __isActor/__isNode discriminator is a ScalarField alias instead).
        val normInline = mutableListOf<NormalizationSelection.InlineFragment>()
        fun collectNorm(sels: List<NormalizationSelection>) {
            for (sel in sels) {
                when (sel) {
                    is NormalizationSelection.InlineFragment -> {
                        normInline.add(sel); collectNorm(sel.selections)
                    }
                    is NormalizationSelection.LinkedField -> collectNorm(sel.selections)
                    is NormalizationSelection.Condition -> collectNorm(sel.selections)
                    else -> Unit
                }
            }
        }
        collectNorm(request.operation.selections)
        assertEquals("__isActor", normInline.first { it.type == "Actor" }.abstractKey)
        assertEquals("__isNode", normInline.first { it.type == "Node" }.abstractKey)

        // Reader: @skip becomes Condition(passingValue=false); @catch becomes
        // CatchField(RESULT); spread @arguments become Literal+Variable args.
        val nodeField = request.fragment.selections
            .filterIsInstance<ReaderSelection.LinkedField>().first { it.name == "node" }
        val userInline = nodeField.selections
            .filterIsInstance<ReaderSelection.InlineFragment>().first { it.type == "User" }
        val condition = userInline.selections.filterIsInstance<ReaderSelection.Condition>().single()
        assertEquals("showBio", condition.condition)
        assertEquals(false, condition.passingValue)

        val postInline = nodeField.selections
            .filterIsInstance<ReaderSelection.InlineFragment>().first { it.type == "Post" }
        val catchField = postInline.selections.filterIsInstance<ReaderSelection.CatchField>().single()
        assertEquals("author", (catchField.field as ReaderSelection.LinkedField).name)

        val viewer = request.fragment.selections
            .filterIsInstance<ReaderSelection.LinkedField>().first { it.name == "viewer" }
        val spread = viewer.selections.filterIsInstance<ReaderSelection.FragmentSpread>().single()
        assertEquals("FixturesUserCard_user", spread.name)
        val spreadArgs = spread.args.associateBy { it.name }
        assertEquals(128, (spreadArgs.getValue("avatarSize") as ReaderArgument.Literal).value?.let {
            (it as Number).toInt()
        })
        assertEquals("showBio", (spreadArgs.getValue("showBio") as ReaderArgument.Variable).variableName)

        // Codegen preserves cacheID and abstractKey.
        val code = KotlinCodeGenerator.generate(parsed, "com.example.generated", RelayCompilerFixtures.schema())
        assertTrue(code.contains("cacheID = \"$cacheID\""))
        assertTrue(code.contains("abstractKey = \"__isActor\""))
    }

    @Test
    fun fragmentArtifactsCarryRequiredConditionAndPluralMetadata() {
        val userCard = assertIs<ParsedRelayArtifact.FragmentArtifact>(
            RelayCompilerFixtures.parse("FixturesUserCard_user.graphql.js"),
        )
        assertEquals("User", userCard.fragment.type)
        assertEquals(
            setOf("avatarSize", "showBio"),
            userCard.fragment.argumentDefinitions.map { it.name }.toSet(),
        )
        val required = userCard.fragment.selections
            .filterIsInstance<ReaderSelection.RequiredField>().single()
        assertEquals(RequiredAction.THROW, required.action)
        assertEquals("name", (required.field as ReaderSelection.ScalarField).name)
        val condition = userCard.fragment.selections
            .filterIsInstance<ReaderSelection.Condition>().single()
        assertEquals(true, condition.passingValue) // @include

        val featured = assertIs<ParsedRelayArtifact.FragmentArtifact>(
            RelayCompilerFixtures.parse("FixturesFeatured_posts.graphql.js"),
        )
        assertTrue(featured.isPlural, "@relay(plural: true) must surface as metadata.plural")
    }

    @Test
    fun refetchMetadataResolvesRequireOperationAndConnectionKey() {
        val feed = assertIs<ParsedRelayArtifact.FragmentArtifact>(
            RelayCompilerFixtures.parse("FixturesFeed_query.graphql.js"),
        )
        assertEquals("FixturesFeedPaginationQuery", feed.refetchMetadata?.refetchQueryName)
        val pagination = assertNotNull(feed.refetchMetadata?.pagination)
        // Recovered from the reader LinkedField __FixturesFeed_feed_connection.
        assertEquals("FixturesFeed_feed", pagination.connectionKey)
        assertEquals(listOf("feed"), pagination.connectionPath)
        assertEquals("count", pagination.countVariable)
        assertEquals("cursor", pagination.cursorVariable)

        val userPosts = assertIs<ParsedRelayArtifact.FragmentArtifact>(
            RelayCompilerFixtures.parse("FixturesUserPosts_user.graphql.js"),
        )
        assertEquals("FixturesUserPostsPaginationQuery", userPosts.refetchMetadata?.refetchQueryName)
        assertEquals("FixturesUserPosts_posts", userPosts.refetchMetadata?.pagination?.connectionKey)
        assertEquals(listOf("posts"), userPosts.refetchMetadata?.pagination?.connectionPath)

        val code = KotlinCodeGenerator.generate(
            RelayCompilerFixtures.parse("FixturesFeed_query.graphql.js"),
            "com.example.generated",
            RelayCompilerFixtures.schema(),
        )
        assertTrue(code.contains("connectionKey = \"FixturesFeed_feed\""))
        assertTrue(code.contains("override val refetchQuery: RelayQuery<*> = FixturesFeedPaginationQuery"))
    }

    @Test
    fun mutationArtifactsCarryDeclarativeHandles() {
        val create = assertIs<ParsedRelayArtifact.RequestArtifact>(
            RelayCompilerFixtures.parse("FixturesCreatePostMutation.graphql.js"),
        ).request
        assertEquals(OperationKind.MUTATION, create.params.operationKind)
        val payload = create.operation.selections
            .filterIsInstance<NormalizationSelection.LinkedField>().single()
        val appendEdge = payload.selections
            .filterIsInstance<NormalizationSelection.LinkedHandle>().single()
        assertEquals("appendEdge", appendEdge.handle)
        assertEquals("postEdge", appendEdge.name)
        assertEquals(listOf("connections"), appendEdge.handleArgs.map { it.name })

        val delete = assertIs<ParsedRelayArtifact.RequestArtifact>(
            RelayCompilerFixtures.parse("FixturesDeletePostMutation.graphql.js"),
        ).request
        val deletePayload = delete.operation.selections
            .filterIsInstance<NormalizationSelection.LinkedField>().single()
        val deleteRecord = deletePayload.selections
            .filterIsInstance<NormalizationSelection.ScalarHandle>().single()
        assertEquals("deleteRecord", deleteRecord.handle)
        assertEquals("deletedPostId", deleteRecord.name)
    }

    @Test
    fun connectionHandleInNormalizationUsesCompilerKey() {
        val feedQuery = assertIs<ParsedRelayArtifact.RequestArtifact>(
            RelayCompilerFixtures.parse("FixturesFeedQuery.graphql.js"),
        ).request
        val handles = feedQuery.operation.selections
            .filterIsInstance<NormalizationSelection.LinkedHandle>()
        assertEquals(1, handles.size)
        assertEquals("connection", handles.single().handle)
        assertEquals("FixturesFeed_feed", handles.single().key)
        assertEquals("feed", handles.single().name)
    }

    // --- Negative tests: synthetic bad input must fail fast ---

    fun unknownReaderSelectionKindFailsFastWithContext() {
        val artifact = """
            {
              "kind": "Fragment",
              "name": "Bad_frag",
              "type": "User",
              "argumentDefinitions": [],
              "metadata": null,
              "selections": [
                {
                  "alias": null, "args": null, "concreteType": "User",
                  "kind": "LinkedField", "name": "author", "plural": false,
                  "selections": [{ "kind": "RelayLiveResolver", "name": "liveName" }],
                  "storageKey": null
                }
              ]
            }
        """.trimIndent()
        val error = assertFailsWith<IllegalStateException> { RelayArtifactParser.parse(artifact) }
        assertTrue(error.message!!.contains("Unknown reader selection kind 'RelayLiveResolver'"))
        assertTrue(error.message!!.contains("fragment 'Bad_frag' > LinkedField 'author'"))
        assertTrue(error.message!!.contains("refusing to silently drop"))
    }

    @Test
    fun unknownNormalizationSelectionKindFailsFastWithContext() {
        val artifact = """
            {
              "kind": "SplitOperation",
              "name": "Bad_op",
              "argumentDefinitions": [],
              "selections": [{ "kind": "NormalizationOperation", "name": "nested" }]
            }
        """.trimIndent()
        val error = assertFailsWith<IllegalStateException> { RelayArtifactParser.parse(artifact) }
        assertTrue(error.message!!.contains("Unknown normalization selection kind 'NormalizationOperation'"))
        assertTrue(error.message!!.contains("operation 'Bad_op'"))
    }

    @Test
    fun unknownArgumentAndArgumentDefinitionKindsFailFast() {
        val badArg = """
            {
              "kind": "Fragment", "name": "Bad_frag", "type": "User",
              "argumentDefinitions": [], "metadata": null,
              "selections": [{
                "alias": null,
                "args": [{ "kind": "ObjectValue", "name": "filter", "value": {} }],
                "kind": "ScalarField", "name": "name", "storageKey": null
              }]
            }
        """.trimIndent()
        val argError = assertFailsWith<IllegalStateException> { RelayArtifactParser.parse(badArg) }
        assertTrue(argError.message!!.contains("Unknown argument kind 'ObjectValue'"))

        val badArgDef = """
            {
              "kind": "Fragment", "name": "Bad_frag", "type": "User",
              "argumentDefinitions": [{ "kind": "GlobalArgument", "name": "id" }],
              "metadata": null, "selections": []
            }
        """.trimIndent()
        val defError = assertFailsWith<IllegalStateException> { RelayArtifactParser.parse(badArgDef) }
        assertTrue(defError.message!!.contains("Unknown argument definition kind 'GlobalArgument'"))
    }

    @Test
    fun missingKindAndBadWrapperFailWithClearMessage() {
        val noKind = assertFailsWith<IllegalStateException> {
            RelayArtifactParser.parse("""{ "name": "NoKind" }""")
        }
        assertTrue(noKind.message!!.contains("missing 'kind'"))

        val noNode = assertFailsWith<IllegalStateException> {
            RelayArtifactParser.parse("const somethingElse = { \"kind\": \"Fragment\" };")
        }
        assertTrue(noNode.message!!.contains("Could not find 'node' assignment"))
    }
}
