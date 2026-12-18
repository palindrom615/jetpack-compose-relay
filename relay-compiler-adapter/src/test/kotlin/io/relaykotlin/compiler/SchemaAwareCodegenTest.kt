package io.relaykotlin.compiler

import kotlin.test.Test
import kotlin.test.assertTrue

class SchemaAwareCodegenTest {

    @Test
    fun generatesExactKotlinTypesEnumsAndInputClassesFromGraphQLSchema() {
        val sdl = """
            enum Role {
              ADMIN
              MEMBER
            }

            input UpdateUserInput {
              name: String!
              age: Int
            }

            type User {
              id: ID!
              name: String!
              age: Int
              rating: Float!
              active: Boolean!
              role: Role!
            }
        """.trimIndent()

        val schema = GraphQLSchemaParser.parse(sdl)
        val schemaCode = KotlinCodeGenerator.generateSchemaTypes(schema, "com.example.schema")
        assertTrue(schemaCode.contains("enum class Role"))
        assertTrue(schemaCode.contains("ADMIN,"))
        assertTrue(schemaCode.contains("UNKNOWN__;"))
        assertTrue(schemaCode.contains("data class UpdateUserInput(val name: String, val age: Int? = null)"))

        val fragJson = """
            {
              "kind": "Fragment",
              "name": "UserProfile_user",
              "type": "User",
              "argumentDefinitions": [],
              "selections": [
                { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null },
                { "kind": "ScalarField", "name": "name", "alias": null, "args": null, "storageKey": null },
                { "kind": "ScalarField", "name": "age", "alias": null, "args": null, "storageKey": null },
                { "kind": "ScalarField", "name": "rating", "alias": null, "args": null, "storageKey": null },
                { "kind": "ScalarField", "name": "active", "alias": null, "args": null, "storageKey": null },
                { "kind": "ScalarField", "name": "role", "alias": null, "args": null, "storageKey": null }
              ]
            }
        """.trimIndent()

        val parsed = RelayArtifactParser.parse(fragJson)
        val code = KotlinCodeGenerator.generate(parsed, "com.example.schema", schema)
        assertTrue(code.contains("val id: String"))
        assertTrue(code.contains("val name: String"))
        assertTrue(code.contains("val age: Int?"))
        assertTrue(code.contains("val rating: Double"))
        assertTrue(code.contains("val active: Boolean"))
        assertTrue(code.contains("val role: Role"))
        assertTrue(code.contains("Role.safeValueOf"))
    }
}
