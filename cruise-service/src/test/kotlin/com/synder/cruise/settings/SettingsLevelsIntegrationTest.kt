package com.synder.cruise.settings

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.dto.UpdateSettingsRequest
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles

/**
 * The keys the seed organization's test adds — a server setting no changelog seeds, a connection of the seed organization
 * and a setting of its project: no fixture deletes those, so the test does.
 */
private const val SERVER_SETTING = DeliverySettingKeys.GIT_TIMEOUT_MINUTES
private const val SEED_TOKEN = "TENANCY_TEST_SEED_TOKEN"
private const val SEED_FLAG = "delivery.tenancy-test-seed-flag"

@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class SettingsLevelsIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var settingsService: SettingsService

    @Autowired lateinit var repository: SettingsRepository

    @Autowired lateinit var resolver: DeliverySettingsResolver

    private lateinit var fixture: TenancyFixture

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "settings")
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        listOf(SERVER_SETTING, SEED_TOKEN, SEED_FLAG).forEach { repository.deleteAll(repository.findAllByKey(it)) }
        // The server's row the admin panel set is deleted here, not through the service: what the resolver cached of it goes too.
        resolver.evict()
        fixture.close()
    }

    private fun <T> asPerson(
        tenant: Tenant,
        vararg roles: String,
        block: () -> T,
    ): T {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("boss@acme.example", null, roles.map { SimpleGrantedAuthority("ROLE_$it") })
        return TenantContext.run(tenant, block)
    }

    /** A row of [key] stored in [tenant]'s organization, and in its project when [inProject]; its id is returned. */
    private fun stored(
        tenant: Tenant,
        key: String,
        value: String = "x",
        inProject: Boolean = true,
        category: SettingsCategory = SettingsCategory.DELIVERY_SETTING,
    ): UUID =
        repository
            .save(
                SettingsEntry(key = key, value = value, category = category, orgId = tenant.orgId, projectId = tenant.projectId.takeIf { inProject }),
            ).id!!

    @Test
    fun `a project's setting is seen in that project alone`() {
        val id = stored(fixture.acmeWeb, "delivery.tenancy-test-flag", value = "on")

        assertThat(asPerson(fixture.acmeWeb, "MANAGER") { settingsService.getById(id).level }).isEqualTo(SettingLevel.PROJECT)
        for (other in listOf(fixture.acmeApi, fixture.globexWeb)) {
            assertThatThrownBy { asPerson(other, "MANAGER") { settingsService.getById(id) } }.isInstanceOf(NotFoundException::class.java)
        }
    }

    @Test
    fun `a connection is the organization's, seen by all its projects`() {
        val id = stored(fixture.acmeWeb, "TENANCY_TEST_TOKEN", inProject = false, category = SettingsCategory.INTEGRATION_TOKEN)

        assertThat(asPerson(fixture.acmeApi, "MANAGER") { settingsService.getById(id).level }).isEqualTo(SettingLevel.ORG)
        assertThatThrownBy { asPerson(fixture.globexWeb, "MANAGER") { settingsService.getById(id) } }.isInstanceOf(NotFoundException::class.java)
    }

    @Test
    fun `a manager who is not a platform admin does not find the server's settings, so cannot change them`() {
        val sessions = repository.findAllByKey("delivery.max-concurrent-sessions").single()

        assertThatThrownBy {
            asPerson(fixture.acmeWeb, "MANAGER") { settingsService.update(sessions.id!!, UpdateSettingsRequest(value = sessions.value)) }
        }.isInstanceOf(NotFoundException::class.java)
        assertThatThrownBy {
            asPerson(
                fixture.acmeWeb,
                "MANAGER",
            ) { settingsService.getById(sessions.id!!) }
        }.isInstanceOf(NotFoundException::class.java)
    }

    /** Not for its manager, and not for the platform's administrator either: to them it is not there at all. */
    @Test
    fun `another organization's row is not found by its id — to read or change`() {
        val id = stored(fixture.acmeWeb, "delivery.tenancy-test-other")

        asPerson(fixture.globexWeb, "ADMIN", "MANAGER") {
            assertThatThrownBy { settingsService.getById(id) }.isInstanceOf(NotFoundException::class.java).hasMessageContaining("not found")
            assertThatThrownBy { settingsService.update(id, UpdateSettingsRequest(value = "y")) }.isInstanceOf(NotFoundException::class.java)
        }
        assertThat(repository.findById(id).get().value).isEqualTo("x")
    }

    /**
     * A platform ADMIN who manages no organization finds no setting on the settings API, not the server's and none of an
     * organization's; the server's rows are the admin panel's ([SettingsService.updatePlatformRow]).
     */
    @Test
    fun `an admin who manages no organization sees no setting on the settings API, and the server's on the admin panel`() {
        val connection = repository.findAllByKey("JIRA_TOKEN").single()
        val sessions = repository.findAllByKey("delivery.max-concurrent-sessions").single()

        asPerson(TestTenancy.SEED, "ADMIN") {
            assertThatThrownBy { settingsService.getById(connection.id!!) }.isInstanceOf(NotFoundException::class.java)
            assertThatThrownBy { settingsService.getById(sessions.id!!) }.isInstanceOf(NotFoundException::class.java)
            assertThat(
                settingsService.updatePlatformRow(sessions.id!!, UpdateSettingsRequest(value = sessions.value)).value,
            ).isEqualTo(sessions.value)
        }
    }

    /**
     * Nothing changes for today's team in the seed organization: every ADMIN of before is MANAGER of the seed organization as well.
     * In the seed project they find every setting of the seed organization's and its project's, and on both levels change one
     * and delete it. The server's settings are theirs on the admin panel, never on the settings API.
     */
    @Test
    fun `an admin who manages the seed organization keeps every setting of its own, and the server's on the admin panel`() {
        val seed = TestTenancy.SEED
        val todays =
            repository
                .findAll()
                .filter { it.orgId == seed.orgId && (it.projectId == null || it.projectId == seed.projectId) }
                .map { it.id!! }
        val sessions = repository.findAllByKey("delivery.max-concurrent-sessions").single()

        asPerson(seed, "ADMIN", "MANAGER") {
            assertThat(todays.map { settingsService.getById(it).id }).containsExactlyInAnyOrderElementsOf(todays.map { it.toString() })

            assertThatThrownBy {
                settingsService.update(
                    sessions.id!!,
                    UpdateSettingsRequest(value = sessions.value),
                )
            }.isInstanceOf(NotFoundException::class.java)
            assertThat(
                settingsService.updatePlatformRow(sessions.id!!, UpdateSettingsRequest(value = sessions.value)).level,
            ).isEqualTo(SettingLevel.PLATFORM)
            assertThatThrownBy {
                settingsService.put(SERVER_SETTING, SettingLevel.PLATFORM, SettingEntryRequest(value = "7"))
            }.isInstanceOf(AccessDeniedException::class.java)
            val server = settingsService.putPlatform(SERVER_SETTING, SettingEntryRequest(value = "7"))
            assertThat(server.level).isEqualTo(SettingLevel.PLATFORM)
            assertThat(
                repository.findById(UUID.fromString(server.id)).get().let { it.orgId to it.projectId to it.value },
            ).isEqualTo(null to null to "7")

            for ((key, level) in listOf(SEED_TOKEN to SettingLevel.ORG, SEED_FLAG to SettingLevel.PROJECT)) {
                val id = stored(seed, key, value = "7", inProject = level == SettingLevel.PROJECT)

                assertThat(settingsService.update(id, UpdateSettingsRequest(value = "8")).level).describedAs(key).isEqualTo(level)
                assertThat(settingsService.decrypted(repository.findById(id).get())).describedAs(key).isEqualTo("8")
                repository.deleteById(id)
            }
        }
    }
}
