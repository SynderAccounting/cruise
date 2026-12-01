package com.synder.cruise.security.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.integration.github.GitHubAccessProbe
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.PersonalTokenHosts
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.domain.UserProjectToken
import com.synder.cruise.security.dto.ProjectTokenResponse
import com.synder.cruise.security.dto.SingleTokenTestResult
import com.synder.cruise.security.dto.UserTokensResponse
import com.synder.cruise.security.repository.UserProjectTokenRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.crypto.DataEncryptionStartup
import com.synder.cruise.shared.crypto.SecretPlaces
import com.synder.cruise.shared.crypto.service.EncryptionService
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.service.Membership
import com.synder.cruise.tenancy.service.TenantAccessService
import java.util.UUID
import mu.KotlinLogging
import org.springframework.context.annotation.DependsOn
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

/**
 * A person's GitHub tokens, one per project (`user_project_tokens`), stored encrypted by [EncryptionService]. Not
 * made before [DataEncryptionStartup] has checked that every stored secret opens with the data key.
 *
 * A token belongs to one project: a person's GitHub work in a project runs under the token they saved for that
 * project ([githubTokenFor]), else under the portal's shared token, which is each caller's own fallback. Every reader that
 * acts as a person on GitHub asks here, with the project its work is in. There is no account-level token any more — one
 * GitHub account acting in every project of every organization of a person's was what a client's repositories could not
 * have — and no personal Jira credentials: every Jira action runs on the organization's Jira connection.
 */
@Service
@DependsOn(DataEncryptionStartup.BEAN)
class UserTokenService(
    private val userRepository: UserRepository,
    private val encryptionService: EncryptionService,
    private val gitHubClient: GitHubClient,
    private val accessProbe: GitHubAccessProbe,
    private val projectTokens: UserProjectTokenRepository,
    private val tenantAccessService: TenantAccessService,
    private val audit: AuditLogRepository,
    /** Where a person's token may go ([PersonalTokenHosts]). */
    private val personalTokenHosts: PersonalTokenHosts,
) {
    private val mapper = ObjectMapper()

    /**
     * The GitHub token [email]'s work in project [projectId] runs under, decrypted: the one they saved for the project; null
     * when they saved none — or nobody has the address. A task with no project ([projectId] null) has none: its work runs
     * under the portal's token. Whether [email] still reaches the project is the caller's to ask first
     * ([com.synder.cruise.tenancy.service.ProjectReach]). Null too while the project's GitHub addresses name a host the platform does
     * not let a person's token reach ([PersonalTokenHosts]): the token is never sent to an address an organization chose.
     */
    @Transactional(readOnly = true)
    fun githubTokenFor(
        email: String,
        projectId: UUID?,
    ): String? {
        if (projectId == null) return null
        personalTokenHosts.refusalFor(projectId)?.let { why ->
            logger.info { "The GitHub token of $email is not used for project $projectId: $why" }
            return null
        }
        val user = userRepository.findByEmail(email) ?: return null
        return projectTokens.findByUserIdAndProjectId(user.id!!, projectId)?.let(::decrypted)?.takeIf { it.isNotBlank() }
    }

    /** Whether [email] saved a GitHub token for project [projectId], asked without decrypting it. */
    @Transactional(readOnly = true)
    fun hasGithubTokenFor(
        email: String,
        projectId: UUID?,
    ): Boolean = tokenSourceFor(email, projectId) != GitHubTokenSource.NONE

    /**
     * Whether [email]'s work in project [projectId] would run under a token of theirs ([githubTokenFor]), without decrypting
     * or loading anything: one exists statement at most, as a delivery list asks it per row.
     */
    @Transactional(readOnly = true)
    fun tokenSourceFor(
        email: String,
        projectId: UUID?,
    ): GitHubTokenSource =
        if (projectId != null && projectTokens.existsForEmail(email, projectId)) GitHubTokenSource.PROJECT else GitHubTokenSource.NONE

    /**
     * Of [accounts], the ids of those who saved a GitHub token for project [projectId], in one statement however many,
     * decrypting nothing: a project's People page shows it per person.
     */
    @Transactional(readOnly = true)
    fun withGithubTokenFor(
        accounts: Collection<User>,
        projectId: UUID,
    ): Set<UUID> {
        val ids = accounts.mapNotNull { it.id }
        if (ids.isEmpty()) return emptySet()
        return projectTokens.findUserIdsWithToken(projectId, ids).toSet()
    }

    /**
     * Of [accounts], each one's projects among [projectIds] with a GitHub token of their own, in one statement however many:
     * the Members page shows, per person and project, whether a token would act for them ([withGithubTokenFor]).
     */
    @Transactional(readOnly = true)
    fun projectTokensOf(
        accounts: Collection<UUID>,
        projectIds: Collection<UUID>,
    ): Map<UUID, Set<UUID>> {
        if (accounts.isEmpty() || projectIds.isEmpty()) return emptyMap()
        return projectTokens
            .findByProjectIdInAndUserIdIn(projectIds, accounts)
            .groupBy({ it.userId }, { it.projectId })
            .mapValues { it.value.toSet() }
    }

    /**
     * Saves [githubToken] as [email]'s GitHub token for project [projectId] — encrypted — or, blank, deletes it, and their work
     * there runs under the portal's shared token again. Not found (404) unless they reach the project now
     * ([TenantAccessService.standingIn]): a project id names nobody else's. Audited in the project's organization, never with the
     * value.
     *
     * Written in one statement, never read first ([UserProjectTokenRepository.upsert]): two first saves at once — two tabs, a
     * double click — make one row, never a unique-key error.
     */
    @Transactional
    fun setProjectToken(
        email: String,
        projectId: UUID,
        githubToken: String?,
    ): UserTokensResponse {
        Caller.refuseDemo()
        val user = userRepository.findByEmail(email) ?: throw NotFoundException("User not found: $email")
        val standing = tenantAccessService.standingIn(email, projectId) ?: throw NotFoundException("Project not found: $projectId")
        val project = standing.access.project
        val value = githubToken?.trim().orEmpty()
        val saved =
            if (value.isEmpty()) {
                projectTokens.deleteByUserIdAndProjectId(user.id!!, projectId)
                false
            } else {
                projectTokens.upsert(user.id!!, projectId, encryptionService.encrypt(value))
                true
            }
        audited(user, project, saved)
        return getTokens(email)
    }

    /**
     * Saves [githubToken] — encrypted — as [email]'s GitHub token for every one of [projectIds]: one GitHub account for
     * several projects at once, as My profile offers it. All of them or none, in one transaction: each id must name a project
     * they reach now — the reach [setProjectToken] asks of one ([TenantAccessService.standingIn]), read once for all — else it is
     * not found (404), named, before anything is saved. A blank token, or no project, is refused (400): clearing goes one
     * project at a time ([setProjectToken]). Each project is audited as [setProjectToken] audits it, never with the value.
     */
    @Transactional
    fun setTokenForProjects(
        email: String,
        projectIds: Collection<UUID>,
        githubToken: String?,
    ): UserTokensResponse {
        Caller.refuseDemo()
        val value = githubToken?.trim().orEmpty()
        require(value.isNotEmpty()) {
            "Paste the GitHub token to save for these projects — a project's token is cleared on its own row, not here."
        }
        val wanted = projectIds.distinct()
        require(wanted.isNotEmpty()) { "Pick at least one project to save the GitHub token for." }
        val user = userRepository.findByEmail(email) ?: throw NotFoundException("User not found: $email")
        val reached = tenantAccessService.membershipsOf(email).flatMap { it.projects }.associateBy { it.project.id }
        val projects = wanted.map { id -> reached[id]?.project ?: throw NotFoundException("Project not found: $id") }
        val stored = encryptionService.encrypt(value)
        for (project in projects) {
            projectTokens.upsert(user.id!!, project.id!!, stored)
            audited(user, project, saved = true)
        }
        return getTokens(email)
    }

    /**
     * Whether [email] names an account that exists and is enabled. A disabled account's saved token stays decryptable —
     * disabling one does not clear it ([UserRepository.disable]) — so callers that act as a person, not merely with their
     * token, check this too.
     */
    @Transactional(readOnly = true)
    fun isEnabled(email: String): Boolean = userRepository.existsByEmailIgnoreCaseAndEnabledTrue(email)

    /** [email]'s tokens as My profile shows them: every project they reach, with whether they saved a token for it. */
    @Transactional(readOnly = true)
    fun getTokens(email: String): UserTokensResponse {
        val user =
            userRepository.findByEmail(email)
                ?: throw NotFoundException("User not found: $email")
        val held = tenantAccessService.membershipsOf(user.email).sortedBy { it.organization.status != OrganizationStatus.ACTIVE }
        return UserTokensResponse(projects = projectsOf(user, held))
    }

    /**
     * Every project of [held] — [user]'s memberships, ACTIVE organizations first, otherwise oldest membership first — with
     * whether they saved a token for it: one more statement however many.
     */
    private fun projectsOf(
        user: User,
        held: List<Membership>,
    ): List<ProjectTokenResponse> {
        val own = projectTokens.findProjectIdsByUserId(user.id ?: return emptyList()).toSet()
        return held.flatMap { membership ->
            membership.projects.map {
                ProjectTokenResponse(
                    projectId = it.project.id.toString(),
                    projectKey = it.project.key,
                    projectName = it.project.name,
                    organizationId = membership.organization.id.toString(),
                    organizationSlug = membership.organization.slug,
                    organizationName = membership.organization.name,
                    hasGithubToken = it.project.id in own,
                )
            }
        }
    }

    /** [user]'s token for [project] saved or cleared, in the audit of the project's organization: never with the value. */
    private fun audited(
        user: User,
        project: Project,
        saved: Boolean,
    ) {
        val summary = "GitHub token for ${project.name} ${if (saved) "saved" else "cleared"}"
        audit.save(
            AuditLog(
                username = user.email,
                action = if (saved) "save-project-github-token" else "clear-project-github-token",
                module = "tokens",
                details = mapper.writeValueAsString(mapOf("summary" to summary, "warnings" to emptyList<String>())),
                orgId = project.orgId,
                projectId = project.id,
            ),
        )
        logger.info { "$summary by ${user.email}" }
    }

    /**
     * Tests a GitHub token for project [projectId] — a project they reach, else not found (404): [overrideToken] when it is
     * not blank, so a token is tried before it is saved, else the one they saved for the project. The access probe runs in
     * that project's tenant, so it checks that project's repositories.
     */
    fun testGithub(
        email: String,
        overrideToken: String?,
        projectId: UUID,
    ): SingleTokenTestResult {
        val project = tenantAccessService.standingIn(email, projectId)?.access?.project ?: throw NotFoundException("Project not found: $projectId")
        // A token being tried is sent nowhere a saved one would not be: the project's GitHub addresses are asked first.
        personalTokenHosts.refusalFor(projectId)?.let { why -> throw IllegalArgumentException("Your token is not sent: $why.") }
        val token = overrideToken?.takeIf { it.isNotBlank() } ?: githubTokenFor(email, projectId)
        return TenantContext.run(Tenant(project.orgId, project.id, project.storageKey)) { testGithubToken(email, token) }
    }

    /** [effectiveToken] tried on GitHub, and on the repositories of the project the call runs in. */
    private fun testGithubToken(
        email: String,
        effectiveToken: String?,
    ): SingleTokenTestResult {
        if (effectiveToken == null) {
            return SingleTokenTestResult(status = "NOT_CONFIGURED")
        }
        return try {
            if (!gitHubClient.checkHealthWithToken(effectiveToken)) {
                SingleTokenTestResult(status = "FAILED", reason = "Health check returned false")
            } else {
                // `GET /user` succeeds for any live token, including one with no access to the organization
                // at all — which is how a token that reports OK here goes on to answer 404 for every pull
                // request the portal reads. The repositories the work actually runs in are the real test.
                val unreadable = accessProbe.unreadableTargets(effectiveToken)
                if (unreadable.isEmpty()) {
                    SingleTokenTestResult(status = "OK")
                } else {
                    SingleTokenTestResult(status = "FAILED", reason = accessProbe.describe(email, unreadable))
                }
            }
        } catch (e: Exception) {
            SingleTokenTestResult(status = "FAILED", reason = e.message ?: "Unknown error")
        }
    }

    /** A token saved for a project, decrypted; one that does not open fails naming the user and the project. */
    private fun decrypted(token: UserProjectToken): String =
        encryptionService.decrypt(token.githubToken) { SecretPlaces.userProjectToken(token.userId, token.projectId) }
}
