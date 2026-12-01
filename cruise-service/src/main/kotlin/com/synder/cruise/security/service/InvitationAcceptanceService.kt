package com.synder.cruise.security.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.security.Caller
import com.synder.cruise.security.SignUpLimits
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.AcceptResponse
import com.synder.cruise.security.dto.AcceptedOrganization
import com.synder.cruise.security.dto.InvitationAnswerRequest
import com.synder.cruise.security.dto.InvitationPreview
import com.synder.cruise.security.dto.OrgRole
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.CompanyDomains
import com.synder.cruise.tenancy.domain.InvitationStatus
import com.synder.cruise.tenancy.domain.OrgInvitation
import com.synder.cruise.tenancy.domain.OrgInvitationProject
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.domain.ProjectMember
import com.synder.cruise.tenancy.repository.OrgInvitationProjectRepository
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * The addressee's side of an invitation: its card read by the link's token, and its accept or decline by the token or by
 * its id from `/welcome`. Only a signed-in person whose confirmed address is the invitation's may answer: the token proves
 * no mailbox (the manager is shown it), so it never confirms an address or makes an account; it only names the invitation.
 * An id names only the caller's own invitations; any other is not found, so an id reveals nobody's.
 *
 * An accept is one transaction locking the person's account row, then the invitation's (the order the new-organization
 * wizard takes, so the two take turns), and only then looks for their membership there. It is tried once more when the
 * database gives it up on a lock or meets a membership made meanwhile (`uq_org_members_org_user`); the retry answers by
 * that membership, never a 500. Accepting twice answers the same, an accept adds roles and never removes any, and an
 * archived project is skipped and named.
 *
 * Audit rows are written here, in the invitation's organization: an audited endpoint would file them under the request's
 * tenant, which is nobody's for a person in no organization.
 */
@Service
class InvitationAcceptanceService(
    private val invitations: OrgInvitationRepository,
    private val invitationProjects: OrgInvitationProjectRepository,
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
    private val members: OrgMemberRepository,
    private val projectMembers: ProjectMemberRepository,
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val companyDomains: CompanyDomains,
    private val openInvitations: OpenInvitations,
    private val limits: SignUpLimits,
    private val audit: AuditLogRepository,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)
    private val mapper = ObjectMapper()

    /**
     * The card of the invitation [token] names: all of it while PENDING, only its status, organization and inviter after.
     * Nothing here says whether the address has an account.
     */
    @Transactional(readOnly = true)
    fun preview(
        token: String?,
        clientAddress: String,
    ): InvitationPreview {
        limits.invitationCard(clientAddress)
        val invitation = byToken(token)
        val organization = organizationOf(invitation)
        val inviter = inviterName(invitation)
        val now = Instant.now()
        val status = invitation.statusAt(now)
        if (status != InvitationStatus.PENDING) {
            return InvitationPreview(status, null, organization.name, null, inviter, null, emptyList(), null, null)
        }
        return InvitationPreview(
            status = status,
            email = invitation.email,
            organizationName = organization.name,
            orgActive = organization.status == OrganizationStatus.ACTIVE,
            invitedBy = inviter,
            orgRole = orgRoleOf(invitation),
            projects = openInvitations.projectsOf(invitation, liveProjects(invitation.orgId)),
            expiresAt = invitation.expiresAt,
            googleOnly = companyDomains.isCompanyAddress(invitation.email),
        )
    }

    /** [email]'s accept of the invitation [request] names, counted per person ([SignUpLimits.invitationAnswer]). */
    fun accept(
        email: String,
        request: InvitationAnswerRequest,
    ): AcceptResponse {
        Caller.refuseDemo()
        requireOneOf(request)
        val userId = callerId(email)
        limits.invitationAnswer(userId)
        var retries = 0
        while (true) {
            try {
                // Null: the invitation was found expired, which is written before the refusal.
                return transaction.execute { acceptIn(userId, request) } ?: throw InvitationRefusal.expired()
            } catch (e: DataIntegrityViolationException) {
                if (violatedConstraint(e) != SAME_ORGANIZATION_CONSTRAINT) throw e
                logger.warn { "Accepting an invitation for $email met a membership made meanwhile (attempt ${retries + 1})" }
                if (++retries > RETRIES) throw IllegalStateException(SAME_MOMENT, e)
            } catch (e: PessimisticLockingFailureException) {
                logger.warn { "Accepting an invitation for $email was given up on a lock (attempt ${retries + 1}): ${e.message}" }
                if (++retries > RETRIES) throw IllegalStateException(SAME_MOMENT, e)
            }
        }
    }

    /** [email]'s decline: an accept's checks, then DECLINED; counted as an accept is. */
    fun decline(
        email: String,
        request: InvitationAnswerRequest,
    ) {
        Caller.refuseDemo()
        requireOneOf(request)
        val userId = callerId(email)
        limits.invitationAnswer(userId)
        // False: the invitation was found expired, which is written before the refusal.
        if (transaction.execute { declineIn(userId, request) } != true) throw InvitationRefusal.expired()
    }

    /**
     * The accept's transaction; null when it found the invitation expired (and wrote so). The organization's status is read
     * under its row lock, which its last member's leave takes to close it ([MembershipRemovalService.leave]): one waits for the other,
     * so no member is ever left in a closed organization.
     */
    private fun acceptIn(
        userId: UUID,
        request: InvitationAnswerRequest,
    ): AcceptResponse? {
        val (invitation, user) = lockedAnswer(userId, request) ?: return null
        if (invitation.status == InvitationStatus.ACCEPTED) return answerOf(invitation)
        val organization = organizations.findByIdForUpdate(invitation.orgId) ?: throw InvitationRefusal.invalid()
        if (organization.status != OrganizationStatus.ACTIVE) throw InvitationRefusal.organizationNotActive(organization.name)
        val now = Instant.now()
        val member = membershipFor(user, invitation)
        val live = liveProjects(invitation.orgId)
        val given = grantsOf(invitation)
        val added = grant(member, given, live, invitation)
        invitation.close(InvitationStatus.ACCEPTED, now, userId)
        invitation.acceptedBy = userId
        invitations.save(invitation)
        val answer = answerOf(invitation, organization, given, live)
        firstLive(given, live)?.let {
            users.updateLastProjectId(user.email, it.id!!)
            members.updateLastProjectId(invitation.orgId, user.email, it.id!!)
        }
        val role = if (invitation.isManager) "Manager" else "Member"
        record(user.email, "accept-invitation", "Accepted the invitation to ${organization.name} as $role$added", invitation.orgId)
        logger.info { "${user.email} accepted the invitation to organization ${invitation.orgId}" }
        return answer
    }

    /** True once declined; false when it found the invitation expired (and wrote so). */
    private fun declineIn(
        userId: UUID,
        request: InvitationAnswerRequest,
    ): Boolean {
        val (invitation, user) = lockedAnswer(userId, request) ?: return false
        if (invitation.status == InvitationStatus.ACCEPTED) throw InvitationRefusal.closed()
        invitation.close(InvitationStatus.DECLINED, Instant.now(), userId)
        invitations.save(invitation)
        record(user.email, "decline-invitation", "Declined the invitation to ${organizationOf(invitation).name}", invitation.orgId)
        logger.info { "${user.email} declined the invitation to organization ${invitation.orgId}" }
        return true
    }

    /**
     * Locks the person's account row, then the invitation's, and checks it: one they accepted is answered again, one past its
     * expiry is marked EXPIRED (null), and their address must be confirmed and the invitation's. Everything is decided on the
     * row as read under its lock, so a revoke or a new link committed while the answer waited is seen, never written over.
     */
    private fun lockedAnswer(
        userId: UUID,
        request: InvitationAnswerRequest,
    ): Pair<OrgInvitation, User>? {
        users.lockById(userId) ?: throw AccessDeniedException(NO_ACCOUNT)
        val user = users.findById(userId).orElseThrow { AccessDeniedException(NO_ACCOUNT) }
        val invitation = lockedInvitation(request, user)
        val now = Instant.now()
        when (invitation.statusAt(now)) {
            InvitationStatus.ACCEPTED -> return if (invitation.acceptedBy == userId) invitation to user else throw InvitationRefusal.closed()
            InvitationStatus.DECLINED, InvitationStatus.REVOKED -> throw InvitationRefusal.closed()
            InvitationStatus.EXPIRED -> {
                if (invitation.status == InvitationStatus.PENDING) {
                    invitation.close(InvitationStatus.EXPIRED, now, by = null)
                    invitations.save(invitation)
                }
                return null
            }
            InvitationStatus.PENDING -> Unit
        }
        if (user.emailVerifiedAt == null) throw InvitationRefusal.emailNotVerified()
        if (AccountCreation.normalized(user.email) != invitation.email) throw InvitationRefusal.wrongAccount(invitation.email, user.email)
        return invitation to user
    }

    /**
     * [user]'s membership of the invitation's organization: made when they have none there, whatever other organizations they
     * belong to, and given MANAGER when the invitation gives it.
     */
    private fun membershipFor(
        user: User,
        invitation: OrgInvitation,
    ): OrgMember {
        val held = members.findByOrgIdAndUserId(invitation.orgId, user.id!!)
        if (held == null) {
            val role = if (invitation.isManager) role(Roles.MANAGER) else null
            return members.saveAndFlush(OrgMember(orgId = invitation.orgId, userId = user.id!!, role = role, invitedBy = invitation.invitedBy))
        }
        if (invitation.isManager && !held.isManager) {
            held.role = role(Roles.MANAGER)
            members.save(held)
        }
        return held
    }

    /**
     * Gives [member] each of the invitation's live projects, adding roles and never removing any. Answers the audit note, as
     * `: Web +DEVELOPER, API (no role added)`.
     */
    private fun grant(
        member: OrgMember,
        given: List<OrgInvitationProject>,
        live: List<Project>,
        invitation: OrgInvitation,
    ): String {
        val byId = live.associateBy { it.id!! }
        val givenById = given.associateBy { it.projectId }
        val held = projectMembers.findWithRoles(member.id!!, given.map { it.projectId }).associateBy { it.projectId }
        val notes =
            live.mapNotNull { givenById[it.id] }.map { grant ->
                val wanted = grant.roles.filter { it.name in Roles.PROJECT_ROLES }
                val row = held[grant.projectId]
                val added =
                    if (row == null) {
                        projectMembers.save(
                            ProjectMember(
                                projectId = grant.projectId,
                                memberId = member.id!!,
                                addedBy = invitation.invitedBy,
                                roles = wanted.toMutableSet(),
                            ),
                        )
                        wanted.map { it.name }
                    } else {
                        val now = row.roles.map { it.name }.toSet()
                        wanted.filter { it.name !in now }.also { new -> if (new.isNotEmpty()) row.roles.addAll(new) }.map { it.name }
                    }
                val name = byId.getValue(grant.projectId).name
                if (added.isEmpty()) "$name (no role added)" else "$name ${added.sorted().joinToString(" ") { "+$it" }}"
            }
        return if (notes.isEmpty()) "" else ": ${notes.joinToString(", ")}"
    }

    /** What an accept answers, also for one accepted before, as its projects stand now. */
    private fun answerOf(invitation: OrgInvitation): AcceptResponse =
        answerOf(invitation, organizationOf(invitation), grantsOf(invitation), liveProjects(invitation.orgId))

    private fun answerOf(
        invitation: OrgInvitation,
        organization: Organization,
        given: List<OrgInvitationProject>,
        live: List<Project>,
    ): AcceptResponse {
        val liveIds = live.mapTo(mutableSetOf()) { it.id!! }
        val archived = given.map { it.projectId }.filter { it !in liveIds }
        val skipped = if (archived.isEmpty()) emptyList() else projects.findAllById(archived).sortedBy { it.createdAt }.map { it.name }
        val first = firstLive(given, live)
        return AcceptResponse(
            organization = AcceptedOrganization(invitation.orgId.toString(), organization.name),
            redirectTo = "/o/${organization.slug}" + (first?.let { "/p/${it.key}" } ?: ""),
            skippedProjects = skipped,
        )
    }

    private fun firstLive(
        given: List<OrgInvitationProject>,
        live: List<Project>,
    ): Project? {
        val named = given.mapTo(mutableSetOf()) { it.projectId }
        return live.firstOrNull { it.id in named }
    }

    private fun byToken(token: String?): OrgInvitation = invitations.findByTokenHash(hashOf(token)) ?: throw InvitationRefusal.invalid()

    private fun hashOf(token: String?): String = token?.takeIf { it.isNotBlank() }?.let(EmailTokens::hashOf) ?: throw InvitationRefusal.invalid()

    /**
     * The invitation [request] names, read once, under its row lock: by the link's token (still its token once locked) or by
     * its id when it was sent to [user]'s address; INVITATION_INVALID for anything else, revealing nothing. Only the id is read
     * before the lock, never the row, so nothing read earlier is handed back.
     */
    private fun lockedInvitation(
        request: InvitationAnswerRequest,
        user: User,
    ): OrgInvitation {
        val hash = request.token?.let(::hashOf)
        val id = if (hash != null) invitations.findIdByTokenHash(hash) else request.invitationId
        val invitation = id?.let(invitations::findByIdForUpdate) ?: throw InvitationRefusal.invalid()
        val named = if (hash != null) invitation.tokenHash == hash else invitation.email == AccountCreation.normalized(user.email)
        return invitation.takeIf { named } ?: throw InvitationRefusal.invalid()
    }

    /** Exactly one of the token and the id: both or neither is a bad request. */
    private fun requireOneOf(request: InvitationAnswerRequest) {
        require((request.token != null) != (request.invitationId != null)) { "Send the invitation's token or its id — one of them" }
    }

    private fun callerId(email: String): UUID = users.findByEmail(email)?.id ?: throw AccessDeniedException(NO_ACCOUNT)

    private fun grantsOf(invitation: OrgInvitation): List<OrgInvitationProject> =
        invitationProjects.findWithRolesByInvitationIdIn(listOf(invitation.id!!))

    private fun orgRoleOf(invitation: OrgInvitation): OrgRole = if (invitation.isManager) OrgRole.MANAGER else OrgRole.MEMBER

    private fun inviterName(invitation: OrgInvitation): String? =
        invitation.invitedBy?.let { users.findById(it).orElse(null) }?.let(InvitationService::nameOf)

    private fun organizationOf(invitation: OrgInvitation): Organization =
        organizations.findById(invitation.orgId).orElseThrow { InvitationRefusal.invalid() }

    private fun liveProjects(orgId: UUID): List<Project> = projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(orgId)

    private fun role(name: String): Role = roles.findByName(name) ?: error("Role '$name' is not defined in this portal")

    /** An audit row of [username]'s [action], filed in organization [orgId] whatever the request runs as. */
    private fun record(
        username: String,
        action: String,
        summary: String,
        orgId: UUID,
    ) {
        audit.save(
            AuditLog(
                username = username,
                action = action,
                module = MODULE,
                details = mapper.writeValueAsString(mapOf("summary" to summary, "warnings" to emptyList<String>())),
                orgId = orgId,
                projectId = null,
            ),
        )
    }

    private fun violatedConstraint(e: DataIntegrityViolationException): String? =
        generateSequence<Throwable>(e) { it.cause }.filterIsInstance<ConstraintViolationException>().firstOrNull()?.constraintName

    private companion object {
        /** One membership per organization: the same invitation's organization joined twice at once. */
        const val SAME_ORGANIZATION_CONSTRAINT = "uq_org_members_org_user"

        /** How many more times an accept given up on a lock, or meeting a membership made meanwhile, is tried. */
        const val RETRIES = 1

        const val MODULE = "members"
        const val NO_ACCOUNT = "No account is signed in"
        const val SAME_MOMENT = "The invitation could not be accepted at this moment: try again"
    }
}
