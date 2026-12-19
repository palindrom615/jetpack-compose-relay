package io.relaykotlin.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Parity item 12: SDL schema parser hardening — union/scalar/directive/
 * implements, nested braces in defaults and directive arguments, string
 * and block-string descriptions, extensions. Scope is only what Kotlin
 * codegen needs (see GraphQLSchemaParser docs); the official
 * relay-compiler remains the validator.
 */
class SchemaParserTest {

    @Test
    fun parsesDescriptionsDirectivesAndNestedBraces() {
        val sdl = """
            # A comment with { braces } and "quotes"
            ""${'"'}
            Block description containing a fake definition:
            type Fake { nope: String }
            and a # hash and { nested } braces.
            ""${'"'}
            schema @link(url: "https://example.com/{spec}#v1") {
              query: RootQuery
              mutation: RootMutation
            }

            "Scalar with a specifiedBy directive"
            scalar DateTime @specifiedBy(url: "https://example.com/datetime#format")

            directive @tag(name: String = "a{b}#c", weight: Int = 3) repeatable on OBJECT | FIELD_DEFINITION
            directive @auth(requires: Role = ADMIN) on FIELD_DEFINITION

            enum Role {
              "The admin role"
              ADMIN @deprecated(reason: "use {SUPER} instead # really")
              MEMBER
            }

            interface Node {
              id: ID!
            }

            interface Actor implements Node {
              id: ID!
              name: String!
            }

            type User implements & Node & Actor @tag(name: "user") {
              id: ID!
              name: String!
              friends(
                first: Int = 10
                filter: FriendFilter = {tags: ["a)b", "c{d}"], nested: {limit: 5}}
              ): [User!]! @auth(requires: MEMBER)
              type: String
              on: Boolean
            }

            extend type User {
              email: String @deprecated(reason: "gone")
            }

            union SearchResult @tag(name: "search") = | User | Post

            type Post implements Node {
              id: ID!
              title: String!
            }

            extend union SearchResult = Comment

            type Comment implements Node {
              id: ID!
              body: String!
            }

            input FriendFilter {
              tags: [String!]! = ["x"]
              nested: NestedFilter = {limit: 5, label: "a#b{c}"}
              role: Role = MEMBER
              ratio: Float = -1.5e2
              count: Int
            }

            input NestedFilter {
              limit: Int = 10
              label: String
            }

            extend input FriendFilter {
              extra: Boolean = true
            }

            extend enum Role {
              SUPER
            }

            type RootQuery {
              viewer: User
              search: [SearchResult]
            }

            type RootMutation {
              noop: Boolean
            }
        """.trimIndent()

        val schema = GraphQLSchemaParser.parse(sdl)

        // Fake definition inside the block string must not appear.
        assertNull(schema.types["Fake"])
        assertEquals(mapOf("query" to "RootQuery", "mutation" to "RootMutation"), schema.rootTypes)
        assertEquals(setOf("DateTime"), schema.scalars)
        assertEquals(listOf("OBJECT", "FIELD_DEFINITION"), schema.directiveDefinitions["tag"])
        assertEquals(listOf("FIELD_DEFINITION"), schema.directiveDefinitions["auth"])

        assertEquals(listOf("ADMIN", "MEMBER", "SUPER"), schema.enums["Role"])

        // implements (leading &, interface-implements-interface, transitive
        // possible types) and extension field merge.
        assertEquals(listOf("Node", "Actor"), schema.interfaces["User"])
        assertEquals(setOf("User", "Post", "Comment"), schema.possibleTypes["Node"])
        assertEquals(setOf("User"), schema.possibleTypes["Actor"])
        assertEquals(setOf("User", "Post", "Comment"), schema.possibleTypes["SearchResult"])
        assertEquals("String", (schema.types["User"]?.get("email") as GraphQLTypeRef.Named).name)
        // SDL-keyword field names are ordinary fields.
        assertEquals("String", (schema.types["User"]?.get("type") as GraphQLTypeRef.Named).name)
        assertEquals("Boolean", (schema.types["User"]?.get("on") as GraphQLTypeRef.Named).name)
        val friends = schema.types["User"]?.get("friends") as GraphQLTypeRef.ListType
        assertTrue(friends.nonNull && friends.element.nonNull)

        // Input defaults: nested object/list/enum/float/extension values.
        val defaults = schema.inputDefaults["FriendFilter"].orEmpty()
        assertEquals(listOf("x"), defaults["tags"])
        assertEquals(mapOf("limit" to 5, "label" to "a#b{c}"), defaults["nested"])
        assertEquals("MEMBER", defaults["role"])
        assertEquals(-150.0, defaults["ratio"])
        assertEquals(true, defaults["extra"])
        assertEquals(10, schema.inputDefaults["NestedFilter"]?.get("limit"))
    }

    @Test
    fun inputDefaultsBecomeKotlinParameterDefaults() {
        val schema = GraphQLSchemaParser.parse(
            """
            enum Role { ADMIN MEMBER }
            input Filter {
              limit: Int = 10
              role: Role = MEMBER
              term: String = "a${'$'}b"
              tags: [String!]! = ["x"]
              required: String!
              optional: String
            }
            """.trimIndent(),
        )
        val code = KotlinCodeGenerator.generateSchemaTypes(schema, "com.schema.generated")
        assertTrue(code.contains("val limit: Int? = 10"), code)
        assertTrue(code.contains("val role: Role? = Role.MEMBER"), code)
        assertTrue(code.contains("val term: String? = \"a\\u0024b\""), code)
        assertTrue(code.contains("val tags: List<String> = listOf(\"x\")"), code)
        assertTrue(code.contains("val required: String,"), code)
        assertTrue(code.contains("val optional: String? = null"), code)
    }

    @Test
    fun fixtureSchemaParsesWithScalarsAndInputDefaults() {
        val schema = RelayCompilerFixtures.schema()
        assertEquals(setOf("DateTime", "URL"), schema.scalars)
        assertEquals(10, schema.inputDefaults["PostFilter"]?.get("limit"))
        assertEquals(setOf("User", "Post", "Comment"), schema.possibleTypes["SearchResult"])
        assertEquals(setOf("User", "Post", "Comment"), schema.possibleTypes["Node"])
        // Interface field fallback through implements.
        assertEquals(
            "String",
            (schema.resolveFieldType("User", "name") as GraphQLTypeRef.Named).name,
        )
    }

    @Test
    fun malformedSdlFailsFastWithPosition() {
        val error = assertFailsWith<IllegalStateException> {
            GraphQLSchemaParser.parse("type Query {\n  viewer User\n}")
        }
        assertTrue(error.message!!.contains("2:"), error.message)
        assertFailsWith<IllegalStateException> {
            GraphQLSchemaParser.parse("nonsense Foo { bar: String }")
        }
        assertFailsWith<IllegalStateException> {
            GraphQLSchemaParser.parse("type Query { viewer: User ")
        }
        assertFailsWith<IllegalStateException> {
            GraphQLSchemaParser.parse("\"unterminated")
        }
    }
}
