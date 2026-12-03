package com.synder.cruise.tenancy

import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The tenant work runs as, and the ways to set it for work nobody sets it for: the platform's own reads ([asPlatform])
 * and the background passes ([forEachActiveProject]).
 *
 * Work that runs with no tenant set sees no project's data and can insert none: no project stands in for a missing one.
 * [MissingTenantInspector] reports every such statement, a path to give a tenant. Work that runs as nobody
 * ([TenantContext.runAsNobody]) — a signed-in person's request outside any organization — has no tenant either, by choice.
 */
@Component
class Tenancy(
    private val liveTenants: () -> List<Tenant>,
    private val projectTenant: (UUID) -> Tenant?,
) : TenantSource {
    /** The one Spring uses; the lambda constructor above is what unit tests hand fixed tenants to. */
    @Autowired
    constructor(
        projects: ProjectRepository,
        organizations: OrganizationRepository,
    ) : this(
        liveTenants = { projects.findLive(OrganizationStatus.ACTIVE).map { Tenant(it.orgId, it.id, it.storageKey) } },
        projectTenant = { id ->
            projects
                .findById(id)
                .orElse(null)
                ?.takeIf { it.archivedAt == null }
                ?.takeIf { organizations.findById(it.orgId).orElse(null)?.status == OrganizationStatus.ACTIVE }
                ?.let { Tenant(it.orgId, it.id, it.storageKey) }
        },
    )

    override fun current(): Tenant? = TenantContext.get()

    /** The project work on this thread belongs to — [Tenant.NO_PROJECT] when there is none. */
    fun currentProjectId(): UUID = current()?.projectId ?: Tenant.NO_PROJECT

    /**
     * [block] reading across every project: the platform's own counts, an agent's token found before its project is. For
     * reads, and for updates of rows that exist already. An insert of a project's row under it fails on the foreign key
     * unless the row's `projectId` is set explicitly: Hibernate fills a missing one with the platform's id, which no project
     * has. Like any tenant, it must be set before the session opens ([TenantSessionGuard]).
     */
    fun <T> asPlatform(block: () -> T): T = TenantContext.run(Tenant.PLATFORM, block)

    /** The tenant of project [projectId] while it is not archived and its organization is ACTIVE; null otherwise. */
    fun tenantOf(projectId: UUID): Tenant? = projectTenant(projectId)

    /**
     * The live projects of every ACTIVE organization, listed fresh — unlike [forEachActiveProject], a failure here is not
     * caught. For [TenantStartup], which lists them once for the whole startup and fails to start, as it always did,
     * when that one listing fails.
     */
    fun liveProjects(): List<Tenant> = liveTenants()

    /**
     * Runs [block] once per live project of every ACTIVE organization, each time as that project, each outside any
     * transaction of the caller's, in the order [order] gives the oldest-first list (the queue's turns). A project that fails
     * is logged and the next one goes on: one customer's Jira being down must not stop another's queue.
     *
     * An earlier project's turn can take minutes, so each project is looked for again among the live ones just before its
     * own — one statement — and skipped when it was archived, or its organization stopped being ACTIVE, since the list was read.
     */
    fun forEachActiveProject(
        work: String,
        order: (List<Tenant>) -> List<Tenant> = { it },
        block: (Tenant) -> Unit,
    ) {
        val tenants =
            try {
                liveTenants()
            } catch (e: Exception) {
                logger.warn(e) { "$work: could not list the projects: ${e.message}" }
                return
            }
        forEachActiveProject(work, order(tenants)) { tenant ->
            if (isLive(tenant)) {
                block(tenant)
            } else {
                logger.debug { "$work: skipped project ${tenant.projectId}, no longer live" }
            }
        }
    }

    /** Whether [tenant]'s project is live still — not archived, of an ACTIVE organization — looked for now, in one statement. */
    fun isLive(tenant: Tenant): Boolean = liveTenants().any { it.projectId == tenant.projectId }

    /**
     * [block] once per project in [tenants], each as that project — for a caller ([TenantStartup]) that already has the
     * list, typically from one call to [liveProjects] shared across several passes. A project that fails is logged and the
     * next one goes on, exactly as the overload above that lists the projects itself.
     */
    fun forEachActiveProject(
        work: String,
        tenants: List<Tenant>,
        block: (Tenant) -> Unit,
    ) {
        for (tenant in tenants) {
            try {
                TenantContext.run(tenant) { block(tenant) }
            } catch (e: Exception) {
                logger.warn(e) { "$work failed for project ${tenant.projectId}: ${e.message}" }
            }
        }
    }
}
