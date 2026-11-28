package com.synder.cruise.delivery.engine

import java.security.MessageDigest

/** The Claude subscription a project's Claude runs sign in with, and where it was found. */
class ClaudeSubscription(
    val token: String,
    val source: Source,
    /** Whose monthly credit it draws, as the organization wrote it down; null when nobody did. */
    val owner: String?,
) {
    enum class Source {
        /** The project's own row: an override. */
        PROJECT,

        /** The organization's row. */
        ORG,
    }

    /** The first 16 hex digits of the token's SHA-256: tells two tokens apart without holding either. */
    val fingerprint: String get() = fingerprintOf(token)

    /** The token's last four characters — all a page or a log line ever shows of it. */
    val last4: String get() = token.takeLast(LAST_SHOWN)

    /** Never the token. */
    override fun toString(): String = "ClaudeSubscription(source=$source, owner=$owner, token=…$last4)"

    companion object {
        private const val FINGERPRINT_LENGTH = 16
        private const val LAST_SHOWN = 4

        /** [token]'s fingerprint: the first 16 hex digits of its SHA-256 — what a pause of it is recorded under. */
        fun fingerprintOf(token: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(token.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(FINGERPRINT_LENGTH)
    }
}
