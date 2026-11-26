package com.synder.cruise.security.dto

import java.time.Instant

/** One person of the organization, as the Members page shows them. */
data class MemberResponse(
    val userId: String,
    val email: String,
    val firstName: String?,
    val lastName: String?,
    /** How the account came to be: GOOGLE by a Google sign-in, LOCAL added by a manager. */
    val authProvider: String,
    /** How the person can sign in now: PASSWORD, GOOGLE, GITHUB, ATLASSIAN — in that order. */
    val signInMethods: List<String> = emptyList(),
    val enabled: Boolean,
    /** Disabled by a platform admin: only a platform admin enables the account again, not a manager. */
    val disabledByPlatform: Boolean = false,
    val orgRole: OrgRole,
    /** When they joined the organization. */
    val joinedAt: Instant?,
    /** Their access to the live projects, with the roles held in each; a MANAGER reaches every project whatever is listed. */
    val projects: List<MemberProjectAccess>,
    /**
     * The live projects of the organization they saved a GitHub token of their own for, listed or not in [projects]: a
     * manager reaches every project without an access row, and a role given there now finds the token they already saved.
     */
    val githubTokenProjectIds: List<String> = emptyList(),
    /** Whether the caller may disable this account: never their own, and a platform admin's only when they are one too. */
    val canDisable: Boolean,
    /**
     * Whether the caller may remove this person from the organization: never themselves (they leave instead), and a
     * platform admin only when they are one too.
     */
    val canRemove: Boolean = false,
)
