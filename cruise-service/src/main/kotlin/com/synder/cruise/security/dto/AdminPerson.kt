package com.synder.cruise.security.dto

import java.time.Instant

/**
 * One account as the platform admin panel's People page shows it: metadata only — no task, no setting, no
 * token. What the caller may do to it is said here ([can]), and why an action that would apply is refused ([blocked], by
 * action: `disable`, `makeAdmin`, `removeAdmin`, `makeDemo`, `delete`), so the page hides or disables the buttons the server would refuse.
 */
data class AdminPerson(
    val id: String,
    val email: String,
    /** First and last name; null when the account has neither. */
    val name: String?,
    /** LOCAL or GOOGLE. */
    val provider: String,
    /** Google's, or an address confirmed by the link the portal mailed. */
    val verified: Boolean,
    val enabled: Boolean,
    val platformAdmin: Boolean,
    /** A shared demo account ([com.synder.cruise.security.domain.Roles.DEMO]): it sees, and changes nothing of its own or the settings. */
    val demo: Boolean,
    /** The caller's own account. */
    val self: Boolean,
    /** The account's oldest organization ([organizations]' first); null for an account in none. */
    val organization: AdminPersonOrganization?,
    /** Every organization the account belongs to, oldest membership first; empty for an account in none. */
    val organizations: List<AdminPersonOrganization>,
    /** In no organization, and an invitation to the address is open. */
    val invitationPending: Boolean,
    /**
     * The name of the first of [soleMemberOfAll] — an organization this account is the only member of, so deleting the
     * account closes it; null when there is none. The delete dialog warns with it.
     */
    val soleMemberOf: String?,
    /**
     * The names of every organization deleting the account would close: those it is the only member of — never one that
     * does not close with its last member — oldest membership first.
     */
    val soleMemberOfAll: List<String>,
    val createdAt: Instant?,
    /** When its tokens were last issued; null before its first stamp. */
    val lastSeenAt: Instant?,
    val can: AdminPersonActions,
    val blocked: Map<String, String>,
)
