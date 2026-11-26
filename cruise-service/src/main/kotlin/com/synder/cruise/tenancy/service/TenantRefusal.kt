package com.synder.cruise.tenancy.service

/** Why a request may not go where it asked: [code] for the client, [message] for the person. */
data class TenantRefusal(
    val code: String,
    val message: String,
) {
    companion object {
        const val NOT_A_MEMBER = "NOT_A_MEMBER"
        const val ORG_NOT_ACTIVE = "ORG_NOT_ACTIVE"
        const val NO_PROJECT_ACCESS = "NO_PROJECT_ACCESS"

        /** The named organization (`X-Cruise-Org`) is not one of the person's, or does not exist: the same answer. */
        const val NO_ORGANIZATION_ACCESS = "NO_ORGANIZATION_ACCESS"

        /** The key names a project in more than one of the person's organizations, so it names none of them. */
        const val AMBIGUOUS_PROJECT = "AMBIGUOUS_PROJECT"

        /** A person in no organization asking for a project, or for anything but their own account ([NOT_A_MEMBER]). */
        val NOT_IN_ANY_ORGANIZATION = TenantRefusal(NOT_A_MEMBER, "You are not a member of any organization")
    }
}
