/**
 * @generated SignedSource<<660d43e3ad927fc955a7e987413913da>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.persisted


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

