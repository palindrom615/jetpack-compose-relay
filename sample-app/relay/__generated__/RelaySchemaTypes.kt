/**
 * @generated SignedSource<<97d74a6a886365439d74c78bb23733c3>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.sample.generated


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

