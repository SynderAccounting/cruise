package com.synder.cruise.security.service

import org.springframework.http.HttpStatus

/**
 * Why a person may not make an organization now, with the reason's
 * [code] for the wizard and a sentence it shows as it is: `EMAIL_NOT_VERIFIED` and `DEMO_ACCOUNT` (403), `SIGNUP_NOT_OPEN` and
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
        const val DEMO_ACCOUNT = "DEMO_ACCOUNT"

        fun emailNotVerified() = OnboardingRefusal(HttpStatus.FORBIDDEN, EMAIL_NOT_VERIFIED, "Confirm your email first")

        /** A demo account, whose password is public, makes no organization ([com.synder.cruise.security.domain.DemoAccount]). */
        fun demoAccount() = OnboardingRefusal(HttpStatus.FORBIDDEN, DEMO_ACCOUNT, "A demo account makes no organization.")

        fun signUpNotOpen() = OnboardingRefusal(HttpStatus.CONFLICT, SIGNUP_NOT_OPEN, "Cruise isn't open for new organizations")

        /** The person created [limit] organizations that are not archived: the most one person may ([OrganizationsPerPerson]). */
        fun organizationLimit(limit: Int) = OnboardingRefusal(HttpStatus.CONFLICT, ORGANIZATION_LIMIT, OrganizationsPerPerson.refusal(limit))
    }
}
