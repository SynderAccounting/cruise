package com.synder.cruise.settings.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** Which settings rows a tenant sees and which one it reads — one rule for both ([SettingsLookup]). */
class SettingsLookupTest {
    private val acme = UUID.randomUUID()
    private val globex = UUID.randomUUID()
    private val acmeWeb = Tenant(acme, UUID.randomUUID(), "acme-web")
    private val acmeApi = Tenant(acme, UUID.randomUUID(), "acme-api")
    private val globexWeb = Tenant(globex, UUID.randomUUID(), "globex-web")

    private val repository = mock(SettingsRepository::class.java)

    private fun row(
        key: String,
        value: String,
        orgId: UUID? = null,
        projectId: UUID? = null,
    ) = SettingsEntry(key = key, value = value, category = SettingsCategory.DELIVERY_SETTING, orgId = orgId, projectId = projectId)

    private fun platform(key: String = BRANCH) = row(key, "platform")

    private fun organization(
        of: Tenant,
        key: String = BRANCH,
    ) = row(key, "organization of ${of.storageKey}", of.orgId)

    private fun project(
        of: Tenant,
        key: String = BRANCH,
    ) = row(key, "project ${of.storageKey}", of.orgId, of.projectId)

    private fun lookup(
        tenant: Tenant?,
        warnings: MutableList<String> = mutableListOf(),
    ) = SettingsLookup(repository, { tenant }) { warnings += it }

    @Test
    fun `a project's row wins over its organization's, which wins over the platform's`() {
        val rows = listOf(platform(), organization(acmeWeb), project(acmeWeb))

        assertThat(SettingsLookup.pick(rows, acmeWeb)?.value).isEqualTo("project acme-web")
        assertThat(SettingsLookup.pick(rows.reversed(), acmeWeb)?.value).isEqualTo("project acme-web")
        assertThat(SettingsLookup.pick(rows.take(2), acmeWeb)?.value).isEqualTo("organization of acme-web")
        assertThat(SettingsLookup.pick(rows.take(1), acmeWeb)?.value).isEqualTo("platform")
        assertThat(SettingsLookup.pick(emptyList(), acmeWeb)).isNull()
    }

    @Test
    fun `another project's and another organization's rows are neither seen nor read`() {
        val rows = listOf(project(acmeApi), organization(globexWeb), project(globexWeb), platform())

        assertThat(lookup(acmeWeb).visibleTo(rows)).containsExactly(rows[3])
        assertThat(SettingsLookup.pick(rows, acmeWeb)?.value).isEqualTo("platform")
        assertThat(lookup(acmeApi).visibleTo(rows)).containsExactly(rows[0], rows[3])
        assertThat(SettingsLookup.pick(rows, globexWeb)?.value).isEqualTo("project globex-web")
    }

    @Test
    fun `a project row whose organization is not the tenant's is ignored`() {
        val stray = row(BRANCH, "stray", orgId = globex, projectId = acmeWeb.projectId)

        assertThat(lookup(acmeWeb).visibleTo(listOf(stray))).isEmpty()
        assertThat(SettingsLookup.pick(listOf(stray, platform()), acmeWeb)?.value).isEqualTo("platform")
    }

    @Test
    fun `a tenant with an organization and no project sees its organization's rows and the platform's`() {
        val acmeAlone = Tenant(acme, projectId = null)
        val rows = listOf(platform(), organization(acmeWeb), project(acmeWeb), organization(globexWeb))

        assertThat(lookup(acmeAlone).visibleTo(rows)).containsExactly(rows[0], rows[1])
        assertThat(SettingsLookup.pick(rows, acmeAlone)?.value).isEqualTo("organization of acme-web")
    }

    @Test
    fun `the platform's own reads see the platform's rows only`() {
        val rows = listOf(platform(), organization(acmeWeb), project(acmeWeb))
        `when`(repository.findAllByKey(BRANCH)).thenReturn(rows)
        val asPlatform = lookup(Tenant.PLATFORM)

        assertThat(asPlatform.tenant()).isNull()
        assertThat(asPlatform.visibleTo(rows)).containsExactly(rows[0])
        assertThat(asPlatform.effective(BRANCH)?.value).isEqualTo("platform")
    }

    @Test
    fun `a server's setting is read from its platform row, whatever rows a project or an organization has of it`() {
        val key = DeliverySettingKeys.CLAUDE_BINARY
        val rows = listOf(project(acmeWeb, key), organization(acmeWeb, key), platform(key))
        `when`(repository.findAllByKey(key)).thenReturn(rows)

        assertThat(lookup(acmeWeb).effective(key)?.value).isEqualTo("platform")
        assertThat(SettingsLookup.pick(rows, acmeWeb)?.value).isEqualTo("platform")
        assertThat(SettingsLookup.pick(rows.take(2), acmeWeb)).describedAs("no platform row: nothing applies").isNull()
        assertThat(lookup(acmeWeb).visibleTo(rows)).containsExactly(rows[2])
        assertThat(lookup(acmeWeb).cacheKey(key)).describedAs("one cached value for every tenant").isEqualTo(lookup(globexWeb).cacheKey(key))
    }

    @Test
    fun `a project's setting read with no tenant is reported once per caller, a server's setting or a tenant's read never`() {
        `when`(repository.findAllByKey(BRANCH)).thenReturn(listOf(platform()))
        `when`(repository.findAllByKey(DeliverySettingKeys.CLAUDE_BINARY)).thenReturn(listOf(platform(DeliverySettingKeys.CLAUDE_BINARY)))
        val warnings = mutableListOf<String>()
        val noTenant = lookup(null, warnings)

        repeat(2) { fromTheQueue(noTenant) }
        fromTheJanitor(noTenant)
        assertThat(noTenant.effective(DeliverySettingKeys.CLAUDE_BINARY)?.value).isEqualTo("platform")

        assertThat(warnings).hasSize(2)
        assertThat(warnings[0]).contains("Setting $BRANCH,").contains("from SettingsLookupTest.fromTheQueue <- ")
        assertThat(warnings[0]).endsWith("only the platform's rows apply then, so it read the platform's value or the default in code")
        assertThat(warnings[1]).contains("from SettingsLookupTest.fromTheJanitor <- ")

        val withTenant = mutableListOf<String>()
        TenantContext.run(acmeWeb) { lookup(acmeWeb, withTenant).effective(BRANCH) }
        assertThat(withTenant).isEmpty()
    }

    /** No project stands in for a missing tenant: a read nobody gave one sees the platform's rows — not the seed project's — and is reported. */
    @Test
    fun `through the portal's tenancy, a project's setting read with no tenant set reads no project's row, and is reported`() {
        val seed = row(BRANCH, "seed-branch", SeedTenancy.ORG_ID, SeedTenancy.PROJECT_ID)
        `when`(repository.findAllByKey(BRANCH)).thenReturn(listOf(platform(), seed, project(acmeWeb)))
        val warnings = mutableListOf<String>()
        val portal = SettingsLookup(repository, TestTenancy.single()) { warnings += it }

        val read = List(2) { fromTheQueue(portal)?.value } + fromTheJanitor(portal)?.value
        assertThat(TenantContext.run(acmeWeb) { portal.effective(BRANCH) }?.value).isEqualTo("project acme-web")
        assertThat(TenantContext.run(TestTenancy.SEED) { portal.effective(BRANCH) }?.value).isEqualTo("seed-branch")

        assertThat(read).containsOnly("platform")
        assertThat(warnings).hasSize(2)
        assertThat(warnings[0]).startsWith("Setting $BRANCH,").contains("from SettingsLookupTest.fromTheQueue <- ")
        assertThat(warnings[0]).endsWith("only the platform's rows apply then, so it read the platform's value or the default in code")
        assertThat(warnings[1]).contains("from SettingsLookupTest.fromTheJanitor <- ")
    }

    /** Nobody — a signed-in person in no organization — has no tenant by choice: the platform's rows, and no report. */
    @Test
    fun `a project's setting read as nobody sees the platform's rows only and is not reported`() {
        val seed = row(BRANCH, "seed-branch", SeedTenancy.ORG_ID, SeedTenancy.PROJECT_ID)
        `when`(repository.findAllByKey(BRANCH)).thenReturn(listOf(platform(), seed))
        val warnings = mutableListOf<String>()
        val portal = SettingsLookup(repository, TestTenancy.single()) { warnings += it }

        val read = TenantContext.runAsNobody { portal.effective(BRANCH) }

        assertThat(read?.value).isEqualTo("platform")
        assertThat(warnings).isEmpty()
    }

    @Test
    fun `a read through the resolver is reported once, naming who asked the resolver rather than the resolver`() {
        `when`(repository.findAllByKey(BRANCH)).thenReturn(listOf(platform()))
        val warnings = mutableListOf<String>()
        val resolver = DeliverySettingsResolver(lookup(Tenant.PLATFORM, warnings))

        repeat(3) { assertThat(resolver.getString(BRANCH, "main")).isEqualTo("platform") }

        val warning = warnings.single()
        assertThat(warning).contains("from SettingsLookupTest.")
        assertThat(warning).doesNotContain("DeliverySettingsResolver").doesNotContain("SettingsLookup.")
    }

    private fun fromTheQueue(lookup: SettingsLookup) = lookup.effective(BRANCH)

    private fun fromTheJanitor(lookup: SettingsLookup) = lookup.effective(BRANCH)

    private companion object {
        const val BRANCH = DeliverySettingKeys.BASE_BRANCH
    }
}
