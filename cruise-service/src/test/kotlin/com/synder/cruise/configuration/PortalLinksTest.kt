package com.synder.cruise.configuration

import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.Optional
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * The links the server writes to the portal's pages: under the project's organization and its own address, else the old one
 * the UI redirects.
 */
class PortalLinksTest {
    private val backend = ProjectAddress("acme", "backend")
    private val links = PortalLinks("https://cruise.example.com/") { backend }

    @Test
    fun `a task's card and list live under their organization's and their project's address`() {
        assertThat(links.taskPath(backend, "ACME-1")).isEqualTo("/o/acme/p/backend/delivery/ACME-1")
        assertThat(links.taskPath(backend, "ACME-1", tab = "chat")).isEqualTo("/o/acme/p/backend/delivery/ACME-1?tab=chat")
        assertThat(links.listPath(backend)).isEqualTo("/o/acme/p/backend/delivery")
        assertThat(links.taskUrl(backend, "ACME-1")).isEqualTo("https://cruise.example.com/o/acme/p/backend/delivery/ACME-1")
    }

    @Test
    fun `with no project known a link is the old address, which the UI sends to the task's project`() {
        assertThat(links.taskPath(null, "ACME-1")).isEqualTo("/delivery/ACME-1")
        assertThat(links.listPath(null)).isEqualTo("/delivery")
        assertThat(links.taskUrl(null, "ACME-1")).isEqualTo("https://cruise.example.com/delivery/ACME-1")
    }

    @Test
    fun `a portal that does not know its own address writes no full link`() {
        assertThat(PortalLinks(" ") { backend }.taskUrl(backend, "ACME-1")).isNull()
    }

    @Test
    fun `a part of a path is written as one segment, whatever it holds`() {
        assertThat(links.taskPath(ProjectAddress("acme ltd", "odd key"), "ACME-1/2")).isEqualTo("/o/acme%20ltd/p/odd%20key/delivery/ACME-1%2F2")
    }

    @Test
    fun `the project is the tenant's, read by its id with its organization, and a failure to read it names no project`() {
        val projects = mock(ProjectRepository::class.java)
        val organizations = mock(OrganizationRepository::class.java)
        val main = Project(orgId = SeedTenancy.ORG_ID, key = "main", name = "Main", storageKey = "seed-main")
        val seed = Organization(slug = "seed-org", name = "Seed", status = OrganizationStatus.ACTIVE)
        `when`(projects.findById(SeedTenancy.PROJECT_ID)).thenReturn(Optional.of(main))
        `when`(organizations.findById(SeedTenancy.ORG_ID)).thenReturn(Optional.of(seed))

        val links = PortalLinks("https://cruise.example.com", TestTenancy.single(), projects, organizations)
        assertThat(TenantContext.run(TestTenancy.SEED) { links.projectAddress() }).isEqualTo(ProjectAddress("seed-org", "main"))
        assertThat(links.projectAddress()).describedAs("no tenant set: no project").isNull()
        assertThat(PortalLinks("https://cruise.example.com") { error("the database is down") }.projectAddress()).isNull()
    }

    @Test
    fun `a project whose organization cannot be found names no project`() {
        val projects = mock(ProjectRepository::class.java)
        val organizations = mock(OrganizationRepository::class.java)
        `when`(projects.findById(SeedTenancy.PROJECT_ID))
            .thenReturn(Optional.of(Project(orgId = SeedTenancy.ORG_ID, key = "main", name = "Main", storageKey = "seed-main")))
        `when`(organizations.findById(SeedTenancy.ORG_ID)).thenReturn(Optional.empty())

        val links = PortalLinks("https://cruise.example.com", TestTenancy.single(), projects, organizations)

        assertThat(TenantContext.run(TestTenancy.SEED) { links.taskUrl(links.projectAddress(), "ACME-1") })
            .isEqualTo("https://cruise.example.com/delivery/ACME-1")
    }
}
