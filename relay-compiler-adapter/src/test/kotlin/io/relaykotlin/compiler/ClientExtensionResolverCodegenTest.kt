package io.relaykotlin.compiler

import io.relaykotlin.runtime.environment.RelayEnvironment
import io.relaykotlin.runtime.environment.readClientQuery
import io.relaykotlin.runtime.network.GraphQLResponse
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.store.ROOT_ID
import io.relaykotlin.runtime.store.RelayResolverRegistry
import io.relaykotlin.runtime.store.RelayStore
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.Services
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Parity item 16: client schema extensions, Relay Resolver docblocks, and
 * `@inline` fragments through the official relay-compiler 21.0.1 fixtures
 * (`FixturesClient.js` + `clientSchema.graphql`, schemaExtensions config).
 */
class ClientExtensionResolverCodegenTest {

    @Test
    fun parsesResolverClientExtensionAndInlineShapesFromRealArtifacts() {
        val fragment = assertIs<ParsedRelayArtifact.FragmentArtifact>(
            RelayCompilerFixtures.parse("FixturesClientUser_user.graphql.js"),
        ).fragment
        val resolver = fragment.selections
            .filterIsInstance<ReaderSelection.RelayResolver>().single()
        assertEquals("greeting", resolver.name)
        assertEquals("FixturesUserGreeting_user", resolver.fragmentName)
        assertEquals("FixturesClient.greeting", resolver.resolverModule)
        assertEquals("greeting", resolver.path)
        val clientExt = fragment.selections
            .filterIsInstance<ReaderSelection.ClientExtension>().single()
        assertEquals(
            listOf("isSelected", "draftNote"),
            clientExt.selections.filterIsInstance<ReaderSelection.ScalarField>().map { it.name },
        )

        val request = assertIs<ParsedRelayArtifact.RequestArtifact>(
            RelayCompilerFixtures.parse("FixturesClientQuery.graphql.js"),
        ).request
        // Normalization AST carries the resolver with its root-fragment
        // selections and a ClientExtension for localCounter; the operation
        // text sent to the server contains neither client field.
        val viewer = request.operation.selections
            .filterIsInstance<NormalizationSelection.LinkedField>().single { it.name == "viewer" }
        val normResolver = viewer.selections
            .filterIsInstance<NormalizationSelection.RelayResolver>().single()
        assertEquals("greeting", normResolver.name)
        assertEquals("User", normResolver.fragment?.type)
        assertTrue(
            normResolver.fragment!!.selections
                .filterIsInstance<NormalizationSelection.ScalarField>()
                .any { it.name == "name" },
        )
        assertTrue(
            request.operation.selections
                .any { it is NormalizationSelection.ClientExtension },
        )
        assertTrue(!request.params.text!!.contains("greeting"))
        assertTrue(!request.params.text!!.contains("isSelected"))
        assertTrue(!request.params.text!!.contains("localCounter"))

        val inline = assertIs<ParsedRelayArtifact.InlineDataFragmentArtifact>(
            RelayCompilerFixtures.parse("FixturesInlineUser_user.graphql.js"),
        )
        assertEquals("FixturesInlineUser_user", inline.name)
        val inlineQuery = assertIs<ParsedRelayArtifact.RequestArtifact>(
            RelayCompilerFixtures.parse("FixturesInlineQuery.graphql.js"),
        ).request
        val inlineViewer = inlineQuery.fragment.selections
            .filterIsInstance<ReaderSelection.LinkedField>().single()
        val spread = inlineViewer.selections
            .filterIsInstance<ReaderSelection.InlineDataFragmentSpread>().single()
        assertEquals("FixturesInlineUser_user", spread.name)
        assertEquals(
            listOf("id", "name"),
            spread.selections.filterIsInstance<ReaderSelection.ScalarField>().map { it.name },
        )
    }

    @Test
    fun docblockParserExtractsReturnTypesAndFailsOnMalformed() {
        val defs = RelayResolverDocblocks.parse(
            File(RelayCompilerFixtures.srcDir, "FixturesClient.js").readText(),
        )
        assertEquals(1, defs.size)
        assertEquals("User", defs[0].parentType)
        assertEquals("greeting", defs[0].fieldName)
        assertEquals(GraphQLTypeRef.Named("String", nonNull = false), defs[0].returnType)
        assertEquals("FixturesUserGreeting_user", defs[0].rootFragment)

        val listDef = RelayResolverDocblocks.parse(
            "/**\n * @relayField User.tags(prefix: String): [String!]!\n */",
        ).single()
        assertEquals(
            GraphQLTypeRef.ListType(GraphQLTypeRef.Named("String", true), true),
            listDef.returnType,
        )
        assertFailsWith<IllegalStateException> {
            RelayResolverDocblocks.parse("/** @relayField greeting */")
        }
    }

    @Test
    fun generatedCodeIsTypedCompilesAndExecutesClientQuery(@TempDir tempDir: File) {
        val srcDir = File(tempDir, "src").apply { mkdirs() }
        val classesDir = File(tempDir, "classes").apply { mkdirs() }
        val generated = RelayCompilerRunner().generateKotlinFromArtifacts(
            artifactDir = RelayCompilerFixtures.generatedDir,
            outputDir = srcDir,
            packageName = "com.fixtures.client",
            schemaFile = RelayCompilerFixtures.schemaFile,
            clientSchemaFiles = listOf(RelayCompilerFixtures.clientSchemaFile),
            resolverSourceFiles = listOf(RelayCompilerFixtures.srcDir),
        )
        val byName = generated.associateBy { it.name }
        val clientUser = byName.getValue("FixturesClientUser_user.kt").readText()
        // Typed resolver + client-extension fields (not Any?).
        assertTrue(clientUser.contains("val greeting: String?"), clientUser)
        assertTrue(clientUser.contains("val isSelected: Boolean?"), clientUser)
        assertTrue(clientUser.contains("val draftNote: String?"), clientUser)
        // Typed registration helper with root-fragment Data dep.
        assertTrue(clientUser.contains("fun registerGreetingResolver("), clientUser)
        assertTrue(
            clientUser.contains("(dep: FixturesUserGreeting_user_Data?, args: Map<String, Any?>) -> String?"),
            clientUser,
        )
        val clientQuery = byName.getValue("FixturesClientQuery.kt").readText()
        assertTrue(clientQuery.contains("val localCounter: Int?"), clientQuery)
        // @inline fragment definition synthesized from the spread site.
        val inlineUser = byName.getValue("FixturesInlineUser_user.kt").readText()
        assertTrue(inlineUser.contains("val name: String!") || inlineUser.contains("val name: String"), inlineUser)
        val inlineQuery = byName.getValue("FixturesInlineQuery.kt").readText()
        assertTrue(inlineQuery.contains("FixturesInlineUser_user_Key"), inlineQuery)

        val args = K2JVMCompiler().createArguments().apply {
            destination = classesDir.absolutePath
            classpath = System.getProperty("java.class.path")
            freeArgs = generated.map { it.absolutePath }
            noStdlib = true
            jvmTarget = "21"
        }
        val messages = mutableListOf<String>()
        val collector = object : MessageCollector {
            override fun clear() = messages.clear()
            override fun hasErrors(): Boolean = messages.isNotEmpty()
            override fun report(
                severity: CompilerMessageSeverity,
                message: String,
                location: org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation?,
            ) {
                if (severity.isError) messages.add("${location?.path}:${location?.line} $message")
            }
        }
        assertEquals(
            ExitCode.OK,
            K2JVMCompiler().exec(collector, Services.EMPTY, args),
            "Generated client/resolver/inline Kotlin must compile:\n" +
                messages.joinToString("\n"),
        )

        // Execute the parsed client query against the runtime: server fields
        // normalize, client fields stay local, resolver computes greeting.
        val request = assertIs<ParsedRelayArtifact.RequestArtifact>(
            RelayCompilerFixtures.parse("FixturesClientQuery.graphql.js"),
        ).request
        // Generated AST references the root fragment object; the parsed AST
        // carries only its name, so wire the dep fragment the way codegen does.
        val greetingFragment = assertIs<ParsedRelayArtifact.FragmentArtifact>(
            RelayCompilerFixtures.parse("FixturesUserGreeting_user.graphql.js"),
        ).fragment
        val wiredRequest = request.copy(
            fragment = request.fragment.copy(
                selections = request.fragment.selections.map { sel ->
                    if (sel is ReaderSelection.LinkedField && sel.name == "viewer") {
                        sel.copy(
                            selections = sel.selections.map { inner ->
                                if (inner is ReaderSelection.FragmentSpread) {
                                    // Expand the spread the way useFragment would read it.
                                    ReaderSelection.InlineFragment(
                                        type = "User",
                                        selections = assertIs<ParsedRelayArtifact.FragmentArtifact>(
                                            RelayCompilerFixtures.parse(
                                                "FixturesClientUser_user.graphql.js",
                                            ),
                                        ).fragment.selections.map { s ->
                                            if (s is ReaderSelection.RelayResolver) {
                                                s.copy(fragment = greetingFragment)
                                            } else {
                                                s
                                            }
                                        },
                                    )
                                } else {
                                    inner
                                }
                            },
                        )
                    } else {
                        sel
                    }
                },
            ),
        )
        val registry = RelayResolverRegistry().register<String>("User", "greeting") { dep, _ ->
            "Hello, ${dep?.get("name")}"
        }
        val environment = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(
                    data = mapOf("viewer" to mapOf("id" to "u1", "name" to "Ada")),
                )
            }),
            store = RelayStore(relayResolvers = registry),
        )
        runBlocking { environment.execute(wiredRequest) }
        environment.store.commitUpdate { proxy ->
            proxy.get("u1")?.setValue(true, "isSelected")
            proxy.get(ROOT_ID)?.setValue(7, "localCounter")
        }
        val query = object : RelayQuery<Map<String, Any?>> {
            override val request = wiredRequest
            override fun parseData(raw: Map<String, Any?>): Map<String, Any?> = raw
        }
        val data = readClientQuery(environment, query)
        @Suppress("UNCHECKED_CAST")
        val viewer = data["viewer"] as Map<String, Any?>
        assertEquals("Hello, Ada", viewer["greeting"])
        assertEquals(true, viewer["isSelected"])
        assertEquals(7, data["localCounter"])

        // Generated inline fragment object carries synthesized selections.
        val loader = URLClassLoader(arrayOf(classesDir.toURI().toURL()), javaClass.classLoader)
        val inlineObj = loader.loadClass("com.fixtures.client.FixturesInlineUser_user")
            .getField("INSTANCE").get(null)
        val inlineFragment = inlineObj.javaClass.getMethod("getFragment").invoke(inlineObj)
            as io.relaykotlin.runtime.query.ReaderFragment
        assertEquals("User", inlineFragment.type)
        assertEquals(2, inlineFragment.selections.size)
    }

    @Test
    fun inlineFragmentWithoutSynthesizedDefinitionFailsFast() {
        // Loop5 L5-11: previously generated a silent empty Query fragment.
        val inline = ParsedRelayArtifact.InlineDataFragmentArtifact("FixturesInlineUser_user")
        val ex = assertFailsWith<IllegalStateException> {
            KotlinCodeGenerator.generate(inline, "com.fixtures.inline")
        }
        assertTrue(ex.message!!.contains("FixturesInlineUser_user"), ex.message)
        // With a synthesized definition it generates normally.
        val code = KotlinCodeGenerator.generate(
            inline,
            "com.fixtures.inline",
            inlineFragments = mapOf(
                "FixturesInlineUser_user" to ReaderFragment(
                    name = "FixturesInlineUser_user",
                    type = "User",
                    selections = listOf(ReaderSelection.ScalarField("name")),
                ),
            ),
        )
        assertTrue(code.contains("FixturesInlineUser_user"), code)
    }
}
