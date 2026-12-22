package io.github.palindrom615.relay.runtime.query

/**
 * Typed operation variables (loop6 L6-2).
 *
 * The compiler adapter generates a nested `Variables` class for every
 * operation (and for fragments declaring `@argumentDefinitions`) that
 * implements this interface, e.g.
 *
 * ```kotlin
 * object ViewerQuery : RelayQuery<ViewerQuery.Data> {
 *     data class Variables(val id: String) : RelayVariables<ViewerQuery> {
 *         override fun toVariablesMap(): Map<String, Any?> = mapOf("id" to id)
 *     }
 *     // ...
 * }
 * ```
 *
 * [TOperation] is a phantom type binding the variables to the operation
 * (or fragment) object they belong to: the typed hook/imperative
 * overloads (`useLazyLoadQuery(query, ViewerQuery.Variables(id))`,
 * `fetchQuery(env, query, variables)`, `MutationConfig(variables = ...)`,
 * `loadQuery(...)`, ...) require `RelayVariables<TQuery>` for the exact
 * query type passed, so another operation's `Variables` is a compile
 * error instead of a silently wrong variable map. Operations without
 * variables generate a `data object Variables : RelayVariables<Op>`
 * whose map is empty; [NoVariables] is the hand-written equivalent.
 *
 * The untyped `Map<String, Any?>` overloads remain available everywhere
 * for dynamic variables (route params, refetch merges, tests); they are
 * not deprecated. Generated input-object types keep their own
 * `toVariablesMap()` but do not implement this interface: they are
 * nested variable values, not an operation's variable set.
 */
public interface RelayVariables<out TOperation> {
    /** Wire-form variable map: enums by name, inputs as nested maps. */
    public fun toVariablesMap(): Map<String, Any?>

    /** Alias for [toVariablesMap]. */
    public fun toMap(): Map<String, Any?> = toVariablesMap()
}

/**
 * Empty variables for hand-written operations that declare none.
 * `RelayVariables<Nothing>` (covariant [RelayVariables]) is accepted by
 * every typed overload; generated operations prefer their own nested
 * `Variables` object, which additionally binds to that operation.
 */
public data object NoVariables : RelayVariables<Nothing> {
    override fun toVariablesMap(): Map<String, Any?> = emptyMap()
}
