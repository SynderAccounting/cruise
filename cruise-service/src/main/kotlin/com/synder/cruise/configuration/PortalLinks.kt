package com.synder.cruise.configuration

import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.nio.charset.StandardCharsets
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.util.UriUtils

private val logger = KotlinLogging.logger {}

/**
 * The portal's pages as the server writes links to them, where nobody can ask the portal first: a Slack DM, a snapshot's
 * ticket.md, a GitHub or Jira comment, the chat's "Create task" answer. A project's pages live under its
 * organization's and its own address — `/o/{orgSlug}/p/{projectKey}/delivery/{issueKey}` — since a key is unique within
 * an organization only, and a person may belong to several. With no project known the old address is written,
 * `/delivery/{issueKey}`, which the UI redirects to the project that has the task.
 */
@Component
class PortalLinks(
    /** The portal's own address (FRONTEND_URL); blank when it is not set, and then no full address is written. */
    frontendUrl: String,
    /** The address of the project work runs in now; null when there is none. */
    private val currentProject: () -> ProjectAddress?,
) {
    /**
     * The one Spring uses: the project is the tenant's ([Tenancy.current]), read by its id, then its organization — two
     * reads by primary key; the lambda constructor is the unit tests'.
     */
    @Autowired
    constructor(
        @Value("\${app.frontend-url:}") frontendUrl: String,
        tenancy: Tenancy,
        projects: ProjectRepository,
        organizations: OrganizationRepository,
    ) : this(frontendUrl, {
        tenancy.current()?.projectId?.let { id -> projects.findById(id).orElse(null) }?.let { project ->
            organizations.findById(project.orgId).orElse(null)?.let { ProjectAddress(it.slug, project.key) }
        }
    })

    private val base = frontendUrl.trim().trimEnd('/')

    /**
     * The address of the project work runs in now, for the links it writes; null when there is none — or when it cannot be
     * read, which must not fail what writes the link: the old address still leads to the task.
     */
    fun projectAddress(): ProjectAddress? =
        try {
            currentProject()
        } catch (e: Exception) {
            logger.warn(e) { "The current project's address could not be read, so a link names no project: ${e.message}" }
            null
        }

    /** The path of the task list of the project at [address]; the old `/delivery` when none is known. */
    fun listPath(address: ProjectAddress?): String = (address?.let { "/o/${segment(it.orgSlug)}/p/${segment(it.projectKey)}" } ?: "") + "/delivery"

    /** The path of task [issueKey]'s card in the project at [address], on its tab [tab] when one is named. */
    fun taskPath(
        address: ProjectAddress?,
        issueKey: String,
        tab: String? = null,
    ): String = "${listPath(address)}/${segment(issueKey)}" + (tab?.let { "?tab=${UriUtils.encodeQueryParam(it, StandardCharsets.UTF_8)}" } ?: "")

    /** The full address of task [issueKey]'s card in the project at [address]; null when the portal does not know its own. */
    fun taskUrl(
        address: ProjectAddress?,
        issueKey: String,
    ): String? = base.takeIf { it.isNotEmpty() }?.let { it + taskPath(address, issueKey) }

    private fun segment(value: String): String = UriUtils.encodePathSegment(value, StandardCharsets.UTF_8)
}
