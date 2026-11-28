package com.synder.cruise.security.service

import java.util.UUID

/**
 * What refuses a platform admin's action on an account, one rule for the People page's buttons and for
 * the actions themselves — those count [Standing] again under their locks. Each answers the refusal, or null when the action
 * may go ahead; the sentence is the page's as it is.
 */
internal object PersonGuards {
    /**
     * Who else is left: the platform's enabled ADMINs, and in each organization of the account's its enabled MANAGERs and
     * its members ([perOrganization], by the organization's id; empty for an account in none).
     */
    data class Standing(
        val enabledAdmins: Long,
        val perOrganization: Map<UUID, OrgStanding>,
    )

    /** One organization's enabled MANAGERs and members, the account counted among them. */
    data class OrgStanding(
        val enabledManagers: Long,
        val members: Long,
    )

    /**
     * Disable: never one's own account, nor the last enabled platform admin, nor the only enabled manager of any of its
     * organizations.
     */
    fun disable(
        account: AdminPeopleService.Account,
        self: Boolean,
        standing: Standing,
    ): AdminRefusal? =
        when {
            self -> AdminRefusal.conflict(AdminRefusal.SELF, "You can't disable your own account.")
            lastAdmin(account, standing) -> AdminRefusal.conflict(AdminRefusal.LAST_ADMIN, "The last platform admin can't be disabled.")
            else -> lastManagerOf(account, standing)?.let { lastManagerRefusal(account, it) }
        }

    /**
     * Make platform admin: an enabled account whose address is verified — Google's, or confirmed by the mailed link — and
     * not a demo account, whose password is public.
     */
    fun makeAdmin(account: AdminPeopleService.Account): AdminRefusal? =
        when {
            account.demo -> AdminRefusal.conflict(AdminRefusal.DEMO, "${account.email} is a demo account: take Demo account off it first.")
            !account.enabled -> AdminRefusal.conflict(AdminRefusal.DISABLED, "${account.email} is disabled: enable the account first.")
            !account.verified -> AdminRefusal.conflict(AdminRefusal.NOT_VERIFIED, "${account.email} hasn't verified its address yet.")
            else -> null
        }

    /** Make demo account: never a platform admin, whose own account the demo role would lock out of the admin panel. */
    fun makeDemo(account: AdminPeopleService.Account): AdminRefusal? =
        if (account.platformAdmin) {
            AdminRefusal.conflict(AdminRefusal.PLATFORM_ADMIN, "${account.email} is a platform admin: a demo account can't be one.")
        } else {
            null
        }

    /** Remove platform admin: never the last enabled one; one's own while another stays. */
    fun removeAdmin(
        account: AdminPeopleService.Account,
        standing: Standing,
    ): AdminRefusal? =
        if (lastAdmin(account, standing)) AdminRefusal.conflict(AdminRefusal.LAST_ADMIN, "The last platform admin can't be removed.") else null

    /** Delete account: as disable, and never one's own. */
    fun delete(
        account: AdminPeopleService.Account,
        self: Boolean,
        standing: Standing,
    ): AdminRefusal? =
        when {
            self -> AdminRefusal.conflict(AdminRefusal.SELF, "You can't delete your own account.")
            lastAdmin(account, standing) -> AdminRefusal.conflict(AdminRefusal.LAST_ADMIN, "The last platform admin can't be deleted.")
            else -> lastManagerOf(account, standing)?.let { lastManagerRefusal(account, it) }
        }

    /** The account is a platform ADMIN who counts — enabled — and no other enabled one is left. */
    private fun lastAdmin(
        account: AdminPeopleService.Account,
        standing: Standing,
    ) = account.platformAdmin && account.enabled && standing.enabledAdmins <= 1

    /**
     * The first organization of the account's — oldest membership first — whose only enabled MANAGER it is while others are
     * in it: suspend the organization instead. Null when there is none.
     */
    private fun lastManagerOf(
        account: AdminPeopleService.Account,
        standing: Standing,
    ): AdminPeopleService.AccountMembership? =
        account.memberships.firstOrNull { membership ->
            val counts = standing.perOrganization[membership.orgId]
            account.enabled && membership.manager && counts != null && counts.enabledManagers <= 1 && counts.members > 1
        }

    private fun lastManagerRefusal(
        account: AdminPeopleService.Account,
        organization: AdminPeopleService.AccountMembership,
    ) = AdminRefusal.conflict(
        AdminRefusal.LAST_MANAGER,
        "${account.email} is the only enabled manager of ${organization.name}, which has other members: make someone else its " +
            "manager first, or suspend the organization.",
    )
}
