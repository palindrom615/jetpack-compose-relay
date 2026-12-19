package io.relaykotlin.runtime.store

/**
 * A Relay Resolver implementation: computes a client-only field from the
 * data of its root fragment ([depData], the reader snapshot map for that
 * fragment on the parent record; null when the record is missing) and the
 * field's resolved [args].
 */
fun interface RelayResolverFunction {
    operator fun invoke(depData: Map<String, Any?>?, args: Map<String, Any?>): Any?
}

/** Thrown when a Relay Resolver field is read but no implementation is registered. */
class MissingRelayResolverException(
    val parentType: String,
    val fieldName: String,
    val resolverModule: String?,
) : RuntimeException(
    "No Relay Resolver registered for '$parentType.$fieldName'" +
        (resolverModule?.let { " (artifact resolverModule: $it)" } ?: "") +
        ". Register one via RelayResolverRegistry.register(\"$parentType\", \"$fieldName\") { dep, args -> ... } " +
        "and pass the registry to RelayStore(relayResolvers = ...) / RelayEnvironment, " +
        "or use the generated register<Field>Resolver helper.",
)

/**
 * Registration model for Relay Resolvers (parity item 16).
 *
 * In JS the compiler emits `resolverModule: require('./Client').greeting`
 * and the runtime calls that function. Kotlin has no such module reference,
 * so implementations are registered explicitly, keyed either by
 * (parent GraphQL type, field name) — the `@relayField Type.field` identity —
 * or by the artifact's resolver-module string (e.g. `FixturesClient.greeting`).
 * Type+field wins when both are registered. Generated fragment/query objects
 * also emit typed `register<Field>Resolver` helpers that wrap this registry
 * with the root fragment's typed `Data` and the docblock return type.
 *
 * Registration is expected once at environment setup, before reads; the
 * registry is nevertheless synchronized for concurrent register/read
 * (parity item 20).
 */
class RelayResolverRegistry {
    private val lock = StoreLock()
    private val byTypeField = mutableMapOf<Pair<String, String>, RelayResolverFunction>()
    private val byModule = mutableMapOf<String, RelayResolverFunction>()

    fun register(
        parentType: String,
        fieldName: String,
        resolver: RelayResolverFunction,
    ): RelayResolverRegistry = apply {
        lock.withLock { byTypeField[parentType to fieldName] = resolver }
    }

    /** Lambda form of [register]; [T] is the resolver's return type. */
    fun <T> register(
        parentType: String,
        fieldName: String,
        resolver: (depData: Map<String, Any?>?, args: Map<String, Any?>) -> T,
    ): RelayResolverRegistry = register(parentType, fieldName, RelayResolverFunction(resolver))

    fun registerModule(
        resolverModule: String,
        resolver: RelayResolverFunction,
    ): RelayResolverRegistry = apply {
        lock.withLock { byModule[resolverModule] = resolver }
    }

    fun resolve(
        parentType: String,
        fieldName: String,
        resolverModule: String?,
    ): RelayResolverFunction? = lock.withLock {
        byTypeField[parentType to fieldName] ?: resolverModule?.let { byModule[it] }
    }

    /** Copies every registration from [other] into this registry (other wins). */
    fun registerAll(other: RelayResolverRegistry): RelayResolverRegistry = apply {
        val (typeFields, modules) = other.lock.withLock {
            other.byTypeField.toMap() to other.byModule.toMap()
        }
        lock.withLock {
            byTypeField.putAll(typeFields)
            byModule.putAll(modules)
        }
    }

    fun isRegistered(parentType: String, fieldName: String, resolverModule: String? = null): Boolean =
        resolve(parentType, fieldName, resolverModule) != null
}
