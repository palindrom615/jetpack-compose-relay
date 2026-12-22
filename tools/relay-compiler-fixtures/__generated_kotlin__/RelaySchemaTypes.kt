/**
 * @generated SignedSource<<8081f4f28adde2f8119e2e215dd0ac47>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.PossibleTypesRegistry


/** Abstract type -> concrete possible types, derived from the schema. */
public object RelayPossibleTypes {
    public val map: Map<String, Set<String>> = mapOf(
        "Actor" to setOf("User"),
        "Node" to setOf("Comment", "Post", "User"),
        "SearchResult" to setOf("Comment", "Post", "User"),
    )

    public fun register(): Unit = PossibleTypesRegistry.registerAll(map)
}

public enum class CatchFieldTo {
    NULL,
    RESULT,
    UNKNOWN__,
    ;
    public companion object {
        public fun safeValueOf(raw: String?): CatchFieldTo = when (raw) {
            "NULL" -> NULL
            "RESULT" -> RESULT
            else -> UNKNOWN__
        }

        public fun wireNameOf(value: CatchFieldTo): String = when (value) {
            NULL -> "NULL"
            RESULT -> "RESULT"
            UNKNOWN__ -> "UNKNOWN__"
        }
    }
}

public enum class KeywordEnum {
    data,
    `object`,
    `when`,
    UNKNOWN__,
    ;
    public companion object {
        public fun safeValueOf(raw: String?): KeywordEnum = when (raw) {
            "data" -> data
            "object" -> `object`
            "when" -> `when`
            else -> UNKNOWN__
        }

        public fun wireNameOf(value: KeywordEnum): String = when (value) {
            data -> "data"
            `object` -> "object"
            `when` -> "when"
            UNKNOWN__ -> "UNKNOWN__"
        }
    }
}

public enum class PostStatus {
    ARCHIVED,
    DRAFT,
    PUBLISHED,
    UNKNOWN__,
    ;
    public companion object {
        public fun safeValueOf(raw: String?): PostStatus = when (raw) {
            "ARCHIVED" -> ARCHIVED
            "DRAFT" -> DRAFT
            "PUBLISHED" -> PUBLISHED
            else -> UNKNOWN__
        }

        public fun wireNameOf(value: PostStatus): String = when (value) {
            ARCHIVED -> "ARCHIVED"
            DRAFT -> "DRAFT"
            PUBLISHED -> "PUBLISHED"
            UNKNOWN__ -> "UNKNOWN__"
        }
    }
}

public enum class RequiredFieldAction {
    DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD,
    LOG,
    NONE,
    THROW,
    UNKNOWN__,
    ;
    public companion object {
        public fun safeValueOf(raw: String?): RequiredFieldAction = when (raw) {
            "DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD" -> DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD
            "LOG" -> LOG
            "NONE" -> NONE
            "THROW" -> THROW
            else -> UNKNOWN__
        }

        public fun wireNameOf(value: RequiredFieldAction): String = when (value) {
            DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD -> "DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD"
            LOG -> "LOG"
            NONE -> "NONE"
            THROW -> "THROW"
            UNKNOWN__ -> "UNKNOWN__"
        }
    }
}

public typealias LocalProfile = Map<String, Any?>

public typealias SavedFilter = Map<String, Any?>

public data class CreatePostInput(
    public val body: String? = null,
    public val clientMutationId: String? = null,
    public val title: String,
) {
    public fun toVariablesMap(): Map<String, Any?> = buildMap {
        (body)?.let { put("body", it) }
        (clientMutationId)?.let { put("clientMutationId", it) }
        put("title", title)
    }
}

@Suppress("UNCHECKED_CAST")
public fun CreatePostInput_parse(raw: Map<String, Any?>): CreatePostInput = CreatePostInput(
    body = raw["body"] as? String,
    clientMutationId = raw["clientMutationId"] as? String,
    title = (raw["title"] as? String) ?: error("Relay field 'title' was null"),
)

public data class DeletePostInput(
    public val clientMutationId: String? = null,
    public val id: String,
) {
    public fun toVariablesMap(): Map<String, Any?> = buildMap {
        (clientMutationId)?.let { put("clientMutationId", it) }
        put("id", id)
    }
}

@Suppress("UNCHECKED_CAST")
public fun DeletePostInput_parse(raw: Map<String, Any?>): DeletePostInput = DeletePostInput(
    clientMutationId = raw["clientMutationId"] as? String,
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
)

public data class HardeningFilter(
    public val nested: PostFilter? = null,
    public val `object`: String? = null,
    public val status: PostStatus? = null,
    public val tags: List<String>,
    public val `when`: Int? = null,
) {
    public fun toVariablesMap(): Map<String, Any?> = buildMap {
        (nested?.toVariablesMap())?.let { put("nested", it) }
        (`object`)?.let { put("object", it) }
        (status?.takeUnless { it == PostStatus.UNKNOWN__ }?.let { PostStatus.wireNameOf(it) })?.let { put("status", it) }
        put("tags", tags.map { item0 -> item0 })
        (`when`)?.let { put("when", it) }
    }
}

@Suppress("UNCHECKED_CAST")
public fun HardeningFilter_parse(raw: Map<String, Any?>): HardeningFilter = HardeningFilter(
    nested = (raw["nested"] as? Map<String, Any?>)?.let { PostFilter_parse(it) },
    `object` = raw["object"] as? String,
    status = (raw["status"] as? String)?.let { PostStatus.safeValueOf(it) },
    tags = ((raw["tags"] as? List<*>)?.map { item0 -> (item0 as? String) ?: error("Relay field 'tags' was null") }) ?: error("Relay field 'tags' was null"),
    `when` = (raw["when"] as? Number)?.toInt(),
)

public data class PostFilter(
    public val limit: Int? = null,
    public val search: String? = null,
    public val status: PostStatus? = null,
) {
    public fun toVariablesMap(): Map<String, Any?> = buildMap {
        (limit)?.let { put("limit", it) }
        (search)?.let { put("search", it) }
        (status?.takeUnless { it == PostStatus.UNKNOWN__ }?.let { PostStatus.wireNameOf(it) })?.let { put("status", it) }
    }
}

@Suppress("UNCHECKED_CAST")
public fun PostFilter_parse(raw: Map<String, Any?>): PostFilter = PostFilter(
    limit = (raw["limit"] as? Number)?.toInt(),
    search = raw["search"] as? String,
    status = (raw["status"] as? String)?.let { PostStatus.safeValueOf(it) },
)

