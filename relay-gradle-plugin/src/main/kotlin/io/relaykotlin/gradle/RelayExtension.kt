package io.relaykotlin.gradle

import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import javax.inject.Inject

abstract class RelayExtension @Inject constructor(objects: ObjectFactory) {
    val packageName: Property<String> = objects.property(String::class.java)
        .convention("io.relaykotlin.generated")

    val artifactDirectory: DirectoryProperty = objects.directoryProperty()

    val outputDirectory: DirectoryProperty = objects.directoryProperty()

    val schemaFile: RegularFileProperty = objects.fileProperty()

    val runRelayCompiler: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(false)

    val compilerCommand: ListProperty<String> = objects.listProperty(String::class.java)
        .convention(listOf("npx", "relay-compiler"))
}
