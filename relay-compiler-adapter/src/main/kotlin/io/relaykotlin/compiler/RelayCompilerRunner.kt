package io.relaykotlin.compiler

import java.io.File

/**
 * Invokes Meta's official Rust `relay-compiler` and translates its emitted artifacts
 * into type-safe Kotlin files via [RelayArtifactParser] and [KotlinCodeGenerator].
 */
class RelayCompilerRunner(
    private val compilerCommand: List<String> = listOf("npx", "relay-compiler"),
) {
    fun runCompiler(workingDir: File): Int {
        val process = ProcessBuilder(compilerCommand)
            .directory(workingDir)
            .inheritIO()
            .start()
        return process.waitFor()
    }

    fun generateKotlinFromArtifacts(
        artifactDir: File,
        outputDir: File,
        packageName: String,
        schemaFile: File? = null,
    ): List<File> {
        val generated = mutableListOf<File>()
        val packageDir = File(outputDir, packageName.replace('.', File.separatorChar))
        packageDir.mkdirs()

        val schema = schemaFile?.takeIf { it.exists() }?.let { GraphQLSchemaParser.parse(it.readText()) }
        if (schema != null && (schema.enums.isNotEmpty() || schema.inputs.isNotEmpty())) {
            val schemaTypesFile = File(packageDir, "RelaySchemaTypes.kt")
            schemaTypesFile.writeText(KotlinCodeGenerator.generateSchemaTypes(schema, packageName))
            generated.add(schemaTypesFile)
        }

        artifactDir.walkTopDown()
            .filter { it.isFile && (it.name.endsWith(".graphql.js") || it.name.endsWith(".graphql.json")) }
            .forEach { file ->
                val artifact = RelayArtifactParser.parse(file.readText())
                val kotlinCode = KotlinCodeGenerator.generate(artifact, packageName, schema)
                val outName = file.name
                    .removeSuffix(".graphql.js")
                    .removeSuffix(".graphql.json") + ".kt"
                val outFile = File(packageDir, outName)
                outFile.writeText(kotlinCode)
                generated.add(outFile)
            }

        return generated
    }
}
