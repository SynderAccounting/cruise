package com.synder.cruise.tenancy

import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ProjectTenantIdentifierResolverTest {
    private val resolver = ProjectTenantIdentifierResolver()
    private val acme = Tenant(orgId = UUID.randomUUID(), projectId = UUID.randomUUID(), storageKey = "acme-web")

    @Test
    fun `a tenant with a project opens its project`() {
        assertThat(TenantContext.run(acme) { resolver.resolveCurrentTenantIdentifier() }).isEqualTo(acme.projectId)
    }

    @Test
    fun `a tenant with no project opens no project`() {
        val organizationOnly = Tenant(orgId = acme.orgId, projectId = null)

        assertThat(TenantContext.run(organizationOnly) { resolver.resolveCurrentTenantIdentifier() }).isEqualTo(Tenant.NO_PROJECT)
    }

    /** No project stands in for a missing one: not the seed project's, nor any other. */
    @Test
    fun `with no tenant set, no project`() {
        assertThat(resolver.resolveCurrentTenantIdentifier()).isEqualTo(Tenant.NO_PROJECT)
    }

    /** A signed-in person in no organization runs as nobody. */
    @Test
    fun `nobody opens no project`() {
        assertThat(TenantContext.runAsNobody { resolver.resolveCurrentTenantIdentifier() }).isEqualTo(Tenant.NO_PROJECT)
    }

    @Test
    fun `only the platform's id is the root`() {
        assertThat(TenantContext.run(Tenant.PLATFORM) { resolver.resolveCurrentTenantIdentifier() }).isEqualTo(Tenant.PLATFORM.projectId)
        assertThat(resolver.isRoot(Tenant.PLATFORM.projectId!!)).isTrue()
        listOf(SeedTenancy.PROJECT_ID, Tenant.NO_PROJECT, acme.projectId!!).forEach { id ->
            assertThat(resolver.isRoot(id)).describedAs("isRoot($id)").isFalse()
        }
    }
}
