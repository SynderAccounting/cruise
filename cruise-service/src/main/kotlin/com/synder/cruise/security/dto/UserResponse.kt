package com.synder.cruise.security.dto

data class UserResponse(
    val id: String,
    val email: String,
    val firstName: String?,
    val lastName: String?,
    /** The roles of the request that asked: platform roles, MANAGER, and the roles held in its project. */
    val roles: List<String>,
    val authProvider: String,
    /**
     * The organization the request ran in, of the person's: the one its tenant is in, else — a request run as nobody, its
     * organization not active — the one of the project they opened last, else their oldest. Null when they belong to none.
     */
    val organization: OrganizationSummary? = null,
    /** The projects they can open in [organization], with their roles in each. */
    val projects: List<ProjectSummary> = emptyList(),
    /** Every organization the person belongs to, oldest membership first, each with its projects; empty for none. */
    val organizations: List<MembershipSummary> = emptyList(),
    /**
     * The project the request ran in: the one it named, else the one a request naming none runs in — the only one they
     * reach, else the one they opened last while they still reach it, else the oldest. Null when they reach none.
     */
    val currentProjectId: String? = null,
    /** The project they opened last, as remembered — it may be out of their reach by now; null when none is remembered. */
    val lastProjectId: String? = null,
    /** Whether the account's address is confirmed — by Google, or by the link the portal mailed. */
    val emailVerified: Boolean = false,
    /**
     * For a person in no organization, what they are waiting for ([Onboarding]); null for every member, confirmed or not —
     * people made by "Add person" are never sent to confirm their address.
     */
    val onboarding: Onboarding? = null,
    /**
     * The open invitations to a confirmed person's address, oldest first — a member's too, but for those of
     * an organization they belong to already. Empty for an address not confirmed yet.
     */
    val invitations: List<InvitationSummary> = emptyList(),
    /**
     * Whether they may create an organization now: a confirmed address; while they belong to no organization, sign-up
     * mode OPEN — a member creates one in any mode; and fewer organizations created, archived ones not counted, than
     * `platform.organizations-per-person`.
     */
    val canCreateOrganization: Boolean = false,
)
