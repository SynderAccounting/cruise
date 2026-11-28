package com.synder.cruise.security.service

/**
 * What a new password must be: 12 to 64 characters, and at most 72 bytes in UTF-8 — bcrypt reads no
 * further, so a longer one would be cut without a word. Passwords set under older rules are not checked again.
 */
object PasswordRules {
    const val MIN_CHARACTERS = 12
    const val MAX_CHARACTERS = 64
    const val MAX_BYTES = 72

    /** Why [password] cannot be a new password, as the form says it; null when it can. */
    fun problemWith(password: String): String? =
        when {
            password.length < MIN_CHARACTERS -> "A password has at least $MIN_CHARACTERS characters"
            password.length > MAX_CHARACTERS -> "A password has at most $MAX_CHARACTERS characters"
            password.toByteArray(Charsets.UTF_8).size > MAX_BYTES -> "A password has at most $MAX_BYTES bytes: use fewer accented letters or symbols"
            else -> null
        }

    /** Refuses (400) a [password] that cannot be a new one. */
    fun requireValid(password: String) {
        problemWith(password)?.let { throw IllegalArgumentException(it) }
    }
}
