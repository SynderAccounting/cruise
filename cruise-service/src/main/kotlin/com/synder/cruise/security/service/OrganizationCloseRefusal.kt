package com.synder.cruise.security.service

import org.springframework.http.HttpStatus

/**
 * Why closing the organization was refused ([OrganizationCloseService]): a status, the reason's [code] for the page, and a
 * sentence it shows as it is. Answered in the coded refusal shape, `{message, code}`, by its controller.
 */
class OrganizationCloseRefusal(
    val status: HttpStatus,
    val code: String,
    override val message: String,
) : RuntimeException(message) {
    companion object {
        const val CONFIRMATION_MISMATCH = "CONFIRMATION_MISMATCH"
        const val KEPT_OPEN = "KEPT_OPEN"

        /** The typed confirmation is not exactly the organization's [name]. */
        fun confirmationMismatch(name: String) =
            OrganizationCloseRefusal(HttpStatus.BAD_REQUEST, CONFIRMATION_MISMATCH, "The confirmation does not match: type $name exactly")

        /** The platform keeps organization [name] open ([com.synder.cruise.tenancy.domain.Organization.closesWithLastMember] off). */
        fun keptOpen(name: String) =
            OrganizationCloseRefusal(
                HttpStatus.CONFLICT,
                KEPT_OPEN,
                "The platform keeps $name open: only the Cruise admins can close it",
            )
    }
}
