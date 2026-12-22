package io.github.palindrom615.relay.runtime

/**
 * Marks internal Relay-Kotlin runtime APIs that are subject to change between releases
 * (for example, during internal store/reader optimizations). Application code should use
 * the stable public APIs in `relay-runtime` and `relay-compose` instead.
 */
@RequiresOptIn(
    level = RequiresOptIn.Level.ERROR,
    message = "This is an internal Relay-Kotlin API and may change without notice.",
)
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.TYPEALIAS,
)
public annotation class RelayInternalApi
