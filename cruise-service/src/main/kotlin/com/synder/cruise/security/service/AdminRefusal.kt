package com.synder.cruise.security.service

import org.springframework.http.HttpStatus

/**
 * Why the platform admin panel refused an action: a status, the reason's [code] for the pages, and a
 * sentence they show as it is. Answered in the coded refusal shape, `{message, code}`
 * ([com.synder.cruise.shared.controller.ErrorHandlingControllerAdvice]).
 */
class AdminRefusal(
    val status: HttpStatus,
    val code: String,
    override val message: String,
) : RuntimeException(message) {
    companion object {
        const val CONFIRMATION_MISMATCH = "CONFIRMATION_MISMATCH"
        const val NOT_ARCHIVED = "NOT_ARCHIVED"

        /** The organization is active: its manager closes it, or a platform admin suspends it, before it is deleted. */
        const val NOT_CLOSED = "NOT_CLOSED"
        const val SESSIONS_RUNNING = "SESSIONS_RUNNING"
        const val SELF = "SELF"
        const val LAST_ADMIN = "LAST_ADMIN"
        const val LAST_MANAGER = "LAST_MANAGER"
        const val DISABLED = "DISABLED"
        const val NOT_VERIFIED = "NOT_VERIFIED"

        /** The account is a demo account ([com.synder.cruise.security.domain.Roles.DEMO]): it is never made a platform admin. */
        const val DEMO = "DEMO"

        /** The account is a platform admin: it is never made a demo account. */
        const val PLATFORM_ADMIN = "PLATFORM_ADMIN"

        /** The typed confirmation is not [what] it had to be — the project's key, the organization's slug, the account's email. */
        fun confirmationMismatch(what: String) =
            AdminRefusal(HttpStatus.BAD_REQUEST, CONFIRMATION_MISMATCH, "The confirmation does not match: type $what exactly")

        fun conflict(
            code: String,
            message: String,
        ) = AdminRefusal(HttpStatus.CONFLICT, code, message)
    }
}
