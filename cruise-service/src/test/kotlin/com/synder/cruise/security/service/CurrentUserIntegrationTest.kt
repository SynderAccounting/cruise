package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.Onboarding
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class CurrentUserIntegrationTest {
    @Autowired lateinit var authService: AuthService

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var users: UserRepository

    private lateinit var fixture: TenancyFixture
    private val email = "me-dev@acme.example"
    private val outsider = "me-outsider@acme.example"

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "me")
        val user = users.save(User(email = email, authProvider = AuthProvider.GOOGLE))
        TenancyMembers(members, projectMembers, roles)
            .join(user, fixture.acme.id!!, projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER)))
    }

    @AfterEach
    fun tearDown() {
        listOf(email, outsider).forEach { address -> users.findByEmail(address)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `me names the organization, the projects with their roles, and the project the request ran in`() {
        val me = TenantContext.run(fixture.acmeWeb) { authService.getCurrentUser(email, listOf(Roles.USER, Roles.DEVELOPER)) }

        assertThat(me.organization?.name).isEqualTo("Acme")
        assertThat(me.organization?.manager).isFalse()
        assertThat(me.projects.map { it.key to it.roles }).containsExactly("web" to listOf(Roles.DEVELOPER))
        assertThat(me.currentProjectId).isEqualTo(fixture.acmeWeb.projectId.toString())
        assertThat(me.roles).containsExactly(Roles.USER, Roles.DEVELOPER)
        assertThat(me.emailVerified).isFalse()
        assertThat(me.onboarding).describedAs("a member, confirmed or not, is never sent to confirm").isNull()
    }

    /** A person in no organization is told what they wait for — their address first, then the sign-up mode. */
    @Test
    fun `a person in no organization is told what they wait for`() {
        val user = users.save(User(email = outsider, authProvider = AuthProvider.LOCAL))
        val seeded = mode()
        try {
            assertThat(authService.getCurrentUser(outsider, listOf(Roles.USER)).onboarding).isEqualTo(Onboarding.VERIFY_EMAIL)

            user.emailVerifiedAt = Instant.now()
            users.save(user)
            val expected =
                mapOf(
                    "CLOSED" to Onboarding.SIGNUPS_CLOSED,
                    "INVITE_ONLY" to Onboarding.WAIT_FOR_INVITATION,
                    "OPEN" to Onboarding.CREATE_ORGANIZATION,
                )
            expected.forEach { (mode, onboarding) ->
                setMode(mode)
                val me = authService.getCurrentUser(outsider, listOf(Roles.USER))
                assertThat(me.onboarding).describedAs(mode).isEqualTo(onboarding)
                assertThat(me.emailVerified).isTrue()
                assertThat(me.organization).isNull()
            }
        } finally {
            setMode(seeded)
        }
    }

    private fun mode(): String =
        jdbc.queryForObject(
            "SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL",
            String::class.java,
            PlatformSettingKeys.SIGNUP_MODE,
        )!!

    /** The platform row of the sign-up mode set as an administrator's save would leave it, the cached value forgotten. */
    private fun setMode(mode: String) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL", mode, PlatformSettingKeys.SIGNUP_MODE)
        settings.evict()
    }
}
