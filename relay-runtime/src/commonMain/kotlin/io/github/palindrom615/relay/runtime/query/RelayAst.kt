package io.github.palindrom615.relay.runtime.query

import io.github.palindrom615.relay.runtime.store.DataID

public enum class OperationKind {
    QUERY,
    MUTATION,
    SUBSCRIPTION,
}

public data class RequestParameters(
    val name: String,
    val operationKind: OperationKind,
    val id: String? = null,
    val text: String? = null,
    /** relay-compiler `params.cacheID` (md5 of the operation text); null for hand-built requests. */
    val cacheID: String? = null,
    /**
     * relay-compiler `params.metadata` (loop5 L5-3): carries
     * `@live`/`@client_polling` as [RequestMetadata.live] when the
     * operation was annotated with those directives. Null for plain
     * operations and hand-built requests. See [LiveQueryMetadata] for
     * how the compiler lowers each directive.
     */
    val metadata: RequestMetadata? = null,
)

public data class ConcreteRequest(
    val params: RequestParameters,
    val operation: NormalizationOperation,
    val fragment: ReaderFragment,
)

// --- Reader AST (used by RelayReader for Data Masking) ---

public sealed interface ReaderArgument {
    public val name: String

    public data class Literal(override val name: String, val value: Any?) : ReaderArgument
    public data class Variable(override val name: String, val variableName: String) : ReaderArgument
}

public sealed interface ReaderArgumentDefinition {
    public val name: String

    public data class LocalArgument(override val name: String, val defaultValue: Any? = null) : ReaderArgumentDefinition
    public data class RootArgument(override val name: String) : ReaderArgumentDefinition
}

public enum class CatchTo {
    RESULT,
    NULL,
}

public sealed interface RelayResult<out T> {
    public data class Ok<out T>(val value: T) : RelayResult<T>
    public data class Err(val errors: List<Throwable>) : RelayResult<Nothing>

    public fun getOrNull(): T? = (this as? Ok)?.value
}

public inline fun <T> RelayResult<T>.getOrElse(onError: (List<Throwable>) -> T): T = when (this) {
    is RelayResult.Ok -> value
    is RelayResult.Err -> onError(errors)
}

/**
 * `@required(action:)` values, mirroring relay-compiler 21.0.1's
 * `RequiredFieldAction` enum (loop6 L6-5). All four make the generated
 * property non-null; they differ only in what happens when the field is
 * null at read time:
 *
 * - [NONE]: the parent object reads as null, silently.
 * - [LOG]: a `RelayLogEvent.MissingRequiredField` is logged through the
 *   environment logger (relay-runtime's `relayFieldLogger` equivalent)
 *   and the parent object reads as null.
 * - [THROW]: reading throws [RequiredFieldMissingException].
 * - [DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD]: behaves exactly
 *   like [THROW]; it only bypasses the compiler's optional
 *   `disallow_required_action_throw_on_semantically_nullable_fields`
 *   validation, so the adapter preserves it instead of rejecting the
 *   artifact (the previous parser errored on this action).
 */
public enum class RequiredAction {
    NONE,
    LOG,
    THROW,
    DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD,
}

/**
 * Thrown when an `@required(action: THROW)` (or
 * `DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD`) field is null.
 * [path] is the response-key path from the fragment root (e.g.
 * `viewer.name`); [owner] is the fragment/operation name when known.
 * The message matches relay-runtime 21.0.1:
 * `Relay: Missing @required value at path 'viewer.name' in 'MyQuery'.`
 */
public class RequiredFieldMissingException(
    public val path: String,
    public val owner: String? = null,
) : RuntimeException(
    if (owner != null) {
        "Relay: Missing @required value at path '$path' in '$owner'."
    } else {
        "Relay: Missing @required value at path '$path'."
    },
)

/**
 * Thrown when reading a field that carries a stored GraphQL field error
 * (`__errors` on its record) under `@throwOnFieldError` — on the
 * query/fragment (artifact `metadata.throwOnFieldError`, loop6 L6-4) or
 * on the individual field selection. The message matches relay-runtime
 * 21.0.1; [fieldPath] is the response-key path of the errored field and
 * [errors] the server error messages stored for it. `@catch` converts
 * this into `RelayResult.Err` / null instead of letting it propagate,
 * matching relay-runtime.
 */
public class FieldErrorException(
    public val fieldPath: String,
    public val errors: List<String>,
) : RuntimeException(
    "Relay: Unexpected response payload - check server logs for details.",
)

public sealed interface ReaderSelection {
    public data class ScalarField(
        val name: String,
        val alias: String? = null,
        val args: List<ReaderArgument> = emptyList(),
        val storageKey: String? = null,
        /** GraphQL scalar type name when known (codegen, from schema); drives [io.github.palindrom615.relay.runtime.store.ScalarCodec] decode. */
        val concreteType: String? = null,
        /**
         * Field-level `@throwOnFieldError` (loop6 L6-4): codegen sets this
         * when the SDL field definition carries the directive, and the
         * reader throws [FieldErrorException] if the field has a stored
         * GraphQL error. Note relay-compiler 21.0.1 only defines
         * `@throwOnFieldError` on QUERY | FRAGMENT_DEFINITION (see
         * [ReaderFragment.throwOnFieldError]) and ignores it on field
         * definitions; honoring the field-level form is a deliberate
         * Kotlin-side extension for schemas that annotate fields.
         */
        val throwOnFieldError: Boolean = false,
    ) : ReaderSelection {
        val responseKey: String get() = alias ?: name
    }

    public data class LinkedField(
        val name: String,
        val alias: String? = null,
        val args: List<ReaderArgument> = emptyList(),
        val storageKey: String? = null,
        val plural: Boolean = false,
        val concreteType: String? = null,
        val selections: List<ReaderSelection> = emptyList(),
        /** Field-level `@throwOnFieldError`; see [ScalarField.throwOnFieldError]. */
        val throwOnFieldError: Boolean = false,
    ) : ReaderSelection {
        val responseKey: String get() = alias ?: name
    }

    public data class FragmentSpread(
        val name: String,
        val args: List<ReaderArgument> = emptyList(),
    ) : ReaderSelection

    public data class InlineFragment(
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
    public data class Condition(
        val condition: String,
        val passingValue: Boolean,
        val selections: List<ReaderSelection> = emptyList(),
    ) : ReaderSelection

    public data class RequiredField(
        val field: ReaderSelection,
        val action: RequiredAction,
        val path: String,
    ) : ReaderSelection

    public data class CatchField(
        val field: ReaderSelection,
        val to: CatchTo = CatchTo.RESULT,
    ) : ReaderSelection

    public data class ClientExtension(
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
     * [io.github.palindrom615.relay.runtime.store.RelayResolverRegistry] (by parent type +
     * field name, or by [resolverModule]); [resolverFunction] is the
     * hand-built-AST shortcut and wins over the registry when set.
     */
    public data class RelayResolver(
        val name: String,
        val alias: String? = null,
        val fragment: ReaderFragment? = null,
        val args: List<ReaderArgument> = emptyList(),
        val resolverFunction: ((Map<String, Any?>?) -> Any?)? = null,
        val fragmentName: String? = null,
        /** e.g. `FixturesClient.greeting` from `require('../src/FixturesClient').greeting`. */
        val resolverModule: String? = null,
        val path: String? = null,
        /**
         * Compiler `normalizationInfo` (loop6 L6-1): set on the backing
         * field of a client edge to a `@weak` client type
         * (`{kind: "WeakModel", concreteType, plural}`); null otherwise.
         */
        val normalizationInfo: ResolverNormalizationInfo? = null,
    ) : ReaderSelection {
        val responseKey: String get() = alias ?: name
    }

    /**
     * Client edge to a client-defined type (loop6 L6-1): an
     * object-returning Relay Resolver selected with sub-selections,
     * lowered by relay-compiler to
     * `{kind: "ClientEdgeToClientObject", concreteType, modelResolvers,
     * serverObjectOperations, backingField, linkedField}`.
     *
     * [backingField] is the resolver field; its return value is the
     * target model: for a `@weak` type ([ReaderSelection.RelayResolver.normalizationInfo]
     * set) the full model object, for a strong type an `{id}` reference
     * whose model is produced by [modelResolvers] (keyed by concrete
     * type; the `__relay_model_instance` resolver). [linkedField]
     * carries the sub-selections read against the materialized client
     * record (`client:<Type>:<id>` strong,
     * `client:<Type>:<parentId>:$r:<field>[:<index>]` weak, mirroring
     * relay-runtime). [serverObjectOperations] is carried for artifact
     * fidelity; the pinned compiler emits null there (server edges
     * nested inside client objects carry their own operation).
     */
    public data class ClientEdgeToClientObject(
        val backingField: RelayResolver,
        val linkedField: LinkedField,
        val concreteType: String? = null,
        val modelResolvers: Map<String, RelayResolver> = emptyMap(),
        val serverObjectOperations: List<ConcreteRequest> = emptyList(),
    ) : ReaderSelection {
        val responseKey: String get() = linkedField.responseKey
    }

    /**
     * Client edge to a server `Node` type (loop6 L6-1): lowered to
     * `{kind: "ClientEdgeToServerObject", operation, backingField,
     * linkedField}`. The backing resolver returns `{id}` (or the id
     * string); [linkedField] sub-selections are read from that server
     * record. When the record (or its selected fields) is not in the
     * store the snapshot is missing data and carries a
     * [io.github.palindrom615.relay.runtime.store.MissingClientEdge] for [operation]
     * (the compiler-generated `ClientEdgeQuery_*` `node(id:)` query;
     * consuming selections require `@waterfall` in the document).
     * [operationName] is set when the artifact references the operation
     * by `require(...)` and generated code has not resolved it to the
     * generated query object.
     */
    public data class ClientEdgeToServerObject(
        val backingField: RelayResolver,
        val linkedField: LinkedField,
        val operation: ConcreteRequest? = null,
        val operationName: String? = null,
    ) : ReaderSelection {
        val responseKey: String get() = linkedField.responseKey
    }

    /**
     * `@inline` fragment spread. Fields are not merged into the parent
     * snapshot (matching relay-runtime); the spread is recorded under
     * `__fragments[name]` so
     * [io.github.palindrom615.relay.runtime.store.readInlineData] can read them
     * synchronously without subscribing. The compiler emits this kind in
     * reader ASTs; the
     * `@inline` fragment artifact itself is `{kind: "InlineDataFragment",
     * name}` with no selections.
     */
    public data class InlineDataFragmentSpread(
        val name: String,
        val selections: List<ReaderSelection> = emptyList(),
        val args: List<ReaderArgument> = emptyList(),
        val argumentDefinitions: List<ReaderArgumentDefinition> = emptyList(),
    ) : ReaderSelection
}

public data class ReaderFragment(
    val name: String,
    val type: String,
    val argumentDefinitions: List<ReaderArgumentDefinition> = emptyList(),
    val selections: List<ReaderSelection> = emptyList(),
    /**
     * `@throwOnFieldError` on the query/fragment definition (loop6
     * L6-4): the compiler lowers it to artifact
     * `metadata: {throwOnFieldError: true}` (verified against
     * relay-compiler 21.0.1; the directive is stripped from the
     * operation text). When true, reading any field under this fragment
     * that carries a stored GraphQL error throws [FieldErrorException]
     * instead of returning null, and codegen types
     * `@semanticNonNull` fields as non-null. `@catch` still converts
     * field errors to `RelayResult.Err` / null.
     */
    val throwOnFieldError: Boolean = false,
)

/**
 * relay-compiler `normalizationInfo` on a client-edge backing field
 * (loop6 L6-1). The pinned compiler emits only
 * `{kind: "WeakModel", concreteType, plural}` for edges to `@weak`
 * client types; [kind] is carried verbatim so unknown future kinds
 * fail fast in the reader instead of being silently misread.
 */
public data class ResolverNormalizationInfo(
    val kind: String,
    val concreteType: String? = null,
    val plural: Boolean = false,
)

// --- Normalization AST (used by RelayResponseNormalizer) ---

public sealed interface NormalizationArgument {
    public val name: String

    public data class Literal(override val name: String, val value: Any?) : NormalizationArgument
    public data class Variable(override val name: String, val variableName: String) : NormalizationArgument
}

public data class NormalizationArgumentDefinition(
    val name: String,
    val defaultValue: Any? = null,
)

public sealed interface NormalizationSelection {
    public data class ScalarField(
        val name: String,
        val alias: String? = null,
        val args: List<NormalizationArgument> = emptyList(),
        val storageKey: String? = null,
        /** See [ReaderSelection.ScalarField.concreteType]. */
        val concreteType: String? = null,
    ) : NormalizationSelection {
        val responseKey: String get() = alias ?: name
    }

    public data class LinkedField(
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

    public data class LinkedHandle(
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

    public data class InlineFragment(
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
    public data class TypeDiscriminator(
        val abstractKey: String,
    ) : NormalizationSelection

    public data class Condition(
        val condition: String,
        val passingValue: Boolean,
        val selections: List<NormalizationSelection> = emptyList(),
    ) : NormalizationSelection

    public data class ClientExtension(
        val selections: List<NormalizationSelection> = emptyList(),
    ) : NormalizationSelection

    public data class ScalarHandle(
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
     * is the compiler's flag: true for scalar-output and weak-model
     * backing fields, false for edges to server/strong types (verified
     * against relay-compiler 21.0.1 artifacts; see
     * docs/client-extensions-and-resolvers.md).
     */
    public data class RelayResolver(
        val name: String,
        val alias: String? = null,
        val args: List<NormalizationArgument> = emptyList(),
        val storageKey: String? = null,
        val fragment: InlineFragment? = null,
        val isOutputType: Boolean = false,
    ) : NormalizationSelection {
        val responseKey: String get() = alias ?: name
    }

    /**
     * Normalization side of a client edge to a client type (loop6
     * L6-1): `{kind: "ClientEdgeToClientObject", backingField,
     * linkedField}`. Only the backing field's root-fragment selections
     * normalize from the server payload; [linkedField] sub-selections
     * are client-only (resolver fields on the materialized client
     * record) and never write from the payload. Client edges to server
     * types have no normalization wrapper: the backing field appears
     * as a plain [RelayResolver].
     */
    public data class ClientEdgeToClientObject(
        val backingField: RelayResolver,
        val linkedField: LinkedField,
    ) : NormalizationSelection {
        val responseKey: String get() = linkedField.responseKey
    }

    public data class Defer(
        val label: String,
        val selections: List<NormalizationSelection> = emptyList(),
    ) : NormalizationSelection

    public data class Stream(
        val label: String,
        val selections: List<NormalizationSelection> = emptyList(),
    ) : NormalizationSelection
}

public data class NormalizationOperation(
    val name: String,
    val argumentDefinitions: List<NormalizationArgumentDefinition> = emptyList(),
    val selections: List<NormalizationSelection> = emptyList(),
)

// --- Typed Relay Operation & Fragment Contracts (Data Masking) ---

/**
 * Opaque fragment reference token enforcing Relay Data Masking at compile time.
 * Parents hold a [FragmentRef] without being able to read [TData] fields directly.
 */
public interface FragmentRef<out TData> {
    public val __id: DataID
    public val __fragments: Map<String, Map<String, Any?>>
}

public data class DefaultFragmentRef<out TData>(
    override val __id: DataID,
    override val __fragments: Map<String, Map<String, Any?>>,
) : FragmentRef<TData>

public interface RelayQuery<TData> {
    public val request: ConcreteRequest
    public fun parseData(raw: Map<String, Any?>): TData
}

public interface RelayMutation<TData> {
    public val request: ConcreteRequest
    public fun parseData(raw: Map<String, Any?>): TData
}

public interface RelaySubscription<TData> {
    public val request: ConcreteRequest
    public fun parseData(raw: Map<String, Any?>): TData
}

public interface RelayFragment<TKey : FragmentRef<TData>, TData> {
    public val fragment: ReaderFragment
    public fun parseData(raw: Map<String, Any?>): TData
}

public data class PaginationMetadata(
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

public interface RelayRefetchableFragment<TKey : FragmentRef<TData>, TData> : RelayFragment<TKey, TData> {
    public val refetchQuery: RelayQuery<*>
}

public interface RelayPaginationFragment<TKey : FragmentRef<TData>, TData> : RelayRefetchableFragment<TKey, TData> {
    public val paginationMetadata: PaginationMetadata
}

/**
 * Runtime registry of abstract type -> concrete possible types, for inline
 * fragments whose AST carries neither an `abstractKey` discriminator value
 * nor [ReaderSelection.InlineFragment.possibleTypes] (e.g. hand-written ASTs
 * or artifacts generated without schema-aware codegen). Register the
 * schema-derived map once at startup; generated schema types can emit it.
 */
public object PossibleTypesRegistry {
    private val lock = io.github.palindrom615.relay.runtime.store.StoreLock()
    private val registry = mutableMapOf<String, Set<String>>()

    public fun register(abstractType: String, possibleTypes: Set<String>) {
        lock.withLock { registry[abstractType] = possibleTypes.toSet() }
    }

    public fun registerAll(possibleTypes: Map<String, Set<String>>) {
        lock.withLock {
            for ((type, types) in possibleTypes) registry[type] = types.toSet()
        }
    }

    public fun unregister(abstractType: String) {
        lock.withLock { registry.remove(abstractType) }
    }

    public fun clear() {
        lock.withLock { registry.clear() }
    }

    /** Returns a copy; mutating it (or the set passed to [register]) cannot affect the registry. */
    public fun possibleTypesFor(abstractType: String): Set<String> =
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
public fun matchesInlineFragmentType(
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
