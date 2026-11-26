package com.synder.cruise.tenancy

import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository

/**
 * Acme with two projects (web, api) and Globex with one (web), for integration tests. [name] keeps
 * slugs and directories apart between test classes. [close] deletes both organizations; the database deletes every row
 * of their projects with them.
 */
class TenancyFixture(
    private val organizations: OrganizationRepository,
    projects: ProjectRepository,
    name: String,
) : AutoCloseable {
    val acme: Organization = organizations.save(Organization(slug = "acme-$name", name = "Acme", status = OrganizationStatus.ACTIVE))
    val globex: Organization = organizations.save(Organization(slug = "globex-$name", name = "Globex", status = OrganizationStatus.ACTIVE))
    val acmeWeb: Tenant = tenantOf(projects.save(Project(orgId = acme.id!!, key = "web", name = "Web", storageKey = "acme-$name-web")))
    val acmeApi: Tenant = tenantOf(projects.save(Project(orgId = acme.id!!, key = "api", name = "API", storageKey = "acme-$name-api")))
    val globexWeb: Tenant = tenantOf(projects.save(Project(orgId = globex.id!!, key = "web", name = "Web", storageKey = "globex-$name-web")))

    override fun close() {
        organizations.deleteById(acme.id!!)
        organizations.deleteById(globex.id!!)
    }

    private fun tenantOf(project: Project) = Tenant(project.orgId, project.id, project.storageKey)
}
