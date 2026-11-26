package com.synder.cruise.security.service

import org.springframework.http.HttpStatus

/**
 * Why a person may not make an organization now, with the reason's
 * [code] for the wizard and a sentence it shows as it is: `EMAIL_NOT_VERIFIED` (403), `SIGNUP_NOT_OPEN` and
 * `ORGANIZATION_LIMIT` (409). Answered in the coded refusal shape, `{message, code}`.
 */
class OnboardingRefusal(
    val status: HttpStatus,
    val code: String,
    override val message: String,
) : RuntimeException(message) {
    companion object {
        const val EMAIL_NOT_VERIFIED = "EMAIL_NOT_VERIFIED"
        const val SIGNUP_NOT_OPEN = "SIGNUP_NOT_OPEN"
        const val ORGANIZATION_LIMIT = "ORGANIZATION_LIMIT"

        fun emailNotVerified() = OnboardingRefusal(HttpStatus.FORBIDDEN, EMAIL_NOT_VERIFIED, "Confirm your email first")

        fun signUpNotOpen() = OnboardingRefusal(HttpStatus.CONFLICT, SIGNUP_NOT_OPEN, "Cruise isn't open for new organizations")

        /** The person created [limit] organizations that are not archived: the most one person may ([OrganizationsPerPerson]). */
        fun organizationLimit(limit: Int) = OnboardingRefusal(HttpStatus.CONFLICT, ORGANIZATION_LIMIT, OrganizationsPerPerson.refusal(limit))
    }
}
