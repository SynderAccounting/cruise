package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.AdminAgentCounts
import com.synder.cruise.security.dto.AdminConnection
import com.synder.cruise.security.dto.AdminConnections
import com.synder.cruise.security.dto.AdminOrganizationDetail
import com.synder.cruise.security.dto.AdminOrganizationPeople
import com.synder.cruise.security.dto.AdminOrganizationProject
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import java.util.UUID
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * One organization as its platform admin page shows it: metadata only — its row as the list
 * shows it, who changed its status last, its people and agents counted, whether each connection is set, the integrations the
 * platform may restrict and whether it is allowed each ([OrganizationIntegrationsService]), the session slots it holds on this
 * server now beside its own limit and the server's ([AgentSessionManager]), and its projects.
 *
 * It names the organization explicitly and reads tables no tenant filters — organizations, projects, their members and
 * accounts, invitations, settings rows by organization — and counts the agents in one native statement that names the
 * organization: a platform admin's request runs as nobody. A connection's presence is a row with a non-empty value, read as
 * stored: never decrypted, never a value answered, nothing called out to.
 */
@Service
class AdminOrganizationDetailsService(
    private val organizationAdministrationService: OrganizationAdministrationService,
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
    private val members: OrgMemberRepository,
    private val users: UserRepository,
    private val invitations: OrgInvitationRepository,
    private val agents: DeliveryAgentRepository,
    private val settings: SettingsRepository,
    private val organizationIntegrationsService: OrganizationIntegrationsService,
    /** The session slots it holds on this server now, and the server's own limit. */
    private val sessions: AgentSessionManager,
) {
    /** Organization [id]'s page; an unknown one is not found (404). */
    @Transactional(readOnly = true)
    fun of(id: UUID): AdminOrganizationDetail {
        val organization = organizations.findById(id).orElse(null) ?: throw NotFoundException("Organization not found: $id")
        val row = organizationAdministrationService.row(id)
        val own = projects.findByOrgIdOrderByCreatedAtAsc(id)
        val people = members.findByOrgId(id)
        val named =
            (
                people.map { it.userId } + listOfNotNull(organization.statusChangedBy) + own.mapNotNull { it.createdBy } +
                    own.mapNotNull { it.archivedBy }
            ).distinct()
        val accounts = if (named.isEmpty()) emptyMap() else users.findAllById(named).associateBy { it.id!! }
        val counted = agents.countByStatusInOrganization(id).associate { it.status to it.agents.toInt() }
        return AdminOrganizationDetail(
            id = row.id,
            name = row.name,
            website = row.website,
            status = row.status,
            statusReason = row.statusReason,
            statusChangedAt = row.statusChangedAt,
            statusChangedBy = organization.statusChangedBy?.let { accounts[it]?.email },
            localSessions = row.localSessions,
            qaEnabled = row.qaEnabled,
            outboundExempt = row.outboundExempt,
            engineSubscriptions = row.engineSubscriptions,
            sessionLimit = row.sessionLimit,
            platformSessionLimit = sessions.sessionLimit(),
            sessionsInUse = sessions.activeSessionCount(id),
            firstProject = row.firstProject,
            members = row.members,
            managers = row.managers,
            createdAt = row.createdAt,
            createdBy = row.createdBy,
            people =
                AdminOrganizationPeople(
                    members = people.size,
                    disabled = people.count { accounts[it.userId]?.enabled == false },
                    managers = row.managers,
                    invitationsPending = invitations.countOpen(id, Instant.now()).toInt(),
                ),
            agents =
                AdminAgentCounts(
                    active = counted[AgentStatus.ACTIVE.name] ?: 0,
                    disabled = counted.filterKeys { it != AgentStatus.ACTIVE.name }.values.sum(),
                ),
            connections = connections(id, own.filter { it.archivedAt == null }),
            integrations = organizationIntegrationsService.of(id),
            projects =
                own
                    .sortedWith(compareBy<Project> { it.archivedAt != null }.thenBy { it.createdAt })
                    .map { projectOf(it, accounts) },
        )
    }

    /**
     * Whether each connection is set for organization [orgId] — a non-empty row of every key it needs on its own level — and in
     * how many of its [live] projects a row of their own sets it: every key set for the project, one at least by its own row.
     * Claude's is set by either of its credentials, the subscription's token or the API key; Jira's by its token's keys or by
     * its connection through Atlassian.
     */
    private fun connections(
        orgId: UUID,
        live: List<Project>,
    ): AdminConnections {
        val rows = settings.findAllByOrgId(orgId).filter { it.value.isNotBlank() }
        val organizationKeys = rows.filter { it.projectId == null }.map { it.key }.toSet()
        val projectKeys = rows.filter { it.projectId != null }.groupBy({ it.projectId!! }, { it.key }).mapValues { it.value.toSet() }

        fun presence(keys: List<String>): AdminConnection =
            AdminConnection(
                organization = organizationKeys.containsAll(keys),
                projects =
                    live.count { project ->
                        val own = projectKeys[project.id].orEmpty()
                        keys.any { it in own } && keys.all { it in own || it in organizationKeys }
                    },
            )

        // Claude is set by either credential: its subscription's token or its API key, whichever its method needs.
        fun eitherOf(keys: List<String>): AdminConnection =
            AdminConnection(
                organization = keys.any { it in organizationKeys },
                projects = live.count { project -> keys.any { it in projectKeys[project.id].orEmpty() } },
            )
        return AdminConnections(
            // Jira is set by its token's keys, or by Connect with Atlassian, which is the organization's alone.
            jira = presence(JIRA).let { it.copy(organization = it.organization || IntegrationKeys.JIRA_OAUTH in organizationKeys) },
            github = presence(GITHUB),
            slack = presence(SLACK),
            claude = eitherOf(CLAUDE),
        )
    }

    private fun projectOf(
        project: Project,
        accounts: Map<UUID, User>,
    ) = AdminOrganizationProject(
        id = project.id.toString(),
        key = project.key,
        name = project.name,
        createdAt = project.createdAt,
        createdBy = project.createdBy?.let { accounts[it]?.email },
        archivedAt = project.archivedAt,
        archivedBy = project.archivedBy?.let { accounts[it]?.email },
        deletable = project.archivedAt != null && project.storageKey.isNotEmpty(),
    )

    private companion object {
        /** The keys each connection needs (integration/IntegrationKeys): all of them set, or it is not. */
        val JIRA = listOf(IntegrationKeys.JIRA_URL, IntegrationKeys.JIRA_EMAIL, IntegrationKeys.JIRA_TOKEN)
        val GITHUB = listOf(IntegrationKeys.GITHUB_TOKEN, DeliverySettingKeys.GITHUB_ORG)
        val SLACK = listOf(IntegrationKeys.SLACK_TOKEN, IntegrationKeys.SLACK_SIGNING_SECRET)

        /** Claude's credentials, of which one is enough: the subscription's token, or the Anthropic API key. */
        val CLAUDE = listOf(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, IntegrationKeys.ANTHROPIC_API_KEY)
    }
}
