package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.email.EmailDelivery
import com.synder.cruise.email.EmailMessages
import com.synder.cruise.email.EmailSettings
import com.synder.cruise.security.AllowedEmailDomains
import com.synder.cruise.security.Caller
import com.synder.cruise.security.InvitationLimits
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.CreateInvitationRequest
import com.synder.cruise.security.dto.InvitationListItem
import com.synder.cruise.security.dto.InvitationProjectView
import com.synder.cruise.security.dto.InvitationSent
import com.synder.cruise.security.dto.InvitationsResponse
import com.synder.cruise.security.dto.InvitedBy
import com.synder.cruise.security.dto.OrgRole
import com.synder.cruise.security.dto.ProjectGrant
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.InvitationStatus
import com.synder.cruise.tenancy.domain.OrgInvitation
import com.synder.cruise.tenancy.domain.OrgInvitationProject
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgInvitationProjectRepository
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * A manager's invitations: the Invitations tab, a new invitation, a resend or a new link, and a revoke, over the caller's
 * organization only, as the request's tenant names it, never the client.
 *
 * A new invitation is checked before anything is written: the address (trimmed, lower case, allowed by
 * `ALLOWED_EMAIL_DOMAINS`), the grants ([requireValidGrants]), then, under the organization's row lock so two invitations of
 * one address take turns, membership, an open invitation of the address (one past its expiry is marked EXPIRED and the new
 * one goes ahead), the open cap and the send limits ([InvitationLimits]). `uq_org_invitations_open` is the last word on two
 * at once. Whether the address has an account or belongs to another organization changes nothing in the answer.
 *
 * The link's token is 32 random bytes kept only as a hash; a resend or a new link replaces it (the old link stops working)
 * and gives 7 more days. The email leaves once the transaction commits ([EmailDelivery]).
 */
@Service
class InvitationService(
    private val invitations: OrgInvitationRepository,
    private val invitationProjects: OrgInvitationProjectRepository,
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
    private val members: OrgMemberRepository,
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val allowedEmailDomains: AllowedEmailDomains,
    private val limits: InvitationLimits,
    private val delivery: EmailDelivery,
    private val messages: EmailMessages,
    private val emailSettings: EmailSettings,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)
    private val random = SecureRandom()

    /**
     * Open invitations, plus those expired or declined within [LISTED_FOR], one row per address (its open one, else its newest:
     * a resend may reopen an older row), newest first, with the open count.
     */
    @Transactional(readOnly = true)
    fun list(): InvitationsResponse {
        val orgId = requireOrgId()
        val now = Instant.now()
        val listed =
            invitations
                .findListed(orgId, now.minus(LISTED_FOR))
                .groupBy { it.email }
                .values
                .map { rows -> rows.firstOrNull { it.isOpenAt(now) } ?: rows.first() }
                .sortedByDescending { it.createdAt }
        return InvitationsResponse(views(listed, liveProjects(orgId), now), invitations.countOpen(orgId, now))
    }

    /** A new invitation as [request] asks; answers it with its link, shown once. */
    fun create(request: CreateInvitationRequest): InvitationSent {
        val orgId = requireOrgId()
        val email = AccountCreation.normalized(request.email)
        require(allowedEmailDomains.allows(email)) { allowedEmailDomains.refusal() }
        val organization = organizationOf(orgId)
        val live = liveProjects(orgId)
        val manager = request.orgRole == OrgRole.MANAGER
        requireValidGrants(request.projects, live, organization, manager)
        val inviter = callerAccount()
        return try {
            transaction.execute { insert(orgId, email, manager, request.projects, inviter, live) }
        } catch (e: DataIntegrityViolationException) {
            if (violatedConstraint(e) != OPEN_CONSTRAINT) throw e
            // Another invitation of the address was made at the same moment, past the lock.
            val open = invitations.findPending(orgId, email) ?: throw IllegalStateException(SAME_MOMENT, e)
            throw InvitationRefusal.invitationExists(email, open.id!!)
        }
    }

    @Transactional
    fun resend(id: UUID): InvitationSent = reissue(id, withEmail = true)

    @Transactional
    fun newLink(id: UUID): InvitationSent = reissue(id, withEmail = false)

    /** Revokes the invitation: its link stops working. One that ended already is refused (409 `INVITATION_CLOSED`). */
    @Transactional
    fun revoke(id: UUID) {
        val orgId = requireOrgId()
        val invitation = ownInvitation(id, orgId)
        if (invitation.status !in OPEN_OR_EXPIRED) throw InvitationRefusal.closedForManager()
        invitation.close(InvitationStatus.REVOKED, Instant.now(), callerAccount().id)
        invitations.save(invitation)
        AuditNote.set("Revoked the invitation of ${invitation.email}")
        logger.info { "Revoked the invitation of ${invitation.email} to organization $orgId" }
    }

    /** Marks every PENDING invitation past its expiry EXPIRED at [now] (reads already treat them so); answers how many. */
    @Transactional
    fun expireOverdue(now: Instant = Instant.now()): Int = invitations.expirePast(now)

    private fun insert(
        orgId: UUID,
        email: String,
        manager: Boolean,
        grants: List<ProjectGrant>,
        inviter: User,
        live: List<Project>,
    ): InvitationSent {
        val organization = organizations.findByIdForUpdate(orgId) ?: throw NotFoundException("Organization not found: $orgId")
        requireNotAMember(email, organization)
        val now = Instant.now()
        invitations.findPending(orgId, email)?.let { open ->
            if (open.isOpenAt(now)) throw InvitationRefusal.invitationExists(email, open.id!!)
            // Only while it is still PENDING: a revoke may have ended it since it was read, and keeps its own status.
            invitations.expireIfPending(open.id!!, now)
        }
        val cap = limits.maxOpen()
        val open = invitations.countOpen(orgId, now)
        if (open >= cap) throw InvitationRefusal.tooManyOpen(organization.name, open, cap)
        limits.send(orgId, email)

        val token = EmailTokens.newToken(random)
        val invitation =
            invitations.saveAndFlush(
                OrgInvitation(
                    orgId = orgId,
                    email = email,
                    role = if (manager) role(Roles.MANAGER) else null,
                    tokenHash = EmailTokens.hashOf(token)!!,
                    invitedBy = inviter.id,
                    expiresAt = now.plus(OrgInvitation.LIFETIME),
                ),
            )
        val given =
            grants.map {
                invitationProjects.save(OrgInvitationProject(invitationId = invitation.id!!, projectId = it.projectId, roles = roleRows(it.roles)))
            }
        val emailSent = mail(invitation, token, organization, given, inviter, live, now)
        invitations.save(invitation)
        AuditNote.set(createdNote(invitation, given, live))
        logger.info { "Invited $email to organization $orgId (email ${if (emailSent) "sent" else "not sent: delivery is off"})" }
        return InvitationSent(view(invitation, given, inviter, live, now), messages.invitationLink(token), emailSent)
    }

    /**
     * A new link for a PENDING or expired invitation [id] of the caller's organization (anything else is not found), mailed when
     * [withEmail]: 7 more days, and EXPIRED back to PENDING. Checked as a new one is, under the organization's row lock.
     */
    private fun reissue(
        id: UUID,
        withEmail: Boolean,
    ): InvitationSent {
        val orgId = requireOrgId()
        val organization = organizations.findByIdForUpdate(orgId) ?: throw NotFoundException("Organization not found: $orgId")
        val invitation = ownInvitation(id, orgId)
        if (invitation.status !in OPEN_OR_EXPIRED) throw NotFoundException(NOT_FOUND)
        val caller = callerAccount()
        requireNotAMember(invitation.email, organization)
        val now = Instant.now()
        val reopened = !invitation.isOpenAt(now)
        if (invitation.status == InvitationStatus.EXPIRED) {
            // Its address was invited again since: that invitation is the open one (uq_org_invitations_open).
            invitations.findPending(orgId, invitation.email)?.let { throw InvitationRefusal.invitationExists(invitation.email, it.id!!) }
            invitation.status = InvitationStatus.PENDING
            invitation.statusChangedAt = now
            invitation.statusChangedBy = caller.id
        }
        // One it opens again counts against the open cap as a new one; 0 stops every send, an open one's too.
        val cap = limits.maxOpen()
        val open = invitations.countOpen(orgId, now)
        if (cap == 0 || (reopened && open >= cap)) throw InvitationRefusal.tooManyOpen(organization.name, open, cap)
        limits.send(orgId, invitation.email)
        val token = EmailTokens.newToken(random)
        invitation.tokenHash = EmailTokens.hashOf(token)!!
        invitation.expiresAt = now.plus(OrgInvitation.LIFETIME)
        val live = liveProjects(orgId)
        val given = invitationProjects.findWithRolesByInvitationIdIn(listOf(invitation.id!!))
        val inviter = invitation.invitedBy?.let { users.findById(it).orElse(null) }
        val emailSent = withEmail && mail(invitation, token, organization, given, inviter ?: caller, live, now)
        invitations.save(invitation)
        AuditNote.set(if (withEmail) "Resent the invitation of ${invitation.email}" else "Made a new link for the invitation of ${invitation.email}")
        logger.info { "${if (withEmail) "Resent" else "Made a new link for"} the invitation of ${invitation.email} to organization $orgId" }
        return InvitationSent(view(invitation, given, inviter, live, now), messages.invitationLink(token), emailSent)
    }

    /** Hands the email to delivery; answers whether sending is on, and only then counts it as sent at [now]. */
    private fun mail(
        invitation: OrgInvitation,
        token: String,
        organization: Organization,
        given: List<OrgInvitationProject>,
        inviter: User,
        live: List<Project>,
        now: Instant,
    ): Boolean {
        val names = live.associate { it.id!! to it.name }
        val access = given.filter { it.projectId in names }.map { names.getValue(it.projectId) to rolesOf(it) }
        delivery.send(
            messages.invitation(
                to = invitation.email,
                token = token,
                inviter = nameOf(inviter) ?: inviter.email,
                inviterEmail = inviter.email,
                organization = organization.name,
                manager = invitation.isManager,
                projects = access,
            ),
        )
        if (!emailSettings.deliveryOn()) return false
        invitation.sentAt = now
        invitation.sendCount += 1
        return true
    }

    /**
     * Valid grants of the organization's [live] projects ([ProjectGrants]), QA only where the organization and the project have
     * it, and at least one project for a member.
     */
    private fun requireValidGrants(
        grants: List<ProjectGrant>,
        live: List<Project>,
        organization: Organization,
        manager: Boolean,
    ) {
        ProjectGrants.requireValid(grants.map { it.projectId to it.roles }, live)
        require(organization.qaEnabled || grants.none { Roles.QA in it.roles }) { "${organization.name} has no QA: the QA role can't be given" }
        grants.filter { Roles.QA in it.roles }.forEach { grant ->
            val project = live.first { it.id == grant.projectId }
            require(project.qaEnabled) { "QA is switched off for ${project.name}: the QA role can't be given in it" }
        }
        require(manager || grants.isNotEmpty()) { "Give them at least one project, or make them a manager" }
    }

    /** Refuses (409 `ALREADY_A_MEMBER`) an invitation of [email] while its account is a member of [organization] already. */
    private fun requireNotAMember(
        email: String,
        organization: Organization,
    ) {
        val account = users.findAllByEmailInAnyCase(email).firstOrNull()
        if (account?.id?.let { members.findByOrgIdAndUserId(organization.id!!, it) } != null) {
            throw InvitationRefusal.alreadyAMember(email, organization.name)
        }
    }

    /** Invitation [id] of organization [orgId], its row locked; not found for any other organization's. */
    private fun ownInvitation(
        id: UUID,
        orgId: UUID,
    ): OrgInvitation = invitations.findByIdForUpdate(id)?.takeIf { it.orgId == orgId } ?: throw NotFoundException(NOT_FOUND)

    /** The Invitations tab's rows of [rows]: their live projects and inviters read in one statement each, however many. */
    private fun views(
        rows: List<OrgInvitation>,
        live: List<Project>,
        now: Instant,
    ): List<InvitationListItem> {
        if (rows.isEmpty()) return emptyList()
        val grants = invitationProjects.findWithRolesByInvitationIdIn(rows.map { it.id!! }).groupBy { it.invitationId }
        val inviterIds = rows.mapNotNull { it.invitedBy }.distinct()
        val inviters = if (inviterIds.isEmpty()) emptyMap() else users.findWithRolesByIdIn(inviterIds).associateBy { it.id!! }
        return rows.map { view(it, grants[it.id].orEmpty(), it.invitedBy?.let(inviters::get), live, now) }
    }

    private fun view(
        invitation: OrgInvitation,
        given: List<OrgInvitationProject>,
        inviter: User?,
        live: List<Project>,
        now: Instant,
    ): InvitationListItem {
        val byId = given.associateBy { it.projectId }
        return InvitationListItem(
            id = invitation.id.toString(),
            email = invitation.email,
            orgRole = if (invitation.isManager) OrgRole.MANAGER else OrgRole.MEMBER,
            status = invitation.statusAt(now),
            projects =
                live.mapNotNull { project ->
                    byId[project.id]?.let { InvitationProjectView(project.id.toString(), project.key, project.name, rolesOf(it)) }
                },
            invitedBy = inviter?.let { InvitedBy(it.id.toString(), nameOf(it) ?: it.email) },
            createdAt = invitation.createdAt,
            expiresAt = invitation.expiresAt,
            sentAt = invitation.sentAt,
            sendCount = invitation.sendCount,
            statusChangedAt = invitation.statusChangedAt,
        )
    }

    /** "Invited x as Member: Backend +DEVELOPER, API (no role)": the audit row of a new invitation. */
    private fun createdNote(
        invitation: OrgInvitation,
        given: List<OrgInvitationProject>,
        live: List<Project>,
    ): String {
        val names = live.associate { it.id!! to it.name }
        val access =
            given.joinToString(", ") { grant ->
                val roles = rolesOf(grant)
                "${names.getValue(grant.projectId)} ${if (roles.isEmpty()) "(no role)" else roles.joinToString(" ") { "+$it" }}"
            }
        val role = if (invitation.isManager) "Manager" else "Member"
        return "Invited ${invitation.email} as $role" + if (access.isEmpty()) "" else ": $access"
    }

    private fun requireOrgId(): UUID =
        TenantContext.get()?.takeUnless { it.isPlatform }?.orgId ?: throw AccessDeniedException("Open an organization to manage its invitations")

    private fun organizationOf(orgId: UUID): Organization =
        organizations.findById(orgId).orElseThrow { NotFoundException("Organization not found: $orgId") }

    private fun liveProjects(orgId: UUID): List<Project> = projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(orgId)

    private fun callerAccount(): User = Caller.email()?.let(users::findByEmail) ?: throw AccessDeniedException("No account is signed in")

    private fun role(name: String): Role = roles.findByName(name) ?: error("Role '$name' is not defined in this portal")

    private fun roleRows(names: List<String>): MutableSet<Role> = names.distinct().map(::role).toMutableSet()

    private fun rolesOf(grant: OrgInvitationProject): List<String> =
        grant.roles
            .map { it.name }
            .filter { it in Roles.PROJECT_ROLES }
            .sorted()

    private fun violatedConstraint(e: DataIntegrityViolationException): String? =
        generateSequence<Throwable>(e) { it.cause }.filterIsInstance<ConstraintViolationException>().firstOrNull()?.constraintName

    companion object {
        /** How long the tab keeps showing an invitation that expired or was declined. */
        val LISTED_FOR: Duration = Duration.ofDays(30)

        /** One open invitation per organization and address. */
        private const val OPEN_CONSTRAINT = "uq_org_invitations_open"

        private const val NOT_FOUND = "Invitation not found"

        private const val SAME_MOMENT = "The invitation could not be made at this moment: try again"

        private val OPEN_OR_EXPIRED = setOf(InvitationStatus.PENDING, InvitationStatus.EXPIRED)

        /**
         * A person's name as the invitation shows it; null when they have none. Never their address: the card and `/api/auth/me`
         * show the name to the addressee.
         */
        fun nameOf(user: User): String? = listOfNotNull(user.firstName, user.lastName).joinToString(" ").ifBlank { null }
    }
}
