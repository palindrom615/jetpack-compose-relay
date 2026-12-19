package io.relaykotlin.runtime.store

/**
 * Typed custom-scalar codec (loop2 L2-5).
 *
 * Register a codec for a GraphQL scalar type name (e.g. `DateTime`) on
 * [RelayStore.scalarCodecs]. When a normalization scalar selection carries
 * that type name ([io.relaykotlin.runtime.query.NormalizationSelection.ScalarField.concreteType],
 * emitted by codegen from the schema), the payload value is [decode]d
 * before storage, so readers and generated `parseData` see the typed
 * value instead of `Any`/String. Persistence [encode]s typed values back
 * to JSON-safe scalars and restores them through the same codec, instead
 * of the previous lossy `toString()` round-trip.
 */
public class ScalarCodec<T : Any>(
    public val typeName: String,
    private val decodeFn: (Any?) -> T?,
    private val encodeFn: (T) -> Any?,
    private val matchesFn: (Any?) -> Boolean,
) {
    public fun decode(value: Any?): Any? = if (value == null) null else decodeFn(value)
    public fun encode(value: Any?): Any? {
        @Suppress("UNCHECKED_CAST")
        return if (value == null) null else encodeFn(value as T)
    }
    public fun matches(value: Any?): Boolean = value != null && matchesFn(value)
}

/** Registry of [ScalarCodec]s keyed by GraphQL scalar type name. */
public class ScalarCodecRegistry {
    private val byType = mutableMapOf<String, ScalarCodec<*>>()

    public fun register(codec: ScalarCodec<*>): ScalarCodecRegistry {
        byType[codec.typeName] = codec
        return this
    }

    public inline fun <reified T : Any> register(
        typeName: String,
        noinline decode: (Any?) -> T?,
        noinline encode: (T) -> Any?,
    ): ScalarCodecRegistry = register(
        ScalarCodec(typeName, decode, encode) { it is T },
    )

    public fun registerAll(other: ScalarCodecRegistry): ScalarCodecRegistry {
        byType.putAll(other.byType)
        return this
    }

    public fun codecFor(typeName: String?): ScalarCodec<*>? =
        typeName?.let { byType[it] }

    /** Codec whose typed value [value] is an instance of, if any. */
    public fun codecForValue(value: Any?): ScalarCodec<*>? =
        byType.values.firstOrNull { it.matches(value) }

    public fun isEmpty(): Boolean = byType.isEmpty()
}
