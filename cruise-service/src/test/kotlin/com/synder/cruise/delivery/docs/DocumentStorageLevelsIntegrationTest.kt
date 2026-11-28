package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.dto.SettingChange
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles

/**
 * Where a phase document is kept, level by level, on a real database: an organization that chose nothing keeps documents
 * in the portal's own folder — nothing is committed to a branch or sent to a bucket unasked; a project follows its
 * organization until it chooses its own; S3 is a choice only once S3 can be reached; and the organization the migrations
 * seeded keeps the branch, which its row says.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class DocumentStorageLevelsIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var settingsService: SettingsService

    @Autowired lateinit var targets: DocumentStorageTargets

    @Autowired lateinit var dataSource: DataSource

    private lateinit var fixture: TenancyFixture

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "doc-storage")
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        JdbcTemplate(dataSource).update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        fixture.close()
    }

    private fun <T> asManager(
        tenant: Tenant,
        block: () -> T,
    ): T {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("boss@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_MANAGER")))
        return TenantContext.run(tenant, block)
    }

    /** The targets [tenant]'s work stores a document in. */
    private fun chosenIn(tenant: Tenant): Set<String> =
        TenantContext.run(tenant) {
            buildSet {
                if (targets.s3()) add(DocumentStorageTargets.S3)
                if (targets.local()) add(DocumentStorageTargets.LOCAL)
                if (targets.git()) add(DocumentStorageTargets.GITHUB)
            }
        }

    @Test
    fun `an organization that chose nothing keeps documents in the portal's folder, and a project may choose its own`() {
        for (tenant in listOf(fixture.acmeWeb, fixture.acmeApi, fixture.globexWeb)) {
            assertThat(chosenIn(tenant)).describedAs("nothing chosen").containsExactly(DocumentStorageTargets.LOCAL)
        }

        // Web chooses for itself: its organization and the organization's other project are as they were.
        asManager(fixture.acmeWeb) { settingsService.put(KEY, SettingLevel.PROJECT, SettingEntryRequest("""["GITHUB"]""")) }
        assertThat(chosenIn(fixture.acmeWeb)).containsExactly(DocumentStorageTargets.GITHUB)
        assertThat(chosenIn(fixture.acmeApi)).containsExactly(DocumentStorageTargets.LOCAL)

        // The organization chooses: its project without a choice of its own follows, Web keeps its own, another organization is untouched.
        asManager(fixture.acmeApi) { settingsService.put(KEY, SettingLevel.ORG, SettingEntryRequest("""["GITHUB","LOCAL"]""")) }
        assertThat(chosenIn(fixture.acmeApi)).containsExactlyInAnyOrder(DocumentStorageTargets.GITHUB, DocumentStorageTargets.LOCAL)
        assertThat(chosenIn(fixture.acmeWeb)).containsExactly(DocumentStorageTargets.GITHUB)
        assertThat(chosenIn(fixture.globexWeb)).containsExactly(DocumentStorageTargets.LOCAL)

        // Reset to organization: Web follows it again.
        asManager(fixture.acmeWeb) { settingsService.reset(KEY) }
        assertThat(chosenIn(fixture.acmeWeb)).containsExactlyInAnyOrder(DocumentStorageTargets.GITHUB, DocumentStorageTargets.LOCAL)
    }

    /** S3 is not a choice until S3 can be reached: the refusal names what is missing, and nothing is saved. */
    @Test
    fun `S3 is refused while its settings are not there, and accepted in the save that sets them`() {
        for (level in listOf(SettingLevel.ORG, SettingLevel.PROJECT)) {
            assertThatThrownBy { asManager(fixture.acmeWeb) { settingsService.put(KEY, level, SettingEntryRequest("""["S3","LOCAL"]""")) } }
                .describedAs(level.name)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessage(
                    "S3 Storage cannot be chosen yet: set its Access key, Secret key, Region, Bucket under Files first — " +
                        "without them a document has nowhere to go",
                )
        }
        assertThat(chosenIn(fixture.acmeWeb)).containsExactly(DocumentStorageTargets.LOCAL)

        // The keys alone are not enough: the region and the bucket are named.
        asManager(fixture.acmeWeb) {
            settingsService.put(DeliverySettingKeys.S3_ACCESS_KEY, SettingLevel.ORG, SettingEntryRequest("AKIAEXAMPLEKEY"))
            settingsService.put(DeliverySettingKeys.S3_SECRET_KEY, SettingLevel.ORG, SettingEntryRequest("example-secret-value"))
        }
        assertThatThrownBy { asManager(fixture.acmeWeb) { settingsService.put(KEY, SettingLevel.ORG, SettingEntryRequest("""["S3"]""")) } }
            .hasMessage("S3 Storage cannot be chosen yet: set its Region, Bucket under Files first — without them a document has nowhere to go")

        // One Save changes with the choice first and what it needs after it — the order the page sends: accepted.
        asManager(fixture.acmeWeb) {
            settingsService.saveAll(
                SettingLevel.ORG,
                listOf(
                    SettingChange(KEY, """["S3","LOCAL"]"""),
                    SettingChange(DeliverySettingKeys.S3_REGION, "eu-central-1"),
                    SettingChange(DeliverySettingKeys.S3_BUCKET, "acme-documents"),
                ),
            )
        }
        assertThat(chosenIn(fixture.acmeWeb)).containsExactlyInAnyOrder(DocumentStorageTargets.S3, DocumentStorageTargets.LOCAL)
        assertThat(chosenIn(fixture.acmeApi)).containsExactlyInAnyOrder(DocumentStorageTargets.S3, DocumentStorageTargets.LOCAL)

        // A project of that organization reaches the same bucket: S3 alone is its to choose. Another organization's is not.
        asManager(fixture.acmeApi) { settingsService.put(KEY, SettingLevel.PROJECT, SettingEntryRequest("""["S3"]""")) }
        assertThat(chosenIn(fixture.acmeApi)).containsExactly(DocumentStorageTargets.S3)
        assertThatThrownBy { asManager(fixture.globexWeb) { settingsService.put(KEY, SettingLevel.ORG, SettingEntryRequest("""["S3"]""")) } }
            .hasMessageStartingWith("S3 Storage cannot be chosen yet: set its Access key, Secret key, Region, Bucket")
    }

    /** A migration wrote the branch for the organization there was, and another made the row that organization's: it is a choice, and stays. */
    @Test
    fun `the organization the migrations seeded keeps the branch its row names`() {
        val seeded =
            JdbcTemplate(dataSource).queryForList(
                "SELECT value FROM settings WHERE key = ? AND org_id = ? AND project_id IS NULL",
                String::class.java,
                KEY,
                SeedTenancy.ORG_ID,
            )

        assertThat(seeded).containsExactly("""["GITHUB"]""")
    }

    private companion object {
        const val KEY = DeliverySettingKeys.DOC_STORAGE_TARGETS
    }
}
