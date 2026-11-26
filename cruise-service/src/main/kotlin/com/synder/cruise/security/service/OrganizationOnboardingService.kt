package com.synder.cruise.security.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.security.SignUpLimits
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.CreateOrganizationRequest
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.SettingsCatalog
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationProfile
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.ProjectKeys
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * The new-organization wizard: a signed-in person makes an organization, ACTIVE at once, becomes its MANAGER, and gets its
 * first project. A member of an ACTIVE organization may make one whatever the sign-up mode. Refused before anything is
 * written ([OrganizationCreationRule]): an unconfirmed address (403 `EMAIL_NOT_VERIFIED`); a person in no ACTIVE
 * organization while sign-up is not OPEN (409 `SIGNUP_NOT_OPEN`); `platform.organizations-per-person` reached, archived
 * ones not counted (409 `ORGANIZATION_LIMIT`); a field breaking its rule (400); a broken template (409); too many made of
 * late (429, [SignUpLimits.createOrganization]).
 *
 * One transaction writes the organization, the MANAGER membership, the template rows ([NewOrganizationTemplate]) and the
 * audit row, after locking the person's account row and only then counting their organizations: two creates of one
 * person, or a create and an invitation's accept, take turns, so the second sees the first's organization. A transaction
 * given up on a lock is tried once more, then answered as the race it is (409, never a 500). The project is made after,
 * outside any transaction ([ProjectService.create]); a failure there leaves the organization without one
 * ([OrganizationCreated.projectProblem]). The MANAGER reaches every live project, so it needs no access row.
 *
 * Audit rows are written here, in the new organization: an audited endpoint would file them under the request's tenant,
 * which is nobody's or another organization's. The organization's id is never the client's.
 */
@Service
class OrganizationOnboardingService(
    private val organizations: OrganizationRepository,
    private val members: OrgMemberRepository,
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val settingsRows: SettingsRepository,
    private val template: NewOrganizationTemplate,
    private val rule: OrganizationCreationRule,
    private val limits: SignUpLimits,
    private val projectService: ProjectService,
    private val audit: AuditLogRepository,
    transactionManager: PlatformTransactionManager,
    /** Whether the session sandbox is on and can run here decides a new organization's local sessions. */
    private val runs: AgentRuns = AgentRuns.UNCONFINED,
) {
    private val transaction = TransactionTemplate(transactionManager)
    private val mapper = ObjectMapper()

    /** [ProjectService.create]; a test swaps in one that fails, then puts this one back. */
    @Volatile
    internal var makeProject: (UUID, String, String, UUID) -> CreatedProject =
        { orgId, name, key, createdBy -> projectService.create(orgId, name, key, createdBy) }

    fun create(
        email: String,
        request: CreateOrganizationRequest,
        clientAddress: String,
    ): OrganizationCreated {
        val user = checkNotNull(users.findByEmail(email)) { "No account is signed in as $email" }
        val userId = user.id!!
        // The cheap answer first; the limit is counted again under the account row's lock (write).
        rule.refusal(user, activeMember = members.existsByUserIdAndOrganizationStatus(userId, OrganizationStatus.ACTIVE))?.let { throw it }
        val name = OrganizationProfile.nameOf(request.name)
        val website = OrganizationProfile.websiteOf(request.website)
        val first = request.project ?: throw IllegalArgumentException(NO_PROJECT)
        val projectName = ProjectService.nameOf(first.name.orEmpty())
        val key = first.key.orEmpty()
        ProjectKeys.problemWith(key)?.let { throw IllegalArgumentException(it) }
        val rows = template.rows()
        limits.createOrganization(userId, clientAddress)
        // Asked before the transaction: the sandbox's first check on this server runs a probe, and no row waits for it.
        val localSessions = sandboxRunsHere()

        val organization = insert(user, name, website, rows, localSessions)
        val orgId = organization.id!!
        logger.info { "Created organization ${organization.slug} ($orgId) for $email" }
        val project =
            try {
                makeProject(orgId, projectName, key, userId)
            } catch (e: Exception) {
                logger.warn(e) { "Organization ${organization.slug} ($orgId) is created, but not its first project $key: ${e.message}" }
                return OrganizationCreated(organization, user, project = null, projectProblem = problemOf(e))
            }
        try {
            record(email, "create-project", "projects", "Created project ${project.project.name} (${project.project.key})", orgId, project.project.id)
        } catch (e: Exception) {
            // Both are made by now: a lost audit row must not answer the wizard that they are not.
            logger.warn(e) { "Project ${project.project.key} of organization $orgId is created, but its audit row is not: ${e.message}" }
        }
        return OrganizationCreated(organization, user, project, projectProblem = null)
    }

    /**
     * The organization's transaction. A slug taken at the same moment gets the next one, up to [SLUG_ATTEMPTS] times; a lock the
     * database gave up on is tried [LOCK_RETRIES] more time(s), then answered as the race it is.
     */
    private fun insert(
        user: User,
        name: String,
        website: String?,
        rows: Map<String, String>,
        localSessions: Boolean,
    ): Organization {
        var slugClashes = 0
        var lockFailures = 0
        while (true) {
            try {
                return transaction.execute { write(user, name, website, rows, localSessions) }!!
            } catch (e: DataIntegrityViolationException) {
                if (violatedConstraint(e) != SLUG_CONSTRAINT) throw e
                if (++slugClashes == SLUG_ATTEMPTS) throw IllegalStateException(SAME_MOMENT, e)
            } catch (e: PessimisticLockingFailureException) {
                logger.warn { "Creating an organization for ${user.email} was given up on a lock (attempt ${lockFailures + 1}): ${e.message}" }
                if (++lockFailures > LOCK_RETRIES) throw lockRefusal(user, e)
            }
        }
    }

    /**
     * Whether the new organization starts with local sessions: only while the session sandbox is on and can run here, so a
     * self-service organization's sessions, npm installs and chats are confined with no platform admin asked. Otherwise they
     * would run unconfined, so a platform admin turns them on; a later sandbox change leaves an organization as it was.
     */
    private fun sandboxRunsHere(): Boolean =
        try {
            runs.sandboxed() && runs.refusal() == null
        } catch (e: Exception) {
            logger.warn(e) { "Whether the session sandbox runs here could not be read; the new organization starts without local sessions" }
            false
        }

    /** What a create given up on a lock once too often answers: that the person reached the limit by now, or to try again. */
    private fun lockRefusal(
        user: User,
        e: PessimisticLockingFailureException,
    ): RuntimeException = rule.limitRefusal(user.id!!) ?: IllegalStateException(SAME_MOMENT, e)

    private fun write(
        user: User,
        name: String,
        website: String?,
        rows: Map<String, String>,
        localSessions: Boolean,
    ): Organization {
        val userId = user.id!!
        // Two creates of one person take turns here, and so do a create and an accept; this count keeps the per-person limit.
        users.lockById(userId)
        rule.limitRefusal(userId)?.let { throw it }
        val organization =
            organizations.saveAndFlush(
                Organization(
                    slug = OrganizationProfile.slugOf(name, organizations::existsBySlug),
                    name = name,
                    website = website,
                    status = OrganizationStatus.ACTIVE,
                    sessionLimit = Organization.NEW_SESSION_LIMIT,
                    localSessions = localSessions,
                    qaEnabled = false,
                    createdBy = userId,
                    statusChangedAt = Instant.now(),
                    statusChangedBy = userId,
                ),
            )
        val orgId = organization.id!!
        val manager = roles.findByName(Roles.MANAGER) ?: error("Role '${Roles.MANAGER}' is not defined in this portal")
        members.saveAndFlush(OrgMember(orgId = orgId, userId = userId, role = manager))
        settingsRows.saveAll(
            rows.map { (key, value) ->
                SettingsEntry(key = key, value = value, category = SettingsCatalog.entry(key)!!.category, encrypted = false, orgId = orgId)
            },
        )
        record(user.email, "create-organization", "organization", "Created organization $name", orgId, projectId = null)
        return organization
    }

    /** An audit row of [username]'s [action], filed in organization [orgId] (and project [projectId]) whatever the request runs as. */
    private fun record(
        username: String,
        action: String,
        module: String,
        summary: String,
        orgId: UUID,
        projectId: UUID?,
    ) {
        audit.save(
            AuditLog(
                username = username,
                action = action,
                module = module,
                details = mapper.writeValueAsString(mapOf("summary" to summary, "warnings" to emptyList<String>())),
                orgId = orgId,
                projectId = projectId,
            ),
        )
    }

    /** What the wizard says of a first project that could not be made: the refusal's own sentence, or that it failed. */
    private fun problemOf(e: Exception): String =
        when (e) {
            is IllegalStateException, is IllegalArgumentException -> e.message
            else -> null
        } ?: "something went wrong while making it"

    private fun violatedConstraint(e: DataIntegrityViolationException): String? =
        generateSequence<Throwable>(e) { it.cause }.filterIsInstance<ConstraintViolationException>().firstOrNull()?.constraintName

    private companion object {
        const val SLUG_CONSTRAINT = "uq_organizations_slug"

        /** How many slugs an organization is offered when others are made with the same one at the same moment. */
        const val SLUG_ATTEMPTS = 3

        /** How many more times a transaction the database gave up on a lock is tried. */
        const val LOCK_RETRIES = 1

        const val NO_PROJECT = "Name the first project and give it a key"

        const val SAME_MOMENT = "Your organization could not be created at this moment: try again"
    }
}
