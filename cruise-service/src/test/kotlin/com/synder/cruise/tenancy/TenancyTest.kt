package com.synder.cruise.tenancy

import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class TenancyTest {
    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
    private val globex = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex")

    private fun tenancy(live: List<Tenant> = emptyList()) = Tenancy({ live }, { id -> live.firstOrNull { it.projectId == id } })

    /** No project stands in for a missing one: not the seed project's, nor any other. */
    @Test
    fun `work with no tenant set runs as no project, and work with one as its project`() {
        val tenancy = tenancy()

        assertThat(tenancy.current()).isNull()
        assertThat(tenancy.currentProjectId()).isEqualTo(Tenant.NO_PROJECT)
        assertThat(TenantContext.run(acme) { tenancy.currentProjectId() }).isEqualTo(acme.projectId)
    }

    @Test
    fun `nobody is no tenant`() {
        val tenancy = tenancy()

        assertThat(TenantContext.runAsNobody { tenancy.current() }).isNull()
        assertThat(TenantContext.runAsNobody { tenancy.currentProjectId() }).isEqualTo(Tenant.NO_PROJECT)
    }

    @Test
    fun `every active project gets its turn as itself, and one failing does not stop the rest`() {
        val seen = mutableListOf<Tenant?>()

        tenancy(live = listOf(acme, globex)).forEachActiveProject("test pass") { tenant ->
            seen += TenantContext.get()
            if (tenant == acme) error("acme's Jira is down")
        }

        assertThat(seen).containsExactly(acme, globex)
        assertThat(TenantContext.get()).isNull()
    }

    @Test
    fun `a project archived while an earlier one had its turn is skipped`() {
        var live = listOf(acme, globex)
        val seen = mutableListOf<Tenant>()

        Tenancy({ live }, { null }).forEachActiveProject("test pass") { tenant ->
            seen += tenant
            live = listOf(acme)
        }

        assertThat(seen).containsExactly(acme)
    }

    @Test
    fun `given the projects directly, the overload for a caller that lists them itself isolates a failure just the same`() {
        val seen = mutableListOf<Tenant?>()

        tenancy().forEachActiveProject("test pass", listOf(acme, globex)) { tenant ->
            seen += TenantContext.get()
            if (tenant == acme) error("acme's Jira is down")
        }

        assertThat(seen).containsExactly(acme, globex)
        assertThat(TenantContext.get()).isNull()
    }

    @Test
    fun `liveProjects lets a listing failure through, unlike forEachActiveProject`() {
        val broken = Tenancy({ error("the project repository is down") }, { null })

        assertThatThrownBy { broken.liveProjects() }.hasMessage("the project repository is down")
        // The one-shot overload still swallows it, logs it, and simply visits no project.
        val seen = mutableListOf<Tenant?>()
        broken.forEachActiveProject("test pass") { seen += TenantContext.get() }
        assertThat(seen).isEmpty()
    }

    @Test
    fun `the platform reads as the root tenant`() {
        assertThat(tenancy().asPlatform { TenantContext.get() }).isEqualTo(Tenant.PLATFORM)
    }

    @Test
    fun `a project's tenant is known only while it is live`() {
        val live = tenancy(live = listOf(acme))

        assertThat(live.tenantOf(acme.projectId!!)).isEqualTo(acme)
        assertThat(live.tenantOf(globex.projectId!!)).isNull()
    }
}
