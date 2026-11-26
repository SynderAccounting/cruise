package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.dto.ProjectMatch
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.service.ProjectStanding
import com.synder.cruise.tenancy.service.TenantAccessService
import java.util.UUID
import org.springframework.stereotype.Service

/**
 * Which of a person's projects hold a task or a chat: what a link from before projects had addresses —
 * `/delivery/{KEY}` in a Slack DM or a bookmark, `/chat/{id}` — needs to find its project.
 *
 * Only the projects the person reaches are searched, each in a session of its own opened as that project, so Hibernate's
 * tenant filter answers for it: one statement a project. Never inside a transaction — a session keeps the tenant it was
 * opened with, and a tenant changed inside one would read the same project every time ([TenantContext]).
 */
@Service
class ProjectLocatorService(
    private val tenantAccessService: TenantAccessService,
    private val tasks: DeliveryTaskRepository,
    private val chats: ChatVisibility,
) {
    /** The projects of [email]'s that hold task [issueKey], oldest first. */
    fun withTask(
        email: String,
        issueKey: String,
    ): List<ProjectMatch> = holding(email) { tasks.existsByIssueKey(issueKey) }

    /**
     * The projects of [email]'s that hold chat [chatId] where they may see it, with the roles they hold in that
     * project — never the request's, which are another project's, maybe another organization's: a standalone chat is its
     * author's and the managers' alone ([ChatVisibility]), so anyone else finds nothing.
     */
    fun withChat(
        email: String,
        chatId: UUID,
    ): List<ProjectMatch> = holding(email) { standing -> chats.isVisible(chatId, email, standing.roles) }

    /**
     * The projects [email] reaches in the ACTIVE organizations of theirs, where [holds] — asked as each project in turn, with
     * the person's standing there — answers true: oldest membership first, each organization's projects oldest first.
     */
    private fun holding(
        email: String,
        holds: (ProjectStanding) -> Boolean,
    ): List<ProjectMatch> =
        tenantAccessService
            .membershipsOf(email)
            .filter { it.organization.status == OrganizationStatus.ACTIVE }
            .flatMap { membership -> membership.projects.map { ProjectStanding(membership, it) } }
            .filter { standing ->
                val project = standing.access.project
                TenantContext.run(Tenant(project.orgId, project.id, project.storageKey)) { holds(standing) }
            }.map { standing ->
                val organization = standing.membership.organization
                val project = standing.access.project
                ProjectMatch(
                    id = project.id.toString(),
                    key = project.key,
                    name = project.name,
                    organizationId = organization.id.toString(),
                    organizationSlug = organization.slug,
                    organizationName = organization.name,
                )
            }
}
