package com.synder.cruise.settings

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.service.QaNotAvailable
import com.synder.cruise.integration.Integration
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.domain.OrgIntegration
import com.synder.cruise.integration.repository.OrgIntegrationRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.domain.SettingFeature
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsCatalog
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.dto.MASKED_VALUE
import com.synder.cruise.settings.dto.SettingChange
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.dto.SettingSource
import com.synder.cruise.settings.dto.SettingsResponse
import com.synder.cruise.settings.dto.SettingsView
import com.synder.cruise.settings.dto.SettingsViewEntry
import com.synder.cruise.settings.dto.UpdateSettingsRequest
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.NotAServerSetting
import com.synder.cruise.settings.service.SettingWrites
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.settings.service.SettingsViewService
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.fail
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/** A key no catalog knows: the test adds a platform row of it, and deletes it again. */
private const val UNKNOWN = "x.settings-pages-unknown"

/**
 * The owner's condition on the settings pages: every key is on exactly one page — project settings,
 * organization settings or the server's, the page of its level — and a page shows the row the portal reads. The seed organization
 * and the seed project as the migrations left them, Acme (web, api) and Globex (web) from [TenancyFixture].
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class SettingsPagesIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var settingsViewService: SettingsViewService

    @Autowired lateinit var writes: SettingWrites

    @Autowired lateinit var settingsService: SettingsService

    @Autowired lateinit var repository: SettingsRepository

    @Autowired lateinit var lookup: SettingsLookup

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var orgIntegrations: OrgIntegrationRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var transactions: PlatformTransactionManager

    private lateinit var fixture: TenancyFixture
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "settings-pages")
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        repository.deleteAll(repository.findAllByKey(UNKNOWN))
        // The refused QA writes are audited in Acme: gone before Acme is, or they would outlive it with no organization.
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        fixture.close()
    }

    private fun <T> asPerson(
        tenant: Tenant?,
        vararg roles: String,
        block: () -> T,
    ): T {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("boss@acme.example", null, roles.map { SimpleGrantedAuthority("ROLE_$it") })
        return TenantContext.run(tenant, block)
    }

    private fun SettingsView.entry(key: String): SettingsViewEntry = entries.single { it.key == key }

    /** [level]'s page: the server's on the platform admin panel, the others on the settings pages. */
    private fun page(level: SettingLevel): SettingsView =
        if (level ==
            SettingLevel.PLATFORM
        ) {
            settingsViewService.platformView()
        } else {
            settingsViewService.view(level)
        }

    private fun row(
        key: String,
        value: String,
        tenant: Tenant?,
        project: Boolean = true,
        category: SettingsCategory = SettingsCategory.DELIVERY_SETTING,
    ): SettingsEntry =
        repository.save(
            SettingsEntry(
                key = key,
                value = value,
                category = category,
                orgId = tenant?.orgId,
                projectId = tenant?.projectId?.takeIf { project },
            ),
        )

    /** Keys a migration seeds can never be orphaned: whatever the changelogs put in the seed organization or the platform, a page shows. */
    @Test
    fun `every key the migrations seed is in the catalog`() {
        val seeded =
            jdbc.queryForList("SELECT DISTINCT key FROM settings WHERE org_id IS NULL OR org_id = ?", String::class.java, SeedTenancy.ORG_ID)

        assertThat(seeded).isNotEmpty()
        assertThat(SettingsCatalog.entries.map { it.key }).containsAll(seeded.filterNotNull())
    }

    /**
     * As an ADMIN who manages the seed organization, in the seed project — today's team: the three pages hold every key once,
     * as the portal reads it.
     */
    @Test
    fun `every key is on exactly one page, which shows the row the seed project reads`() {
        val pages = asPerson(TestTenancy.SEED, "ADMIN", "MANAGER") { SettingLevel.entries.associateWith(::page) }

        val home = pages.flatMap { (level, page) -> page.entries.filter { it.homeLevel == level }.map { it.key } }
        assertThat(home).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(SettingsCatalog.entries.map { it.key })
        assertThat(pages.getValue(SettingLevel.PROJECT).project?.key).isEqualTo("seed")
        assertThat(pages.getValue(SettingLevel.ORG).organization?.id).isEqualTo(SeedTenancy.ORG_ID)
        TenantContext.run(TestTenancy.SEED) {
            pages.values.flatMap { it.entries }.forEach { entry ->
                val read = lookup.effective(entry.key)
                assertThat(entry.rowId).describedAs(entry.key).isEqualTo(read?.id)
                if (read != null && !entry.encrypted) assertThat(entry.value).describedAs(entry.key).isEqualTo(read.value)
            }
        }
    }

    @Test
    fun `a project page shows the project's own value, else its organization's, and the organization's under an override`() {
        val acme = Tenant(fixture.acme.id!!, null)
        row(IntegrationKeys.JIRA_URL, "https://acme.example", acme, category = SettingsCategory.INTEGRATION_TOKEN)
        row(IntegrationKeys.GITHUB_TOKEN, "acme-token", acme, category = SettingsCategory.INTEGRATION_TOKEN)
        row(IntegrationKeys.JIRA_URL, "https://web.example", fixture.acmeWeb, category = SettingsCategory.INTEGRATION_TOKEN)
        row(DeliverySettingKeys.BASE_BRANCH, "develop", fixture.acmeWeb)

        val web = asPerson(fixture.acmeWeb, "MANAGER") { settingsViewService.view(SettingLevel.PROJECT) }
        val api = asPerson(fixture.acmeApi, "MANAGER") { settingsViewService.view(SettingLevel.PROJECT) }
        val globex = asPerson(fixture.globexWeb, "MANAGER") { settingsViewService.view(SettingLevel.PROJECT) }

        web.entry(IntegrationKeys.JIRA_URL).let {
            assertThat(it.source).isEqualTo(SettingSource.PROJECT)
            assertThat(it.value).isEqualTo("https://web.example")
            assertThat(it.inherited?.value).isEqualTo("https://acme.example")
        }
        web.entry(IntegrationKeys.GITHUB_TOKEN).let {
            assertThat(it.source).isEqualTo(SettingSource.ORG)
            assertThat(it.value).isEqualTo(MASKED_VALUE)
            assertThat(it.hasValue).isTrue()
        }
        assertThat(web.entry(DeliverySettingKeys.BASE_BRANCH).value).isEqualTo("develop")
        web.entry(DeliverySettingKeys.JIRA_PROJECT_KEY).let {
            assertThat(it.source).isEqualTo(SettingSource.DEFAULT)
            assertThat(it.rowId).isNull()
            assertThat(it.hasValue).isFalse()
        }
        assertThat(api.entry(IntegrationKeys.JIRA_URL).let { it.source to it.inherited }).isEqualTo(SettingSource.ORG to null)
        assertThat(api.entry(DeliverySettingKeys.BASE_BRANCH).source).isEqualTo(SettingSource.DEFAULT)
        assertThat(globex.entry(IntegrationKeys.JIRA_URL).source).isEqualTo(SettingSource.DEFAULT)
        assertThat(web.entries.map { it.homeLevel }).doesNotContain(SettingLevel.PLATFORM)
    }

    @Test
    fun `the organization's page names the projects that override a connection`() {
        val acme = Tenant(fixture.acme.id!!, null)
        row(IntegrationKeys.JIRA_URL, "https://acme.example", acme, category = SettingsCategory.INTEGRATION_TOKEN)
        row(IntegrationKeys.JIRA_URL, "https://web.example", fixture.acmeWeb, category = SettingsCategory.INTEGRATION_TOKEN)

        val page = asPerson(fixture.acmeApi, "MANAGER") { settingsViewService.view(SettingLevel.ORG) }

        // Acme has no QA: the Test Server card is not on its page; nor is the data API, which the platform restricts.
        assertThat(page.entries).hasSize(
            SettingsCatalog.of(SettingLevel.ORG).count { it.feature == null && Integration.ofKey(it.key) != Integration.DATA_API },
        )
        assertThat(page.entry(IntegrationKeys.JIRA_URL).value).isEqualTo("https://acme.example")
        assertThat(page.entry(IntegrationKeys.JIRA_URL).overriddenIn.map { it.key }).containsExactly("web")
        assertThat(page.entry(IntegrationKeys.GITHUB_TOKEN).let { it.source to it.overriddenIn }).isEqualTo(SettingSource.DEFAULT to emptyList<Any>())
    }

    /** QA is the seed organization's alone: an organization without it sees no QA setting, and setting one is refused. */
    @Test
    fun `an organization without QA sees no QA setting on its pages, and setting one is refused`() {
        val qaKeys = SettingsCatalog.entries.filter { it.feature == SettingFeature.QA }.map { it.key }
        val (project, organization) =
            asPerson(fixture.acmeWeb, "MANAGER") {
                settingsViewService.view(SettingLevel.PROJECT) to
                    settingsViewService.view(SettingLevel.ORG)
            }

        assertThat(project.entries.map { it.key }).doesNotContainAnyElementsOf(qaKeys)
        assertThat(organization.entries.map { it.key }).doesNotContainAnyElementsOf(qaKeys)
        asPerson(fixture.acmeWeb, "MANAGER") {
            assertThatThrownBy { writes.set(DeliverySettingKeys.QA_HANDOVER_ENABLED, SettingLevel.PROJECT, SettingEntryRequest("false")) }
                .isInstanceOf(QaNotAvailable::class.java)
                .hasMessage("QA is not available for this organization")
            assertThatThrownBy { writes.set(IntegrationKeys.TEST_SERVER_BASE_URL, SettingLevel.ORG, SettingEntryRequest("https://qa.acme.example")) }
                .isInstanceOf(QaNotAvailable::class.java)
            assertThatThrownBy { writes.override(IntegrationKeys.TEST_SERVER_EMAIL, SettingEntryRequest("qa@acme.example")) }
                .isInstanceOf(QaNotAvailable::class.java)
            assertThatThrownBy { writes.reset(IntegrationKeys.TEST_SERVER_EMAIL) }.isInstanceOf(QaNotAvailable::class.java)
        }
        assertThat(qaKeys.flatMap { repository.findAllByKey(it) }.filter { it.orgId == fixture.acme.id }).isEmpty()

        val seed = asPerson(TestTenancy.SEED, "MANAGER") { settingsViewService.view(SettingLevel.PROJECT) }
        assertThat(seed.entries.map { it.key }).describedAs("the seed organization has QA").containsAll(qaKeys)
    }

    @Test
    fun `the server's page is the platform admin panel's, the organization's pages its manager's`() {
        asPerson(fixture.acmeWeb, "MANAGER") {
            assertThatThrownBy { settingsViewService.view(SettingLevel.PLATFORM) }.isInstanceOf(IllegalArgumentException::class.java)
            assertThatThrownBy { settingsViewService.platformView() }.isInstanceOf(AccessDeniedException::class.java)
            listOf(SettingLevel.PROJECT, SettingLevel.ORG).forEach { level ->
                val page = settingsViewService.view(level)
                assertThat(page.entries.map { it.homeLevel }).describedAs(level.name).doesNotContain(SettingLevel.PLATFORM)
                assertThat(page.unknown.map { it.level }).describedAs(level.name).doesNotContain(SettingLevel.PLATFORM)
            }
        }
        asPerson(fixture.acmeWeb, "ADMIN") {
            assertThatThrownBy { settingsViewService.view(SettingLevel.PROJECT) }.isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy { settingsViewService.view(SettingLevel.ORG) }.isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy { settingsViewService.view(SettingLevel.PLATFORM) }.isInstanceOf(IllegalArgumentException::class.java)
            assertThat(settingsViewService.platformView().entries).hasSize(SettingsCatalog.of(SettingLevel.PLATFORM).size)
        }
    }

    @Test
    fun `a page needs its project, or its organization, open`() {
        asPerson(null, "MANAGER") {
            assertThatThrownBy { settingsViewService.view(SettingLevel.PROJECT) }.isInstanceOf(IllegalArgumentException::class.java)
            assertThatThrownBy { settingsViewService.view(SettingLevel.ORG) }.isInstanceOf(IllegalArgumentException::class.java)
        }
        asPerson(Tenant(fixture.acme.id!!, null), "MANAGER") {
            assertThatThrownBy { settingsViewService.view(SettingLevel.PROJECT) }.isInstanceOf(IllegalArgumentException::class.java)
            assertThat(settingsViewService.view(SettingLevel.ORG).organization?.name).isEqualTo("Acme")
        }
    }

    /** "Other settings": an unknown key, or a known one on another level than its own, on its level's page — and edited by id. */
    @Test
    fun `a row the catalog does not place is listed on its level's page, and changed by its id`() {
        val platform = row(UNKNOWN, "p", null)
        val organization = row(UNKNOWN, "o", fixture.acmeWeb, project = false)
        val project = row(UNKNOWN, "w", fixture.acmeWeb)
        val misplaced = row(DeliverySettingKeys.GIT_TIMEOUT_MINUTES, "9", fixture.acmeWeb)

        val pages = asPerson(fixture.acmeWeb, "ADMIN", "MANAGER") { SettingLevel.entries.associateWith(::page) }

        assertThat(pages.getValue(SettingLevel.PLATFORM).unknown.map { it.rowId }).contains(platform.id)
        assertThat(pages.getValue(SettingLevel.ORG).unknown.map { it.rowId }).containsExactly(organization.id)
        assertThat(pages.getValue(SettingLevel.PROJECT).unknown.map { it.rowId }).containsExactlyInAnyOrder(project.id, misplaced.id)
        asPerson(fixture.acmeWeb, "ADMIN", "MANAGER") {
            settingsService.update(project.id!!, UpdateSettingsRequest(value = "changed"))
            assertThat(
                settingsViewService
                    .view(SettingLevel.PROJECT)
                    .unknown
                    .single { it.key == UNKNOWN }
                    .value,
            ).isEqualTo("changed")
        }
        assertThat(repository.findById(platform.id!!).get().value).isEqualTo("p")
    }

    /**
     * An organization's row of a project's setting it may hold is its default for its projects: listed under Defaults for
     * projects with the projects that set their own, shown on a project page as From organization — under the project's own
     * value when it has one — and not among the rows the catalog does not place. A row of a setting a project owns stays
     * there.
     */
    @Test
    fun `an organization's row of a project setting is a default for its projects, not one of the other settings`() {
        val acme = Tenant(fixture.acme.id!!, null)
        val default = row(DeliverySettingKeys.MAX_TURNS_PER_PHASE, "250", acme, project = false)
        val stray = row(DeliverySettingKeys.JIRA_PROJECT_KEY, "ACME", acme, project = false)
        row(DeliverySettingKeys.MAX_TURNS_PER_PHASE, "300", fixture.acmeWeb)

        val organization = asPerson(fixture.acmeWeb, "MANAGER") { settingsViewService.view(SettingLevel.ORG) }
        val web = asPerson(fixture.acmeWeb, "MANAGER") { settingsViewService.view(SettingLevel.PROJECT) }
        val api = asPerson(fixture.acmeApi, "MANAGER") { settingsViewService.view(SettingLevel.PROJECT) }

        assertThat(organization.unknown.map { it.rowId }).containsExactly(stray.id)
        assertThat(organization.projectDefaults.map { it.key })
            .contains(DeliverySettingKeys.MODELS_BY_PHASE, DeliverySettingKeys.ENGINE_AUTH, DeliverySettingKeys.MAX_TURNS_PER_PHASE)
            .doesNotContainAnyElementsOf(SettingsCatalog.PROJECTS_OWN.keys)
            .allMatch { SettingsCatalog.mayBeProjectDefault(it) }
        organization.projectDefaults.single { it.key == DeliverySettingKeys.MAX_TURNS_PER_PHASE }.let {
            assertThat(it.source).isEqualTo(SettingSource.ORG)
            assertThat(it.rowId).isEqualTo(default.id)
            assertThat(it.value).isEqualTo("250")
            assertThat(it.homeLevel).isEqualTo(SettingLevel.PROJECT)
            assertThat(it.overriddenIn.map { project -> project.key }).containsExactly("web")
        }
        assertThat(organization.projectDefaults.single { it.key == DeliverySettingKeys.BASE_BRANCH }.let { it.source to it.rowId })
            .isEqualTo(SettingSource.DEFAULT to null)
        assertThat(organization.entries.map { it.key }).doesNotContain(DeliverySettingKeys.MAX_TURNS_PER_PHASE)
        web.entry(DeliverySettingKeys.MAX_TURNS_PER_PHASE).let {
            assertThat(it.source).isEqualTo(SettingSource.PROJECT)
            assertThat(it.value).isEqualTo("300")
            assertThat(it.inherited?.value).isEqualTo("250")
        }
        api.entry(DeliverySettingKeys.MAX_TURNS_PER_PHASE).let {
            assertThat(it.source to it.value).isEqualTo(SettingSource.ORG to "250")
            assertThat(it.inherited).isNull()
        }
        assertThat(web.projectDefaults).isEmpty()
        assertThat(web.unknown.map { it.key }).doesNotContain(DeliverySettingKeys.MAX_TURNS_PER_PHASE)
    }

    /**
     * Every key is written on its page, on its own level, as today's team in the seed project — the keys with no row (made on demand)
     * and the eight that had no editor included — with its current value, or a sample where it has none, and the page then
     * shows it. Every row of the platform and of the seed organization is put back as it was.
     */
    @Test
    fun `every key is set on its own level, and its page shows the value`() {
        val before = jdbc.queryForList("SELECT id, value, description FROM settings WHERE org_id IS NULL OR org_id = ?", SeedTenancy.ORG_ID)
        try {
            asPerson(TestTenancy.SEED, "ADMIN", "MANAGER") {
                // Its current value — saved empty included, where its checks allow it — else a sample.
                val values =
                    SettingsCatalog.entries.associateWith { entry ->
                        lookup
                            .effective(entry.key)
                            ?.takeIf { it.level == entry.homeLevel }
                            ?.let(settingsService::decrypted)
                            ?.takeUnless { it.isBlank() && entry.category == SettingsCategory.INTEGRATION_TOKEN }
                            ?: SAMPLES[entry.key]
                            ?: ExampleSources.values[entry.key]
                    }
                assertThat(
                    values.filterValues { it == null }.keys.map { it.key },
                ).describedAs("keys with no value and no sample in SAMPLES").isEmpty()

                values.forEach { (entry, value) ->
                    when {
                        entry.homeLevel == SettingLevel.PLATFORM -> settingsService.putPlatform(entry.key, SettingEntryRequest(value!!))
                        // Connect with Atlassian's row is the portal's own to write (ACME-1473): the pages refuse it.
                        entry.key in SettingsService.PORTAL_WRITTEN -> settingsService.putPortalKey(entry.key, value!!)
                        else -> settingsService.put(entry.key, entry.homeLevel, SettingEntryRequest(value!!))
                    }

                    val shown = page(entry.homeLevel).entry(entry.key)
                    assertThat(shown.source.name).describedAs(entry.key).isEqualTo(entry.homeLevel.name)
                    assertThat(shown.hasValue).describedAs(entry.key).isEqualTo(value.isNotBlank())
                    when {
                        entry.encrypted -> assertThat(shown.value).describedAs(entry.key).isEqualTo(if (value.isBlank()) "" else MASKED_VALUE)
                        entry.key.startsWith("sources.") && value.isNotBlank() ->
                            assertThat(json.readTree(shown.value)).describedAs(entry.key).isEqualTo(json.readTree(value))
                        else -> assertThat(shown.value).describedAs(entry.key).isEqualTo(value)
                    }
                }
            }
        } finally {
            val kept = before.map { it["id"] as UUID }.toSet()
            jdbc
                .queryForList("SELECT id FROM settings WHERE org_id IS NULL OR org_id = ?", UUID::class.java, SeedTenancy.ORG_ID)
                .filter { it !in kept }
                .forEach { jdbc.update("DELETE FROM settings WHERE id = ?", it) }
            before.forEach { jdbc.update("UPDATE settings SET value = ?, description = ? WHERE id = ?", it["value"], it["description"], it["id"]) }
            resolver.evict()
        }
    }

    /**
     * Each of an organization's keys a project may override: set by the organization, overridden by a project — which then
     * reads its own row, under which its page shows the organization's — and reset, after which it reads the organization's
     * again. A new row is made with the catalog's category and encryption.
     */
    @Test
    fun `an organization's key is overridden by a project and reset to the organization's value`() {
        val overridable = SettingsCatalog.entries.filter { it.overridable }
        // Every key, the Test Server's and the data API's included: Acme has QA in this test, and the data API made available to it.
        organizations.save(fixture.acme.apply { qaEnabled = true })
        orgIntegrations.save(OrgIntegration(fixture.acme.id!!, Integration.DATA_API.name))
        asPerson(fixture.acmeWeb, "MANAGER") {
            SettingsCatalog
                .of(SettingLevel.ORG)
                .filterNot { it.key in SettingsService.PORTAL_WRITTEN }
                .forEach { settingsService.put(it.key, SettingLevel.ORG, SettingEntryRequest(sampleOf(it.key))) }
            overridable.forEach { settingsService.put(it.key, SettingLevel.PROJECT, SettingEntryRequest(sampleOf(it.key))) }

            val overridden = settingsViewService.view(SettingLevel.PROJECT)
            overridable.forEach { entry ->
                val own = lookup.effective(entry.key)!!
                assertThat(own.level).describedAs(entry.key).isEqualTo(SettingLevel.PROJECT)
                assertThat(own.category to own.encrypted).describedAs(entry.key).isEqualTo(entry.category to entry.encrypted)
                overridden.entry(entry.key).let {
                    assertThat(it.source).describedAs(entry.key).isEqualTo(SettingSource.PROJECT)
                    assertThat(it.inherited?.hasValue).describedAs(entry.key).isTrue()
                }
            }
            assertThat(
                settingsViewService
                    .view(SettingLevel.ORG)
                    .entry(IntegrationKeys.GITHUB_TOKEN)
                    .overriddenIn
                    .map { it.key },
            ).containsExactly("web")

            overridable.forEach { settingsService.reset(it.key) }

            val reset = settingsViewService.view(SettingLevel.PROJECT)
            overridable.forEach { entry ->
                assertThat(lookup.effective(entry.key)?.level).describedAs(entry.key).isEqualTo(SettingLevel.ORG)
                assertThat(reset.entry(entry.key).let { it.source to it.inherited }).describedAs(entry.key).isEqualTo(SettingSource.ORG to null)
            }
        }
    }

    /** Save changes (ACME-1494): a page's changes go in one transaction — plain sets and an override's reset together. */
    @Test
    fun `one save stores several changes together, an override's reset among them`() {
        val acme = Tenant(fixture.acme.id!!, null)
        row(IntegrationKeys.JIRA_URL, "https://acme.example", acme, category = SettingsCategory.INTEGRATION_TOKEN)
        row(IntegrationKeys.JIRA_URL, "https://web.example", fixture.acmeWeb, category = SettingsCategory.INTEGRATION_TOKEN)

        val page =
            asPerson(fixture.acmeWeb, "MANAGER") {
                writes.saveAll(
                    SettingLevel.PROJECT,
                    listOf(
                        SettingChange(DeliverySettingKeys.BASE_BRANCH, "develop"),
                        SettingChange(DeliverySettingKeys.BRANCH_AI_MARKER, "bot"),
                        SettingChange(IntegrationKeys.JIRA_URL, reset = true),
                    ),
                )
                settingsViewService.view(SettingLevel.PROJECT)
            }

        assertThat(page.entry(DeliverySettingKeys.BASE_BRANCH).let { it.source to it.value }).isEqualTo(SettingSource.PROJECT to "develop")
        assertThat(page.entry(DeliverySettingKeys.BRANCH_AI_MARKER).value).isEqualTo("bot")
        assertThat(page.entry(IntegrationKeys.JIRA_URL).let { it.source to it.value }).isEqualTo(SettingSource.ORG to "https://acme.example")
    }

    @Test
    fun `a save with one refused change stores none of them`() {
        asPerson(fixture.acmeWeb, "MANAGER") {
            assertThatThrownBy {
                writes.saveAll(
                    SettingLevel.PROJECT,
                    listOf(SettingChange(DeliverySettingKeys.BASE_BRANCH, "release"), SettingChange(IntegrationKeys.SLACK_TOKEN, "xoxb-1")),
                )
            }.isInstanceOf(IllegalArgumentException::class.java)

            assertThat(settingsViewService.view(SettingLevel.PROJECT).entry(DeliverySettingKeys.BASE_BRANCH).source).isEqualTo(SettingSource.DEFAULT)
        }
    }

    @Test
    fun `a save names each key once, either setting it or resetting it, on a project's or an organization's page`() {
        asPerson(fixture.acmeWeb, "ADMIN", "MANAGER") {
            fun refused(
                level: SettingLevel,
                vararg changes: SettingChange,
            ) = assertThatThrownBy { writes.saveAll(level, changes.toList()) }.isInstanceOf(IllegalArgumentException::class.java)

            refused(SettingLevel.PROJECT, SettingChange(DeliverySettingKeys.BASE_BRANCH, "a"), SettingChange(DeliverySettingKeys.BASE_BRANCH, "b"))
            refused(SettingLevel.PROJECT, SettingChange(DeliverySettingKeys.BASE_BRANCH, "a", reset = true))
            refused(SettingLevel.PROJECT, SettingChange(DeliverySettingKeys.BASE_BRANCH))
            refused(SettingLevel.PROJECT)
            refused(SettingLevel.PLATFORM, SettingChange(DeliverySettingKeys.GIT_TIMEOUT_MINUTES, "9"))
        }
        asPerson(fixture.acmeWeb, "DEVELOPER") {
            assertThatThrownBy { writes.saveAll(SettingLevel.PROJECT, listOf(SettingChange(DeliverySettingKeys.BASE_BRANCH, "x"))) }
                .isInstanceOf(AccessDeniedException::class.java)
        }
    }

    @Test
    fun `a save is audited once, naming its keys and never their values`() {
        asPerson(fixture.acmeWeb, "MANAGER") {
            writes.saveAll(
                SettingLevel.PROJECT,
                listOf(SettingChange(DeliverySettingKeys.BASE_BRANCH, "hidden-branch"), SettingChange(DeliverySettingKeys.BRANCH_AI_MARKER, "bot")),
            )
        }

        val saves =
            jdbc.queryForList(
                "SELECT details FROM audit_logs WHERE org_id = ? AND action = 'save-settings'",
                String::class.java,
                fixture.acme.id,
            )
        assertThat(saves).hasSize(1)
        assertThat(saves.single()).contains(DeliverySettingKeys.BASE_BRANCH, DeliverySettingKeys.BRANCH_AI_MARKER).doesNotContain("hidden-branch")
        val singles =
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE org_id = ? AND action IN ('set-setting', 'override-setting', 'reset-setting')",
                Int::class.java,
                fixture.acme.id,
            )
        assertThat(singles).isZero()
    }

    @Test
    fun `a key is set on its own level, or overridden where it may be, and nowhere else`() {
        asPerson(fixture.acmeWeb, "ADMIN", "MANAGER") {
            fun refused(
                key: String,
                level: SettingLevel,
            ) = assertThatThrownBy { settingsService.put(key, level, SettingEntryRequest("1")) }
                .describedAs("$key on $level")
                .isInstanceOf(IllegalArgumentException::class.java)

            refused(UNKNOWN, SettingLevel.PROJECT)
            refused(IntegrationKeys.SLACK_TOKEN, SettingLevel.PROJECT)
            // A project's setting the organization may not hold for its projects: one a project owns, and QA's.
            refused(DeliverySettingKeys.JIRA_PROJECT_KEY, SettingLevel.ORG)
            refused(DeliverySettingKeys.QA_HANDOVER_ENABLED, SettingLevel.ORG)
            refused(DeliverySettingKeys.REPOS_BASE_PATH, SettingLevel.PROJECT)
            // The server's level is the platform admin panel's alone: refused before the key is looked at.
            assertThatThrownBy { settingsService.put(IntegrationKeys.GITHUB_TOKEN, SettingLevel.PLATFORM, SettingEntryRequest("1")) }
                .isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy { settingsService.putPlatform(IntegrationKeys.GITHUB_TOKEN, SettingEntryRequest("1")) }
                .isInstanceOf(NotAServerSetting::class.java)
            // Acme holds no default of the base branch: there is nothing to reset it to.
            assertThatThrownBy { settingsService.reset(DeliverySettingKeys.BASE_BRANCH) }.isInstanceOf(IllegalArgumentException::class.java)
            assertThatThrownBy { settingsService.reset(IntegrationKeys.SLACK_TOKEN) }.isInstanceOf(IllegalArgumentException::class.java)
        }
        asPerson(fixture.acmeWeb, "MANAGER") {
            assertThatThrownBy { settingsService.put(DeliverySettingKeys.GIT_TIMEOUT_MINUTES, SettingLevel.PLATFORM, SettingEntryRequest("9")) }
                .isInstanceOf(AccessDeniedException::class.java)
        }
        asPerson(fixture.acmeWeb, "ADMIN") {
            assertThatThrownBy { settingsService.put(IntegrationKeys.GITHUB_TOKEN, SettingLevel.ORG, SettingEntryRequest("t")) }
                .isInstanceOf(AccessDeniedException::class.java)
        }
    }

    /** A secret never leaves the server: not the organization's under a project's override, nor a row the catalog does not place. */
    @Test
    fun `a secret is masked under an override and among the rows the catalog does not place`() {
        asPerson(fixture.acmeWeb, "MANAGER") {
            settingsService.put(IntegrationKeys.GITHUB_TOKEN, SettingLevel.ORG, SettingEntryRequest("acme-token"))
            settingsService.put(IntegrationKeys.GITHUB_TOKEN, SettingLevel.PROJECT, SettingEntryRequest("web-token"))
        }
        // A Slack token on web's level, which no project overrides, stored in the clear: by SQL, or by an older portal.
        val stray = row(IntegrationKeys.SLACK_TOKEN, "xoxb-web", fixture.acmeWeb, category = SettingsCategory.INTEGRATION_TOKEN)

        val page = asPerson(fixture.acmeWeb, "MANAGER") { settingsViewService.view(SettingLevel.PROJECT) }

        page.entry(IntegrationKeys.GITHUB_TOKEN).inherited!!.let {
            assertThat(it.value).isEqualTo(MASKED_VALUE)
            assertThat(it.hasValue).isTrue()
        }
        page.unknown.single { it.rowId == stray.id }.let {
            assertThat(it.value).isEqualTo(MASKED_VALUE)
            assertThat(it.hasValue).isTrue()
        }
    }

    /**
     * Two managers save a key web has no row of yet, at the same moment: neither sees the other's row, so both make one. The
     * second waits on the first's at its flush, meets it once the first commits, and is told to reload — not a 500 at its
     * commit. The first's value stays.
     */
    @Test
    fun `of two saves making the same row at the same moment, the second is told to reload`() {
        val inserted = CountDownLatch(1)
        val commit = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first =
                pool.submit<Unit> {
                    asPerson(fixture.acmeWeb, "MANAGER") {
                        TransactionTemplate(transactions).executeWithoutResult {
                            settingsService.put(DeliverySettingKeys.BASE_BRANCH, SettingLevel.PROJECT, SettingEntryRequest("develop"))
                            inserted.countDown()
                            commit.await(30, TimeUnit.SECONDS)
                        }
                    }
                }
            assertThat(inserted.await(30, TimeUnit.SECONDS)).isTrue()
            val second =
                pool.submit<SettingsResponse> {
                    asPerson(fixture.acmeWeb, "MANAGER") {
                        settingsService.put(DeliverySettingKeys.BASE_BRANCH, SettingLevel.PROJECT, SettingEntryRequest("main"))
                    }
                }
            awaitAnInsertWaitingOnAnother()
            commit.countDown()
            first.get(30, TimeUnit.SECONDS)

            assertThatThrownBy { second.get(30, TimeUnit.SECONDS) }.isInstanceOfSatisfying(ExecutionException::class.java) {
                assertThat(it.cause)
                    .isInstanceOf(IllegalStateException::class.java)
                    .hasMessage("The setting was saved by someone else at the same moment: reload and try again")
            }
        } finally {
            commit.countDown()
            pool.shutdownNow()
        }
        assertThat(repository.findAllByKey(DeliverySettingKeys.BASE_BRANCH).filter { it.projectId == fixture.acmeWeb.projectId }.map { it.value })
            .containsExactly("develop")
    }

    /** Waits until a session's insert into settings waits on another's uncommitted row — or fails, after 30 seconds. */
    private fun awaitAnInsertWaitingOnAnother() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            val waiting =
                jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE '%insert%into%settings%'",
                    Int::class.java,
                )
            if ((waiting ?: 0) > 0) return
            Thread.sleep(20)
        }
        fail<Unit>("No save waited on the other's row: the second save did not reach its insert while the first was open")
    }

    /**
     * A project signs in with its organization's credentials wherever it has none of its own: a Project Manager or Lead
     * keeps the addresses the project reads, and only a manager of the organization gives it addresses of its own.
     */
    @Test
    fun `a Project Manager or Lead changes a project's connection settings but not the address it signs in at`() {
        val git = ExampleSources.values.getValue(SourceSettingKeys.GIT)
        asPerson(fixture.acmeWeb, "MANAGER") {
            settingsService.put(IntegrationKeys.JIRA_URL, SettingLevel.ORG, SettingEntryRequest("https://acme.atlassian.example"))
            settingsService.put(SourceSettingKeys.GIT, SettingLevel.ORG, SettingEntryRequest(git))
        }
        for (role in listOf("LEAD", "PROJECT_MANAGER")) {
            asPerson(fixture.acmeWeb, role) {
                assertThatThrownBy {
                    settingsService.put(IntegrationKeys.JIRA_URL, SettingLevel.PROJECT, SettingEntryRequest("https://elsewhere.example"))
                }.describedAs(role)
                    .isInstanceOf(AccessDeniedException::class.java)
                    .hasMessageContaining("Only a manager of the organization changes the address in 'JIRA_URL'")
                val moved = (json.readTree(git) as ObjectNode).put("apiUrl", "https://elsewhere.example").toString()
                assertThatThrownBy { settingsService.put(SourceSettingKeys.GIT, SettingLevel.PROJECT, SettingEntryRequest(moved)) }
                    .describedAs(role)
                    .isInstanceOf(AccessDeniedException::class.java)
                assertThat(lookup.effective(SourceSettingKeys.GIT)?.level).describedAs(role).isEqualTo(SettingLevel.ORG)

                // Every other field is theirs, the addresses kept as the project reads them; and so is going back to the organization's.
                val retried = (json.readTree(git) as ObjectNode).apply { (get("retry") as ObjectNode).put("attempts", 5) }.toString()
                settingsService.put(SourceSettingKeys.GIT, SettingLevel.PROJECT, SettingEntryRequest(retried))
                assertThat(lookup.effective(SourceSettingKeys.GIT)?.level).describedAs(role).isEqualTo(SettingLevel.PROJECT)
                settingsService.reset(SourceSettingKeys.GIT)
            }
        }
        asPerson(fixture.acmeWeb, "MANAGER") {
            settingsService.put(IntegrationKeys.JIRA_URL, SettingLevel.PROJECT, SettingEntryRequest("https://web.atlassian.example"))
        }
        // The project's own address, a manager's: its Lead may save it as it is, and reset the project to the organization's.
        asPerson(fixture.acmeWeb, "LEAD") {
            settingsService.put(IntegrationKeys.JIRA_URL, SettingLevel.PROJECT, SettingEntryRequest("https://web.atlassian.example"))
            settingsService.reset(IntegrationKeys.JIRA_URL)
            assertThat(lookup.effective(IntegrationKeys.JIRA_URL)?.level).isEqualTo(SettingLevel.ORG)
        }
    }

    /** A connector's project row goes back to the organization's, which the connector falls back to. */
    @Test
    fun `a project's connector section is reset to the organization's`() {
        asPerson(fixture.acmeWeb, "MANAGER") {
            val jira = ExampleSources.values.getValue(SourceSettingKeys.JIRA)
            val organization = settingsService.put(SourceSettingKeys.JIRA, SettingLevel.ORG, SettingEntryRequest(jira))
            settingsService.put(SourceSettingKeys.JIRA, SettingLevel.PROJECT, SettingEntryRequest(jira))

            settingsService.reset(SourceSettingKeys.JIRA)

            assertThat(lookup.effective(SourceSettingKeys.JIRA)?.id.toString()).isEqualTo(organization.id)
        }
    }

    private val json = ObjectMapper()

    /** A value each key's checks accept, for a key with no value of its own yet: a new key needs one here too. */
    private fun sampleOf(key: String): String = SAMPLES[key] ?: ExampleSources.values[key] ?: fail("No sample value for $key: add one to SAMPLES")

    private companion object {
        val SAMPLES =
            mapOf(
                DeliverySettingKeys.NPM_PROVISION_ENABLED to "true",
                DeliverySettingKeys.NEW_TASKS_RUN_WITH_SKILLS to "true",
                DeliverySettingKeys.NOTIFICATIONS to """{"messages":[{"id":"pr-opened","enabled":false}]}""",
                PlatformSettingKeys.CLI_INSTALL to "**Install** the package:\n\n```bash\nnpm install -g ./cruise-cli.tgz\n```",
                DeliverySettingKeys.IMPLEMENT_EXECUTOR to "local",
                DeliverySettingKeys.EXTERNAL_LEASE_MINUTES to "120",
                DeliverySettingKeys.EXTERNAL_LEASE_EXPIRY_LIMIT to "3",
                DeliverySettingKeys.CHAT_MAX_TURNS to "30",
                DeliverySettingKeys.QA_AGENT_SILENCE_MINUTES to "30",
                DeliverySettingKeys.REVIEW_ROUNDS_MAX to "10",
                DeliverySettingKeys.PR_GROWTH_MAX_PERCENT to "50",
                DeliverySettingKeys.REVIEW_BOTS_WAIT_MINUTES to "120",
                DeliverySettingKeys.ASSIGN_RECOMMENDED_REVIEWER to "true",
                DeliverySettingKeys.PR_GROWTH_UNCOUNTED_PATHS to """["*.lock","migrations/"]""",
                DeliverySettingKeys.JIRA_SYNC_LABEL to "AI",
                DeliverySettingKeys.JIRA_CONTEXT_FIELDS to "{}",
                DeliverySettingKeys.PR_FIX_CI to "true",
                DeliverySettingKeys.PR_MERGE_ENABLED to "true",
                DeliverySettingKeys.PR_MERGE_METHOD to "SQUASH",
                DeliverySettingKeys.PR_MERGE_DELETE_BRANCH to "false",
                DeliverySettingKeys.CLOSE_BY_ROLE to """{"LEAD":["REVIEW"]}""",
                DeliverySettingKeys.GITHUB_APPROVE_PHASES to "[\"REVIEW\"]",
                DeliverySettingKeys.REVIEW_COMMENT_NOISE_RULES to "[]",
                DeliverySettingKeys.FRONTEND_PATHS to "frontend",
                DeliverySettingKeys.REVIEWERS_BOTS to "review-bot",
                DeliverySettingKeys.EARLY_REVIEWERS_PHASE to "REVIEW",
                DeliverySettingKeys.BOT_REVIEWERS_COUNT to "1",
                DeliverySettingKeys.ASSIGNEE_REVIEWER_ENABLED to "false",
                DeliverySettingKeys.REPO_REFRESH_ENABLED to "true",
                IntegrationKeys.JIRA_URL to "https://acme.atlassian.example",
                IntegrationKeys.JIRA_EMAIL to "bot@acme.example",
                IntegrationKeys.JIRA_TOKEN to "jira-token",
                IntegrationKeys.JIRA_OAUTH to """{"cloudId":"cloud-1","siteUrl":"https://acme.atlassian.net","refreshToken":"r1"}""",
                IntegrationKeys.GITHUB_TOKEN to "github-token",
                DeliverySettingKeys.GITHUB_ORG to "acme",
                DeliverySettingKeys.BOT_GITHUB_LOGIN to "acme-bot",
                IntegrationKeys.CIRCLECI_TOKEN to "circleci-token",
                IntegrationKeys.FIGMA_TOKEN to "figma-token",
                IntegrationKeys.CONFLUENCE_EMAIL to "bot@acme.example",
                IntegrationKeys.CONFLUENCE_TOKEN to "confluence-token",
                IntegrationKeys.DATA_API_TOKEN to "data-api-token",
                IntegrationKeys.CLOUDWATCH_ACCESS_KEY_ID to "AKIAEXAMPLE",
                IntegrationKeys.CLOUDWATCH_SECRET_ACCESS_KEY to "cloudwatch-secret",
                IntegrationKeys.SLACK_TOKEN to "xoxb-example",
                IntegrationKeys.SLACK_SIGNING_SECRET to "slack-signing-secret",
                DeliverySettingKeys.SLACK_PROJECT to "web",
                DeliverySettingKeys.TASK_KEY_PREFIX to "CRUZ",
                DeliverySettingKeys.SLACK_TASK_NOTICES to "true",
                DeliverySettingKeys.GITHUB_INTAKE_ENABLED to "false",
                DeliverySettingKeys.GITHUB_INTAKE_LABEL to "cruise",
                DeliverySettingKeys.GITHUB_INTAKE_TYPE_LABELS to "{\"bug\": \"Bug\"}",
                DeliverySettingKeys.GITHUB_INTAKE_WEBHOOKS to "false",
                IntegrationKeys.TEST_SERVER_BASE_URL to "https://qa.acme.example",
                IntegrationKeys.TEST_SERVER_EMAIL to "qa@acme.example",
                IntegrationKeys.TEST_SERVER_PASSWORD to "qa-password",
                IntegrationKeys.TEST_SERVER_STATUS_PATH to "/qa/servers",
                IntegrationKeys.TEST_SERVER_START_PATH to "/qa/servers/deploy",
                IntegrationKeys.TEST_SERVER_NUMBER_FIELD to "serverNo",
                DeliverySettingKeys.QA_TEST_SERVER_URL to "https://qa-{number}.{name}.acme.example/",
                DeliverySettingKeys.DOC_STORAGE_TARGETS to "[\"GITHUB\"]",
                DeliverySettingKeys.S3_ACCESS_KEY to "s3-access",
                DeliverySettingKeys.S3_SECRET_KEY to "s3-secret",
                DeliverySettingKeys.S3_REGION to "us-west-2",
                DeliverySettingKeys.S3_BUCKET to "acme-docs",
                DeliverySettingKeys.S3_FOLDER to "delivery-docs",
                IntegrationKeys.OPENAI_API_KEY to "openai-key",
                IntegrationKeys.GEMINI_API_KEY to "gemini-key",
                IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN to "sk-ant-oat01-sample",
                IntegrationKeys.CLAUDE_SUBSCRIPTION_OWNER to "Alex Morgan",
                IntegrationKeys.ANTHROPIC_API_KEY to "sk-ant-api03-sample",
                DeliverySettingKeys.CODEX_BINARY to "codex",
                DeliverySettingKeys.GEMINI_BINARY to "gemini",
                DeliverySettingKeys.GIT_TIMEOUT_MINUTES to "15",
                DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS to "10",
                DeliverySettingKeys.HTTP_READ_TIMEOUT_SECONDS to "120",
                DeliverySettingKeys.PHASE_START_MAX_PREPARE_MINUTES to "30",
                DeliverySettingKeys.NODE_MODULES_WARMUP_WAIT_SECONDS to "120",
                DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES to "8",
                DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS to "1800000",
                PlatformSettingKeys.EMAIL_SMTP_USERNAME to "smtp-user@acme.example",
                PlatformSettingKeys.EMAIL_SMTP_PASSWORD to "smtp-password",
                PlatformSettingKeys.GITHUB_APP_WEBHOOK_SECRET to "webhook-secret",
                PlatformSettingKeys.GITHUB_APP_INSTALL_URL to "https://github.com/apps/cruise-test/installations/new",
            )
    }
}
