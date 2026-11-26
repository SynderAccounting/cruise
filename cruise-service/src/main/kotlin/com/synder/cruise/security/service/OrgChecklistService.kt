package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.isAnalysisPhase
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeCredentials
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.service.ConnectedEngines
import com.synder.cruise.delivery.service.DeliveryPhasesResolver
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.security.dto.AgentsStep
import com.synder.cruise.security.dto.ChecklistResponse
import com.synder.cruise.security.dto.ChecklistStep
import com.synder.cruise.security.dto.ConnectionsStep
import com.synder.cruise.security.dto.EngineStep
import com.synder.cruise.security.dto.ProfileStep
import com.synder.cruise.security.dto.ProjectStep
import com.synder.cruise.security.dto.TeamStep
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import org.springframework.stereotype.Service

/**
 * Get started: how far an organization is from its first task, computed each time from what is set — "the
 * checklist is a view of the settings, not new settings". Nothing is stored and nothing outside is called: whether Jira and
 * GitHub answer is the Connections cards' own check, which the page runs for the connections set here.
 *
 * The connections are read as the request runs — in the person's project the request falls back to when it names none, so
 * a project's own connection is what is checked, as the cards check it. The agents, the project's own settings and the
 * sync label are its first live project's, read as that project.
 *
 * An organization is [ChecklistResponse.suggested] by its own flag ([Organization.checklistSuggested]), on unless turned
 * off: the sidebar offers it its checklist while a step is left.
 */
@Service
class OrgChecklistService(
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
    private val agents: DeliveryAgentRepository,
    private val settings: DeliverySettingsResolver,
    private val credentials: CredentialResolver,
    private val claudeCredentials: ClaudeCredentials,
    private val connectedEngines: ConnectedEngines,
    private val phases: DeliveryPhasesResolver,
    private val invitations: OrgInvitationRepository,
    private val members: OrgMemberRepository,
) {
    /** The checklist of the organization [tenant] — the request's — belongs to. */
    fun of(tenant: Tenant): ChecklistResponse {
        val organization = organizations.findById(tenant.orgId).orElseThrow { NotFoundException("Organization not found: ${tenant.orgId}") }
        val first = projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(tenant.orgId).firstOrNull()
        val firstTenant = first?.let { Tenant(it.orgId, it.id, it.storageKey) } ?: tenant
        val steps =
            listOf(
                profile(organization),
                connections(),
                TenantContext.run(firstTenant) { project(first) },
                // Where the work runs comes after what it runs on: the agents (or an engine of its own) once the
                // connections and the project are set.
                if (organization.localSessions) engine(tenant) else TenantContext.run(firstTenant) { agentsOf(first) },
                team(tenant),
            )
        val syncLabel = TenantContext.run(firstTenant) { settings.getString(DeliverySettingKeys.JIRA_SYNC_LABEL, "").trim().ifEmpty { null } }
        return ChecklistResponse(
            organizationName = organization.name,
            localSessions = organization.localSessions,
            syncLabel = syncLabel,
            steps = steps,
            suggested = organization.checklistSuggested,
        )
    }

    /** Done once the organization ever sent an invitation — whatever became of it — or has two members or more. */
    private fun team(tenant: Tenant): ChecklistStep =
        TeamStep(done = invitations.existsByOrgId(tenant.orgId) || members.countByOrgId(tenant.orgId) >= TEAM)

    /** Always done: the wizard set the name. Its summary is the name and the website's address without its scheme. */
    private fun profile(organization: Organization): ChecklistStep {
        val site =
            organization.website
                ?.replace(SCHEME, "")
                ?.trimEnd('/')
                ?.ifEmpty { null }
        return ProfileStep(summary = listOfNotNull(organization.name, site).joinToString(" · "))
    }

    /**
     * GitHub's organization and token, as the request's project reads them — and whether Jira is connected, which is not
     * needed: tasks can be made in Cruise, so an organization may work without Jira at all.
     */
    private fun connections(): ChecklistStep {
        val jira = JIRA.all { credentials.resolveOrNull(it) != null } || credentials.resolveOrNull(IntegrationKeys.JIRA_OAUTH) != null
        val org = GitHubOrgName.of(settings)
        val token = credentials.resolveOrNull(IntegrationKeys.GITHUB_TOKEN) != null
        val missing = listOfNotNull("GitHub organization".takeIf { org == null }, "GitHub token".takeUnless { token })
        return ConnectionsStep(jiraConfigured = jira, githubConfigured = org != null && token, githubOrg = org, missing = missing)
    }

    /**
     * An engine [tenant]'s sessions can run on — the request's project's, or its organization's. Claude's credential: the
     * subscription, or the API key when its method is the API key — its own or its organization's. Or any other
     * engine it has connected ([ConnectedEngines]): its key set, or its subscription where the platform allows one. With
     * none, what is missing names them all — Claude's is one way of several.
     */
    private fun engine(tenant: Tenant): ChecklistStep {
        val method = claudeCredentials.methodFor(tenant)
        val claude = claudeCredentials.of(tenant, method) != null
        val connected = TenantContext.run(tenant) { connectedEngines.besides(ClaudeEngine.ID) }.map { it.displayName }
        val others = connectedEngines.othersThan(ClaudeEngine.ID).map { it.displayName }
        val missing =
            when {
                claude || connected.isNotEmpty() -> emptyList()
                others.isEmpty() -> listOf(CLAUDE_MISSING.getValue(method))
                else -> listOf("${CLAUDE_MISSING.getValue(method)}, or an API key of ${others.joinToString(" or ")}")
            }
        return EngineStep(
            missing = missing,
            method = method.name,
            claude = claude,
            connected = listOfNotNull(CLAUDE.takeIf { claude }) + connected,
            others = others,
        )
    }

    /**
     * The phases [first] runs that its active agents do not serve, in the pipeline's order: IMPLEMENT and every analysis
     * phase an issue type of it runs — any type not named runs the Default's, or all —, and REVIEW when it runs it. A review's
     * rework goes to the agent that ran IMPLEMENT only when that agent serves REVIEW too, else to a local session the
     * organization does not have ([com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService.reviewReworkExecutor]):
     * REVIEW is served by an agent that serves both. With no project, every one of them.
     */
    private fun agentsOf(first: Project?): ChecklistStep {
        val active =
            if (first == null) {
                emptyList()
            } else {
                agents.findAll().filter { it.status == AgentStatus.ACTIVE }.map { it.phasesSet() }
            }
        val served = active.flatten().toSet()
        val reviewsItsOwnWork = active.any { DeliveryPhase.IMPLEMENT.name in it && DeliveryPhase.REVIEW.name in it }
        val types = settings.getStringListMap(DeliverySettingKeys.PHASES_BY_ISSUE_TYPE, emptyMap()).keys
        val run = (types.map { phases.phasesFor(it) } + listOf(phases.phasesFor(null))).flatten().toSet()
        val needed =
            DeliveryPhase.entries.filter {
                it == DeliveryPhase.IMPLEMENT || ((it.isAnalysisPhase || it == DeliveryPhase.REVIEW) && it in run)
            }
        val missing = needed.filterNot { if (it == DeliveryPhase.REVIEW) reviewsItsOwnWork else it.name in served }
        return AgentsStep(missing = missing.map { it.name })
    }

    /**
     * [first]'s repositories, primary repository and base branch, as it reads them; with no live project, that one is to
     * make. No phase starts without the primary repository or the base branch ([PrimaryRepo], [BaseBranch]). Its Jira
     * project and sync are not asked for: a project without Jira makes its tasks in Cruise.
     */
    private fun project(first: Project?): ChecklistStep {
        if (first == null) return ProjectStep(projectKey = null, projectName = null, missing = listOf("No project yet"))
        val missing =
            listOfNotNull(
                "No repositories".takeIf { settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList()).none { it.isNotBlank() } },
                "Primary repository not set".takeIf { PrimaryRepo.of(settings) == null },
                "Base branch not set".takeIf { BaseBranch.of(settings) == null },
            )
        return ProjectStep(projectKey = first.key, projectName = first.name, missing = missing)
    }

    private companion object {
        /** What Jira needs set with a token: its address, the account and the account's token — or Connect with Atlassian's row. */
        val JIRA = listOf(IntegrationKeys.JIRA_URL, IntegrationKeys.JIRA_EMAIL, IntegrationKeys.JIRA_TOKEN)

        val SCHEME = Regex("^https?://", RegexOption.IGNORE_CASE)

        /** How many members make a team. */
        const val TEAM = 2L

        /** What the engine step misses of Claude, by the method its runs sign in by. */
        val CLAUDE_MISSING = mapOf(AuthMethod.SUBSCRIPTION to "Claude subscription", AuthMethod.API_KEY to "Claude API key")

        /** Claude's name among the engines connected. */
        const val CLAUDE = "Claude"
    }
}
