package com.synder.cruise.security.service

import org.springframework.http.HttpStatus

/**
 * Why removing someone from the organization, leaving it, deleting an account, or changing someone's access on a project's
 * People page was refused, with the reason's [code] for the
 * pages and a sentence they show as it is. Answered in the coded refusal shape, `{message, code}`, by the members'
 * controllers.
 */
class MembershipRefusal(
    val status: HttpStatus,
    val code: String,
    override val message: String,
) : RuntimeException(message) {
    companion object {
        const val NOT_FOUND = "NOT_FOUND"
        const val SELF = "SELF"
        const val PLATFORM_ADMIN = "PLATFORM_ADMIN"
        const val LAST_MANAGER = "LAST_MANAGER"
        const val SHARED_ACCOUNT = "SHARED_ACCOUNT"
        const val PLATFORM_DISABLED = "PLATFORM_DISABLED"
        const val ORG_MANAGER = "ORG_MANAGER"
        const val LEAD_ACCESS = "LEAD_ACCESS"
        const val LEAD_ROLES = "LEAD_ROLES"

        /**
         * The account [name] signs in with belongs to another organization too, and its name is the account's in every
         * one of them: only its owner renames it, in their profile. Names no organization.
         */
        fun sharedAccount(name: String) =
            MembershipRefusal(HttpStatus.CONFLICT, SHARED_ACCOUNT, "Only $name can change their name now — in their profile")

        /**
         * The account [name] signs in with belongs to another organization too, where disabling it would lock them out as
         * well: only a platform admin disables it. Removing them from this organization is the manager's way. Names
         * no organization.
         */
        fun sharedAccountDisable(name: String) =
            MembershipRefusal(
                HttpStatus.CONFLICT,
                SHARED_ACCOUNT,
                "Only a platform admin can disable $name's account — remove them from the organization instead",
            )

        /**
         * The account [name] signs in with belongs to another organization too, and enabling it would let them in there as
         * well — a platform admin may have disabled it: only a platform admin enables it. Names no organization.
         */
        fun sharedAccountEnable(name: String) =
            MembershipRefusal(HttpStatus.CONFLICT, SHARED_ACCOUNT, "Only a platform admin can enable $name's account")

        /** A platform admin disabled [name]'s account: a manager may not undo that. */
        fun platformDisabled(name: String) =
            MembershipRefusal(
                HttpStatus.CONFLICT,
                PLATFORM_DISABLED,
                "A platform admin disabled $name's account — only a platform admin can enable it again",
            )

        /** [id] names no member of the caller's organization. */
        fun notFound(id: Any) = MembershipRefusal(HttpStatus.NOT_FOUND, NOT_FOUND, "User not found: $id")

        fun self() = MembershipRefusal(HttpStatus.CONFLICT, SELF, "You can't remove yourself — use Leave organization")

        /** A project's People page changes no one's own access: another manager of the project or the organization does. */
        fun projectSelf() =
            MembershipRefusal(
                HttpStatus.CONFLICT,
                SELF,
                "You can't change your own access — another Project Manager or an organization manager can",
            )

        /** A project's People page changes no one's own LEAD or PROJECT_MANAGER: only their DEVELOPER, QA and PRODUCT_OWNER. */
        fun projectSelfRoles() =
            MembershipRefusal(
                HttpStatus.CONFLICT,
                SELF,
                "You can't change your own Lead or Project Manager role — another Project Manager or an organization manager can",
            )

        /** A Lead switches people's DEVELOPER, QA and PRODUCT_OWNER in [project]; who has access to it is a manager's call. */
        fun leadAccess(project: String) =
            MembershipRefusal(
                HttpStatus.FORBIDDEN,
                LEAD_ACCESS,
                "A Lead can't give or take away access to $project — a Project Manager or an organization manager can",
            )

        /** A Lead switches DEVELOPER, QA and PRODUCT_OWNER only; LEAD and PROJECT_MANAGER are a manager's to give and take away. */
        fun leadRoles() =
            MembershipRefusal(
                HttpStatus.FORBIDDEN,
                LEAD_ROLES,
                "A Lead switches only Developer, QA and Product Owner — " +
                    "Lead and Project Manager are given by a Project Manager or an organization manager",
            )

        /** [name] manages the organization: they reach every project, and their access is the Members page's to change. */
        fun orgManager(name: String) = MembershipRefusal(HttpStatus.CONFLICT, ORG_MANAGER, "$name manages the organization and reaches every project")

        /** A platform ADMIN's membership or account is the platform's: [action] is a platform admin's alone. */
        fun platformAdmin(action: String) = MembershipRefusal(HttpStatus.FORBIDDEN, PLATFORM_ADMIN, "Only a platform admin may $action")

        fun lastManager(
            email: String,
            leaving: Boolean,
        ) = MembershipRefusal(
            HttpStatus.CONFLICT,
            LAST_MANAGER,
            if (leaving) {
                "You are the organization's only enabled manager — make someone else a manager first"
            } else {
                "$email is the organization's only enabled manager — make someone else a manager first"
            },
        )
    }
}
