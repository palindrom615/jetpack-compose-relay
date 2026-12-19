package io.relaykotlin.runtime.query

import io.relaykotlin.runtime.store.DataID

enum class OperationKind {
    QUERY,
    MUTATION,
    SUBSCRIPTION,
}

data class RequestParameters(
    val name: String,
    val operationKind: OperationKind,
    val id: String? = null,
    val text: String? = null,
    /** relay-compiler `params.cacheID` (md5 of the operation text); null for hand-built requests. */
    val cacheID: String? = null,
)

data class ConcreteRequest(
    val params: RequestParameters,
    val operation: NormalizationOperation,
    val fragment: ReaderFragment,
)

// --- Reader AST (used by RelayReader for Data Masking) ---

sealed interface ReaderArgument {
    val name: String

    data class Literal(override val name: String, val value: Any?) : ReaderArgument
    data class Variable(override val name: String, val variableName: String) : ReaderArgument
}

sealed interface ReaderArgumentDefinition {
    val name: String

    data class LocalArgument(override val name: String, val defaultValue: Any? = null) : ReaderArgumentDefinition
    data class RootArgument(override val name: String) : ReaderArgumentDefinition
}

enum class CatchTo {
    RESULT,
    NULL,
}

sealed interface RelayResult<out T> {
    data class Ok<out T>(val value: T) : RelayResult<T>
    data class Err(val errors: List<Throwable>) : RelayResult<Nothing>

    fun getOrNull(): T? = (this as? Ok)?.value
}

inline fun <T> RelayResult<T>.getOrElse(onError: (List<Throwable>) -> T): T = when (this) {
    is RelayResult.Ok -> value
    is RelayResult.Err -> onError(errors)
}

enum class RequiredAction {
    NONE,
    LOG,
    THROW,
}

class RequiredFieldMissingException(val path: String) :
    RuntimeException("Relay @required field at path '$path' was null")

sealed interface ReaderSelection {
    data class ScalarField(
        val name: String,
        val alias: String? = null,
        val args: List<ReaderArgument> = emptyList(),
        val storageKey: String? = null,
        /** GraphQL scalar type name when known (codegen, from schema); drives [io.relaykotlin.runtime.store.ScalarCodec] decode. */
        val concreteType: String? = null,
    ) : ReaderSelection {
        val responseKey: String get() = alias ?: name
    }

    data class LinkedField(
        val name: String,
        val alias: String? = null,
        val args: List<ReaderArgument> = emptyList(),
        val storageKey: String? = null,
        val plural: Boolean = false,
        val concreteType: String? = null,
        val selections: List<ReaderSelection> = emptyList(),
    ) : ReaderSelection {
        val responseKey: String get() = alias ?: name
    }

    data class FragmentSpread(
        val name: String,
        val args: List<ReaderArgument> = emptyList(),
    ) : ReaderSelection

    data class InlineFragment(
        val type: String,
        val selections: List<ReaderSelection> = emptyList(),
        /**
         * Relay abstract-type discriminator key (e.g. `__isNode`) emitted by
         * relay-compiler for inline fragments on interfaces/unions. When set,
         * the fragment matches iff the record carries a non-null value under
         * this key (written by [NormalizationSelection.TypeDiscriminator]).
         */
        val abstractKey: String? = null,
        /**
         * Concrete possible types of [type] when known (schema-derived at
         * codegen time or set manually). Fallback match when no
         * [abstractKey] value is present; see [matchesInlineFragmentType].
         */
        val possibleTypes: Set<String> = emptySet(),
    ) : ReaderSelection

    /**
     * `@include(if:)` / `@skip(if:)` guard, mirroring the normalization AST.
     * [selections] are read only when the boolean variable named [condition]
     * equals [passingValue]; otherwise they are absent from the snapshot and
     * do not mark it as missing data.
     */
    data class Condition(
        val condition: String,
        val passingValue: Boolean,
        val selections: List<ReaderSelection> = emptyList(),
    ) : ReaderSelection

    data class RequiredField(
        val field: ReaderSelection,
        val action: RequiredAction,
        val path: String,
    ) : ReaderSelection

    data class CatchField(
        val field: ReaderSelection,
        val to: CatchTo = CatchTo.RESULT,
    ) : ReaderSelection

    data class ClientExtension(
        val selections: List<ReaderSelection> = emptyList(),
    ) : ReaderSelection

    /**
     * Relay Resolver field. The official compiler emits
     * `{kind: "RelayResolver", name, alias, args,
     * fragment: {kind: "FragmentSpread", name: <rootFragment>},
     * resolverModule: require('<module>').<export>, path}`.
     * [fragmentName] is that root fragment; generated Kotlin resolves it to
     * the generated fragment object so [fragment] carries the dependency
     * selections. The resolver implementation itself is Kotlin code
     * registered in
     * [io.relaykotlin.runtime.store.RelayResolverRegistry] (by parent type +
     * field name, or by [resolverModule]); [resolverFunction] is the
     * hand-built-AST shortcut and wins over the registry when set.
     */
    data class RelayResolver(
        val name: String,
        val alias: String? = null,
        val fragment: ReaderFragment? = null,
        val args: List<ReaderArgument> = emptyList(),
        val resolverFunction: ((Map<String, Any?>?) -> Any?)? = null,
        val fragmentName: String? = null,
        /** e.g. `FixturesClient.greeting` from `require('../src/FixturesClient').greeting`. */
        val resolverModule: String? = null,
        val path: String? = null,
    ) : ReaderSelection {
        val responseKey: String get() = alias ?: name
    }

    /**
     * `@inline` fragment spread. Fields are not merged into the parent
     * snapshot (matching relay-runtime); the spread is recorded under
     * `__fragments[name]` so
     * [io.relaykotlin.runtime.store.readInlineData] can read them
     * synchronously without subscribing. The compiler emits this kind in
     * reader ASTs; the
     * `@inline` fragment artifact itself is `{kind: "InlineDataFragment",
     * name}` with no selections.
     */
    data class InlineDataFragmentSpread(
        val name: String,
        val selections: List<ReaderSelection> = emptyList(),
        val args: List<ReaderArgument> = emptyList(),
        val argumentDefinitions: List<ReaderArgumentDefinition> = emptyList(),
    ) : ReaderSelection
}

data class ReaderFragment(
    val name: String,
    val type: String,
    val argumentDefinitions: List<ReaderArgumentDefinition> = emptyList(),
    val selections: List<ReaderSelection> = emptyList(),
)

// --- Normalization AST (used by RelayResponseNormalizer) ---

sealed interface NormalizationArgument {
    val name: String

    data class Literal(override val name: String, val value: Any?) : NormalizationArgument
    data class Variable(override val name: String, val variableName: String) : NormalizationArgument
}

data class NormalizationArgumentDefinition(
    val name: String,
    val defaultValue: Any? = null,
)

sealed interface NormalizationSelection {
    data class ScalarField(
        val name: String,
        val alias: String? = null,
        val args: List<NormalizationArgument> = emptyList(),
        val storageKey: String? = null,
        /** See [ReaderSelection.ScalarField.concreteType]. */
        val concreteType: String? = null,
    ) : NormalizationSelection {
        val responseKey: String get() = alias ?: name
    }

    data class LinkedField(
        val name: String,
        val alias: String? = null,
        val args: List<NormalizationArgument> = emptyList(),
        val storageKey: String? = null,
        val plural: Boolean = false,
        val concreteType: String? = null,
        val selections: List<NormalizationSelection> = emptyList(),
    ) : NormalizationSelection {
        val responseKey: String get() = alias ?: name
    }

    data class LinkedHandle(
        val name: String,
        val alias: String? = null,
        val args: List<NormalizationArgument> = emptyList(),
        val handle: String,
        val key: String,
        val filters: List<String>? = null,
        /** Directive arguments for the handler (e.g. `connections`), distinct from field [args]. */
        val handleArgs: List<NormalizationArgument> = emptyList(),
    ) : NormalizationSelection {
        val responseKey: String get() = alias ?: name
    }

    data class InlineFragment(
        val type: String,
        val selections: List<NormalizationSelection> = emptyList(),
        /** See [ReaderSelection.InlineFragment.abstractKey]. */
        val abstractKey: String? = null,
        /** See [ReaderSelection.InlineFragment.possibleTypes]. */
        val possibleTypes: Set<String> = emptySet(),
    ) : NormalizationSelection

    /**
     * relay-compiler abstract-type discriminator: copies the payload value
     * under [abstractKey] (e.g. `__isNode`) onto the record so reader and
     * normalizer inline fragments on abstract types can match against it.
     */
    data class TypeDiscriminator(
        val abstractKey: String,
    ) : NormalizationSelection

    data class Condition(
        val condition: String,
        val passingValue: Boolean,
        val selections: List<NormalizationSelection> = emptyList(),
    ) : NormalizationSelection

    data class ClientExtension(
        val selections: List<NormalizationSelection> = emptyList(),
    ) : NormalizationSelection

    data class ScalarHandle(
        val name: String,
        val alias: String? = null,
        val args: List<NormalizationArgument> = emptyList(),
        val handle: String,
        val key: String = "",
        val filters: List<String>? = null,
        /** Directive arguments for the handler (e.g. `connections` for `@deleteEdge`). */
        val handleArgs: List<NormalizationArgument> = emptyList(),
    ) : NormalizationSelection {
        val responseKey: String get() = alias ?: name
    }

    /**
     * Normalization side of a Relay Resolver: [fragment] is the inline
     * fragment carrying the root fragment's selections, which normalize
     * from the server payload like ordinary selections. The resolver field
     * itself is computed at read time and never written from the payload
     * (the compiler strips it from the operation text). [isOutputType]
     * marks resolvers whose return type is an object type; those are not
     * modeled yet (see docs/client-extensions-and-resolvers.md).
     */
    data class RelayResolver(
        val name: String,
        val alias: String? = null,
        val args: List<NormalizationArgument> = emptyList(),
        val storageKey: String? = null,
        val fragment: InlineFragment? = null,
        val isOutputType: Boolean = false,
    ) : NormalizationSelection {
        val responseKey: String get() = alias ?: name
    }

    data class Defer(
        val label: String,
        val selections: List<NormalizationSelection> = emptyList(),
    ) : NormalizationSelection

    data class Stream(
        val label: String,
        val selections: List<NormalizationSelection> = emptyList(),
    ) : NormalizationSelection
}

data class NormalizationOperation(
    val name: String,
    val argumentDefinitions: List<NormalizationArgumentDefinition> = emptyList(),
    val selections: List<NormalizationSelection> = emptyList(),
)

// --- Typed Relay Operation & Fragment Contracts (Data Masking) ---

/**
 * Opaque fragment reference token enforcing Relay Data Masking at compile time.
 * Parents hold a [FragmentRef] without being able to read [TData] fields directly.
 */
interface FragmentRef<out TData> {
    val __id: DataID
    val __fragments: Map<String, Map<String, Any?>>
}

data class DefaultFragmentRef<out TData>(
    override val __id: DataID,
    override val __fragments: Map<String, Map<String, Any?>>,
) : FragmentRef<TData>

interface RelayQuery<TData> {
    val request: ConcreteRequest
    fun parseData(raw: Map<String, Any?>): TData
}

interface RelayMutation<TData> {
    val request: ConcreteRequest
    fun parseData(raw: Map<String, Any?>): TData
}

interface RelaySubscription<TData> {
    val request: ConcreteRequest
    fun parseData(raw: Map<String, Any?>): TData
}

interface RelayFragment<TKey : FragmentRef<TData>, TData> {
    val fragment: ReaderFragment
    fun parseData(raw: Map<String, Any?>): TData
}

data class PaginationMetadata(
    val connectionKey: String,
    val countVariable: String = "count",
    val cursorVariable: String = "cursor",
    val backwardCountVariable: String? = null,
    val backwardCursorVariable: String? = null,
    val connectionPath: List<String>,
    /**
     * Refetch-query variable carrying the fragment owner's ID. `null` (default)
     * means derive it from the refetch operation's argument definitions
     * (`"id"` if declared, else the single non-pagination variable); set
     * explicitly when derivation would be ambiguous. Never set for root
     * (`Query`) fragments.
     */
    val idVariable: String? = null,
)

interface RelayRefetchableFragment<TKey : FragmentRef<TData>, TData> : RelayFragment<TKey, TData> {
    val refetchQuery: RelayQuery<*>
}

interface RelayPaginationFragment<TKey : FragmentRef<TData>, TData> : RelayRefetchableFragment<TKey, TData> {
    val paginationMetadata: PaginationMetadata
}

/**
 * Runtime registry of abstract type -> concrete possible types, for inline
 * fragments whose AST carries neither an `abstractKey` discriminator value
 * nor [ReaderSelection.InlineFragment.possibleTypes] (e.g. hand-written ASTs
 * or artifacts generated without schema-aware codegen). Register the
 * schema-derived map once at startup; generated schema types can emit it.
 */
object PossibleTypesRegistry {
    private val lock = io.relaykotlin.runtime.store.StoreLock()
    private val registry = mutableMapOf<String, Set<String>>()

    fun register(abstractType: String, possibleTypes: Set<String>) {
        lock.withLock { registry[abstractType] = possibleTypes.toSet() }
    }

    fun registerAll(possibleTypes: Map<String, Set<String>>) {
        lock.withLock {
            for ((type, types) in possibleTypes) registry[type] = types.toSet()
        }
    }

    fun unregister(abstractType: String) {
        lock.withLock { registry.remove(abstractType) }
    }

    fun clear() {
        lock.withLock { registry.clear() }
    }

    /** Returns a copy; mutating it (or the set passed to [register]) cannot affect the registry. */
    fun possibleTypesFor(abstractType: String): Set<String> =
        lock.withLock { registry[abstractType]?.toSet() ?: emptySet() }
}

/**
 * Whether an inline fragment on [type] applies to a record/payload whose
 * concrete type is [typename]. Precedence, mirroring Relay:
 *
 * 1. Concrete match: [typename] == [type].
 * 2. Discriminator: [abstractKey] is set and [abstractKeyValue] (the payload
 *    or record value under that key, written by
 *    [NormalizationSelection.TypeDiscriminator]) is non-null — the compiler
 *    only emits the discriminator for subtypes of the abstract type.
 * 3. Possible types: [typename] is in the AST-carried [possibleTypes] or in
 *    [PossibleTypesRegistry] for [type].
 *
 * There is deliberately no hardcoded abstract type (the old `"Node"` special
 * case matched every record): an abstract fragment with no discriminator and
 * no possible-types metadata does not match.
 */
fun matchesInlineFragmentType(
    type: String,
    typename: String,
    abstractKey: String? = null,
    abstractKeyValue: Any? = null,
    possibleTypes: Set<String> = emptySet(),
): Boolean {
    if (typename == type) return true
    if (abstractKey != null && abstractKeyValue is Boolean) return abstractKeyValue
    if (abstractKey != null && abstractKeyValue != null) return true
    if (typename in possibleTypes) return true
    if (typename in PossibleTypesRegistry.possibleTypesFor(type)) return true
    return false
}
