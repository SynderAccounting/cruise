package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.DemoAccount
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.dto.AdminAccountDeleted
import com.synder.cruise.security.dto.AdminOrganizationChoice
import com.synder.cruise.security.dto.AdminPeoplePage
import com.synder.cruise.security.dto.AdminPerson
import com.synder.cruise.security.dto.AdminPersonActions
import com.synder.cruise.security.dto.AdminPersonOrganization
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

/**
 * The platform admin panel's People page: every account on the platform, server-paged and filtered,
 * each with what the caller may do to it ([PersonGuards]); and the actions — enable or disable, make or remove a platform
 * admin, delete the account. It reads and writes tables no tenant filters — accounts, their roles, their memberships and
 * organizations, invitations — and lets an organization go by native statements naming it: a platform admin's request runs
 * as nobody. Each action is one transaction that locks the rows its guards count before it counts them ([lock]); the audit
 * row is [AdminPeopleWrites]'s, with the account's oldest organization as its target.
 *
 * An account may belong to several organizations: it is one row of the page, with every organization of its, and its guards
 * count in each of them.
 */
@Service
class AdminPeopleService(
    private val users: UserRepository,
    private val members: OrgMemberRepository,
    private val organizations: OrganizationRepository,
    private val invitations: OrgInvitationRepository,
    private val roles: RoleRepository,
    private val membershipRemovalService: MembershipRemovalService,
    private val events: ApplicationEventPublisher,
) {
    /**
     * One page of accounts: [query] a part of the address or the name (any case); [organization] an organization's id, or
     * `none` for the people in none; [admins] only platform admins; [disabled] only disabled accounts. [size] is 1 to
     * [MAX_PAGE_SIZE]. Platform admins first, then by address.
     */
    @Transactional(readOnly = true)
    fun list(
        query: String?,
        organization: String?,
        admins: Boolean,
        disabled: Boolean,
        page: Int,
        size: Int,
    ): AdminPeoplePage {
        val noOrganization = organization?.trim()?.equals(NO_ORGANIZATION, ignoreCase = true) == true
        val orgId =
            organization?.trim()?.takeIf { it.isNotEmpty() && !noOrganization }?.let { given ->
                runCatching { UUID.fromString(given) }
                    .getOrElse { throw IllegalArgumentException("\"${given.take(100)}\" is not an organization: an id, or none") }
            }
        val number = page.coerceAtLeast(0)
        val length = size.coerceIn(1, MAX_PAGE_SIZE)
        val rows = users.findPeople(patternOf(query), orgId, noOrganization, admins, disabled, PageRequest.of(number, length))
        return AdminPeoplePage(
            items = viewsOf(accountsOf(rows.content)),
            total = rows.totalElements,
            page = number,
            size = length,
            organizations =
                organizations
                    .findAll()
                    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                    .map { AdminOrganizationChoice(id = it.id.toString(), name = it.name) },
        )
    }

    /**
     * Enables or disables account [id]: a disable ends its tokens — its credentials change with it — and closes its
     * live connections once it commits ([MemberAccessLost]); its tasks and agents stay. Refused (409) for one's own account,
     * the last enabled platform admin, and the only enabled manager of any of its organizations that has other members.
     * Unchanged when it already is as asked.
     */
    @Transactional
    fun setEnabled(
        id: UUID,
        enabled: Boolean,
    ): AdminPerson {
        val locked = lock(id)
        val account = locked.account
        if (account.enabled != enabled) {
            if (!enabled) PersonGuards.disable(account, Caller.isSelf(account.email), standingOf(account))?.let { throw it }
            if (enabled) users.enable(id, Instant.now()) else users.disable(id, Instant.now(), byPlatform = true)
            if (!enabled) events.publishEvent(MemberAccessLost(account.email))
            logger.info { "${if (enabled) "Enabled" else "Disabled"} the account of ${account.email} by ${Caller.email()}" }
        } else if (!enabled) {
            // Disabled by a manager already: the platform's disable is recorded all the same, so the manager cannot undo it.
            users.markDisabledByPlatform(id, Instant.now())
        }
        val whose = "the account of ${account.email}${locked.organizationText}"
        AuditNote.set(
            when {
                account.enabled == enabled -> "${whose.replaceFirstChar(Char::uppercase)} was already ${if (enabled) "enabled" else "disabled"}"
                enabled -> "Enabled $whose"
                else -> "Disabled $whose"
            },
        )
        return viewOf(id)
    }

    /**
     * Makes account [id] a platform ADMIN — [confirm] being its email — or takes the role away. Granted only
     * to an enabled account whose address is verified; removed from anyone but the last enabled platform admin — from one's
     * own account too, while another stays: the next request runs without it. Unchanged when it already is as asked.
     */
    @Transactional
    fun setPlatformAdmin(
        id: UUID,
        admin: Boolean,
        confirm: String?,
    ): AdminPerson {
        val locked = lock(id)
        val account = locked.account
        if (account.platformAdmin != admin) {
            val user = users.findById(id).orElseThrow { NotFoundException("User not found: $id") }
            if (admin) {
                PersonGuards.makeAdmin(account)?.let { throw it }
                requireConfirmed(confirm, account.email)
                user.roles.add(roles.findByName(Roles.ADMIN) ?: error("Role '${Roles.ADMIN}' is not defined in this portal"))
            } else {
                PersonGuards.removeAdmin(account, standingOf(account))?.let { throw it }
                user.roles.removeIf { it.name == Roles.ADMIN }
            }
            users.saveAndFlush(user)
            logger.info { "${if (admin) "Granted" else "Revoked"} platform admin of ${account.email} by ${Caller.email()}" }
        }
        AuditNote.set(
            when {
                account.platformAdmin == admin -> "${account.email} ${if (admin) "is already" else "is not"} a platform admin"
                admin -> "Made ${account.email} a platform admin"
                else -> "Removed platform admin from ${account.email}"
            },
        )
        return viewOf(id)
    }

    /**
     * Makes account [id] a demo account ([Roles.DEMO]) — never a platform admin's — or takes the role away. A demo account
     * keeps its organizations and project roles; from its next request on it changes none of what [DemoAccount] locks.
     * Unchanged when it already is as asked.
     */
    @Transactional
    fun setDemo(
        id: UUID,
        demo: Boolean,
    ): AdminPerson {
        val locked = lock(id)
        val account = locked.account
        if (account.demo != demo) {
            val user = users.findById(id).orElseThrow { NotFoundException("User not found: $id") }
            if (demo) {
                PersonGuards.makeDemo(account)?.let { throw it }
                user.roles.add(roles.findByName(Roles.DEMO) ?: error("Role '${Roles.DEMO}' is not defined in this portal"))
            } else {
                user.roles.removeIf { it.name == Roles.DEMO }
            }
            users.saveAndFlush(user)
            logger.info { "${if (demo) "Made" else "Unmade"} ${account.email} a demo account by ${Caller.email()}" }
        }
        AuditNote.set(
            when {
                account.demo == demo -> "${account.email} ${if (demo) "is already" else "is not"} a demo account"
                demo -> "Made ${account.email} a demo account"
                else -> "${account.email} is no longer a demo account"
            },
        )
        return viewOf(id)
    }

    /**
     * Deletes account [id] for good — [confirm] being its email — moved here from the Members page. In
     * each of its organizations, what it held is let go as when a person is removed ([MembershipRemovalService.letGo]): its open
     * tasks stop naming them, their agents there are disabled, its open invitation to them is revoked; an organization they
     * were the only member of is closed with its projects archived, as Leave closes one — never one that does not close with
     * its last member ([Organization.closesWithLastMember]). Then the account goes, and its memberships, roles and access
     * with it (the database cascades), its live connections closed once it commits. Refused (409) for one's own account, the
     * last enabled platform admin, and the only enabled manager of any of its organizations that has other members —
     * suspend that organization instead.
     */
    @Transactional
    fun deleteAccount(
        id: UUID,
        confirm: String?,
    ): AdminAccountDeleted {
        val locked = lock(id)
        val account = locked.account
        PersonGuards.delete(account, Caller.isSelf(account.email), standingOf(account))?.let { throw it }
        requireConfirmed(confirm, account.email)
        val user = users.findById(id).orElseThrow { NotFoundException("User not found: $id") }
        val by = Caller.email()?.let(users::findByEmail)?.id
        val outcomes =
            locked.organizations.map { organization ->
                val orgId = organization.id!!
                val released = membershipRemovalService.letGo(user, orgId, by)
                val closing = closesWith(organization.closesWithLastMember, members.countByOrgId(orgId))
                val archived = if (closing) membershipRemovalService.close(organization, by, MembershipRemovalService.CLOSED_ACCOUNT_DELETED) else 0
                organization.name to released.copy(organizationClosed = closing, projectsArchived = archived)
            }
        users.delete(user)
        users.flush()
        events.publishEvent(MemberAccessLost(account.email))
        val consequences =
            when (outcomes.size) {
                0 -> "they were in no organization"
                1 -> outcomes.single().second.consequences()
                else -> outcomes.joinToString(". ") { (name, removed) -> "In $name: ${removed.consequences()}" }
            }
        val closed = outcomes.any { it.second.organizationClosed }
        AuditNote.set("Deleted the account of ${account.email}${locked.organizationText}; $consequences")
        logger.info { "Deleted the account of ${account.email}${locked.organizationText} by ${Caller.email()}: $consequences" }
        return AdminAccountDeleted(deleted = true, organizationClosed = closed, consequences = consequences)
    }

    /**
     * Account [id]'s rows locked for a change, in one order every change here takes them — the ADMIN role's first (the
     * last-admin guard's: every action here waits for the one before, so none waits for a row another holds while holding
     * one it needs), then each of its organizations' (the manager guard's, as the Members page takes them) in the order of
     * their ids as the database orders them (their text), then the account's — and the account read after them, with its
     * oldest organization as the audit's target. Its organizations read again under the locks must be the ones locked, or the
     * change is refused (409) to be tried again. The Members page takes the role's row first too when it disables a
     * platform admin, the organizations' rows in the same order, and the account's last ([MemberService.update]). Not found
     * (404) when there is no such account.
     */
    private fun lock(id: UUID): Locked {
        roles.lockByName(Roles.ADMIN)
        val before = members.findAllByUserIdOrderByCreatedAtAscIdAsc(id).map { it.orgId }.distinct()
        before.firstOrNull()?.let { AuditNote.target(AuditNote.ORGANIZATION, it) }
        val locked =
            before
                .sortedBy { it.toString() }
                .mapNotNull { organizations.findByIdForUpdate(it) }
                .associateBy { it.id!! }
        users.lockById(id) ?: throw NotFoundException("User not found: $id")
        val after = members.findAllByUserIdOrderByCreatedAtAscIdAsc(id).map { it.orgId }.distinct()
        check(after.toSet() == before.toSet()) { "The account's organization changed meanwhile: try again" }
        val account = accountOf(id) ?: throw NotFoundException("User not found: $id")
        return Locked(account, before.mapNotNull { locked[it] })
    }

    /** Who else is left for [account]'s guards, counted under the locks: in each of its organizations. */
    private fun standingOf(account: Account): PersonGuards.Standing =
        PersonGuards.Standing(
            enabledAdmins = users.countEnabledByRoleName(Roles.ADMIN),
            perOrganization =
                account.memberships.associate {
                    it.orgId to
                        PersonGuards.OrgStanding(
                            enabledManagers = members.countEnabledByOrgIdAndRoleName(it.orgId, Roles.MANAGER),
                            members = members.countByOrgId(it.orgId),
                        )
                },
        )

    /**
     * Whether deleting an account of an organization that has [members] members closes it: its only member's, where the
     * organization closes with its last member ([closesWithLastMember], [Organization.closesWithLastMember]).
     */
    private fun closesWith(
        closesWithLastMember: Boolean,
        members: Long,
    ) = closesWithLastMember && members == 1L

    private fun requireConfirmed(
        confirm: String?,
        email: String,
    ) {
        if (confirm?.trim()?.equals(email, ignoreCase = true) != true) throw AdminRefusal.confirmationMismatch("the account's email, $email")
    }

    /** Account [id] as the page shows it, as it is now in the database. */
    private fun viewOf(id: UUID): AdminPerson = viewsOf(listOf(accountOf(id) ?: throw NotFoundException("User not found: $id"))).single()

    /** Account [id] with its organizations, as it is now in the database; null when there is none. */
    private fun accountOf(id: UUID): Account? = users.findPerson(id)?.let { accountsOf(listOf(it)).single() }

    /** [rows] with their organizations, read in one statement however many accounts. */
    private fun accountsOf(rows: List<UserRepository.PersonRow>): List<Account> {
        if (rows.isEmpty()) return emptyList()
        val held = members.findOrganizationsOfUsers(rows.map { it.id }).groupBy { it.userId }
        return rows.map { row -> Account.of(row, held[row.id].orEmpty()) }
    }

    /** An account locked for a change, and the locked rows of its organizations, oldest membership first. */
    private class Locked(
        val account: Account,
        val organizations: List<Organization>,
    ) {
        /** " of {organization}, {organization}" for the audit note, or nothing. */
        val organizationText: String get() = if (organizations.isEmpty()) "" else " of ${organizations.joinToString(", ") { it.name }}"
    }

    /**
     * [accounts] as the page shows them: what the caller may do to each, counted once for the page — the enabled platform
     * admins, and each organization's members and enabled managers — and whose address an invitation is open to.
     */
    internal fun viewsOf(accounts: List<Account>): List<AdminPerson> {
        if (accounts.isEmpty()) return emptyList()
        val enabledAdmins = users.countEnabledByRoleName(Roles.ADMIN)
        val orgs = accounts.flatMap { account -> account.memberships.map { it.orgId } }.distinct()
        val membersOf = orgs.associateWith { members.countByOrgId(it) }
        val managersOf = orgs.associateWith { members.countEnabledByOrgIdAndRoleName(it, Roles.MANAGER) }
        val loners = accounts.filter { it.memberships.isEmpty() }.map { AccountCreation.normalized(it.email) }
        val invited = if (loners.isEmpty()) emptySet() else invitations.findOpenEmails(loners, Instant.now()).toSet()
        return accounts.map { account ->
            val standing =
                PersonGuards.Standing(
                    enabledAdmins = enabledAdmins,
                    perOrganization =
                        account.memberships.associate {
                            it.orgId to PersonGuards.OrgStanding(managersOf[it.orgId] ?: 0, membersOf[it.orgId] ?: 0)
                        },
                )
            viewOf(account, standing, invited = account.memberships.isEmpty() && AccountCreation.normalized(account.email) in invited)
        }
    }

    private fun viewOf(
        account: Account,
        standing: PersonGuards.Standing,
        invited: Boolean,
    ): AdminPerson {
        val self = Caller.isSelf(account.email)
        val disable = PersonGuards.disable(account, self, standing)
        val makeAdmin = PersonGuards.makeAdmin(account)
        val removeAdmin = PersonGuards.removeAdmin(account, standing)
        val makeDemo = PersonGuards.makeDemo(account)
        val delete = PersonGuards.delete(account, self, standing)
        val organizations =
            account.memberships.map {
                AdminPersonOrganization(id = it.orgId.toString(), name = it.name, status = it.status, manager = it.manager)
            }
        val closing =
            account.memberships
                .filter { closesWith(it.closesWithLastMember, standing.perOrganization[it.orgId]?.members ?: 0) }
                .map { it.name }
        return AdminPerson(
            id = account.id.toString(),
            email = account.email,
            name = listOfNotNull(account.firstName, account.lastName).filter { it.isNotBlank() }.joinToString(" ").ifEmpty { null },
            provider = account.provider.name,
            verified = account.verified,
            enabled = account.enabled,
            platformAdmin = account.platformAdmin,
            demo = account.demo,
            self = self,
            organization = organizations.firstOrNull(),
            organizations = organizations,
            invitationPending = invited,
            soleMemberOf = closing.firstOrNull(),
            soleMemberOfAll = closing,
            createdAt = account.createdAt,
            lastSeenAt = account.lastSeenAt,
            can =
                AdminPersonActions(
                    disable = account.enabled && disable == null,
                    enable = !account.enabled,
                    makeAdmin = !account.platformAdmin && makeAdmin == null,
                    removeAdmin = account.platformAdmin && removeAdmin == null,
                    makeDemo = !account.demo && makeDemo == null,
                    removeDemo = account.demo,
                    delete = delete == null,
                ),
            blocked =
                listOfNotNull(
                    disable?.takeIf { account.enabled }?.let { "disable" to it.message },
                    makeAdmin?.takeIf { !account.platformAdmin }?.let { "makeAdmin" to it.message },
                    removeAdmin?.takeIf { account.platformAdmin }?.let { "removeAdmin" to it.message },
                    makeDemo?.takeIf { !account.demo }?.let { "makeDemo" to it.message },
                    delete?.let { "delete" to it.message },
                ).toMap(),
        )
    }

    /** [query] as the list's `LIKE` pattern: lower case, its own `%`, `_` and `!` matched as they are; null for none. */
    private fun patternOf(query: String?): String? {
        val text = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
    }

    /** One organization of an account's, as the People page needs it: its status, and whether the account manages it. */
    internal data class AccountMembership(
        val orgId: UUID,
        val name: String,
        val status: String,
        /** Its `closes_with_last_member` ([Organization.closesWithLastMember]). */
        val closesWithLastMember: Boolean,
        val manager: Boolean,
    )

    /** An account as the People page needs it, whether read by the list's statements or one by one: oldest membership first. */
    internal data class Account(
        val id: UUID,
        val email: String,
        val firstName: String?,
        val lastName: String?,
        val provider: AuthProvider,
        val emailVerifiedAt: Instant?,
        val enabled: Boolean,
        val createdAt: Instant?,
        val lastSeenAt: Instant?,
        val platformAdmin: Boolean,
        val demo: Boolean,
        val memberships: List<AccountMembership>,
    ) {
        /** Google's address, or one confirmed by the link the portal mailed. */
        val verified: Boolean get() = provider == AuthProvider.GOOGLE || emailVerifiedAt != null

        companion object {
            fun of(
                row: UserRepository.PersonRow,
                memberships: List<OrgMemberRepository.MembershipRow>,
            ) = Account(
                id = row.id,
                email = row.email,
                firstName = row.firstName,
                lastName = row.lastName,
                provider = row.authProvider,
                emailVerifiedAt = row.emailVerifiedAt,
                enabled = row.enabled,
                createdAt = row.createdAt,
                lastSeenAt = row.lastSeenAt,
                platformAdmin = row.platformAdmin,
                demo = row.demo,
                memberships =
                    memberships.map {
                        AccountMembership(
                            orgId = it.orgId,
                            name = it.orgName,
                            status = it.orgStatus.name,
                            closesWithLastMember = it.orgClosesWithLastMember,
                            manager = it.roleName == Roles.MANAGER,
                        )
                    },
            )
        }
    }

    companion object {
        /** The most accounts one page answers. */
        const val MAX_PAGE_SIZE = 200

        /** The Organization filter's choice for the people in none. */
        const val NO_ORGANIZATION = "none"
    }
}
