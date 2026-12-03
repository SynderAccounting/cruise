package com.synder.cruise.tenancy

import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.service.EmailTokenSweepJob
import com.synder.cruise.security.service.EmailTokens
import com.synder.cruise.tenancy.domain.InvitationStatus
import com.synder.cruise.tenancy.domain.OrgInvitation
import com.synder.cruise.tenancy.domain.OrgInvitationProject
import com.synder.cruise.tenancy.repository.OrgInvitationProjectRepository
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.security.SecureRandom
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.quartz.JobExecutionContext
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * The invitation tables as the entities map them, the one open invitation per
 * organization and address, what a deleted project or organization takes with it, the daily sweep, and the four
 * limits' platform rows. The context is NobodyRequestIntegrationTest's, so no new one starts.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class OrgInvitationSchemaIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var invitations: OrgInvitationRepository

    @Autowired lateinit var invitationProjects: OrgInvitationProjectRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var sweep: EmailTokenSweepJob

    private lateinit var fixture: TenancyFixture
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val random = SecureRandom()

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "invitation-schema")
    }

    @AfterEach
    fun tearDown() {
        fixture.close()
    }

    private fun invitation(
        email: String,
        expiresAt: Instant = Instant.now().plus(OrgInvitation.LIFETIME),
        manager: Boolean = false,
    ): OrgInvitation =
        invitations.saveAndFlush(
            OrgInvitation(
                orgId = fixture.acme.id!!,
                email = email,
                role = if (manager) roles.findByName(Roles.MANAGER) else null,
                tokenHash = EmailTokens.hashOf(EmailTokens.newToken(random))!!,
                expiresAt = expiresAt,
            ),
        )

    @Test
    fun `an invitation keeps its projects with their roles, and is found by its token's hash`() {
        val saved = invitation("jordan@acme.example", manager = true)
        invitationProjects.saveAndFlush(
            OrgInvitationProject(
                invitationId = saved.id!!,
                projectId = fixture.acmeWeb.projectId!!,
                roles = setOf(Roles.DEVELOPER, Roles.QA).map { roles.findByName(it)!! }.toMutableSet(),
            ),
        )

        val found = invitations.findByTokenHash(saved.tokenHash)!!
        assertThat(found.status).isEqualTo(InvitationStatus.PENDING)
        assertThat(found.isManager).isTrue()
        assertThat(found.sendCount).isZero()
        val granted = invitationProjects.findWithRolesByInvitationIdIn(listOf(saved.id!!))
        assertThat(granted.map { it.projectId }).containsExactly(fixture.acmeWeb.projectId)
        assertThat(granted.single().roles.map { it.name }).containsExactlyInAnyOrder(Roles.DEVELOPER, Roles.QA)
    }

    @Test
    fun `an address has one open invitation per organization, in any case, and another once that one is closed`() {
        val first = invitation("sam@acme.example")

        assertThatThrownBy { invitation("SAM@acme.example") }.isInstanceOf(DataIntegrityViolationException::class.java)
        jdbc.update("UPDATE org_invitations SET status = 'REVOKED' WHERE id = ?", first.id)

        assertThat(invitation("sam@acme.example").status).isEqualTo(InvitationStatus.PENDING)
        assertThat(invitations.findPending(fixture.acme.id!!, "sam@acme.example")).isNotNull()
    }

    @Test
    fun `a deleted project takes its grants, a deleted organization its invitations`() {
        val saved = invitation("pat@acme.example")
        invitationProjects.saveAndFlush(OrgInvitationProject(invitationId = saved.id!!, projectId = fixture.acmeApi.projectId!!))

        projects.deleteById(fixture.acmeApi.projectId!!)
        assertThat(invitationProjects.findWithRolesByInvitationIdIn(listOf(saved.id!!))).isEmpty()
        organizations.deleteById(fixture.acme.id!!)
        assertThat(invitations.findById(saved.id!!)).isEmpty()
    }

    @Test
    fun `the daily sweep marks expired the pending invitations past their expiry, and reads treat them so already`() {
        val past = invitation("old@acme.example", expiresAt = Instant.now().minus(Duration.ofMinutes(1)))
        val open = invitation("new@acme.example")
        assertThat(past.statusAt(Instant.now())).isEqualTo(InvitationStatus.EXPIRED)
        assertThat(invitations.countOpen(fixture.acme.id!!, Instant.now())).isEqualTo(1)

        sweep.execute(mock(JobExecutionContext::class.java))

        assertThat(invitations.findById(past.id!!).get().status).isEqualTo(InvitationStatus.EXPIRED)
        assertThat(invitations.findById(open.id!!).get().status).isEqualTo(InvitationStatus.PENDING)
    }

    /**
     * A sign-in deletes only its own account's expired refresh tokens: an account that never signs in again would keep
     * its rows for good. The daily sweep deletes every account's past their expiry, and keeps the ones that can still be
     * used — an ended session's too, whose mark refuses them.
     */
    @Test
    fun `the daily sweep deletes the refresh tokens past their expiry, and keeps the ones that can still be used`() {
        val user = UUID.randomUUID()
        jdbc.update("INSERT INTO users (id, email, enabled, auth_provider) VALUES (?, ?, true, 'LOCAL')", user, "sweep-$user@acme.example")
        val session = UUID.randomUUID()
        val token = { expiresAt: Instant, revokedAt: Instant? ->
            UUID.randomUUID().also { id ->
                jdbc.update(
                    "INSERT INTO refresh_tokens (id, user_id, session_id, expires_at, revoked_at) VALUES (?, ?, ?, ?, ?)",
                    id,
                    user,
                    session,
                    Timestamp.from(expiresAt),
                    revokedAt?.let(Timestamp::from),
                )
            }
        }
        val now = Instant.now()
        val expired = token(now.minus(Duration.ofDays(2)), null)
        val endedAndExpired = token(now.minus(Duration.ofMinutes(1)), now.minus(Duration.ofDays(1)))
        val live = token(now.plus(Duration.ofDays(6)), null)
        val endedButLive = token(now.plus(Duration.ofDays(6)), now.minus(Duration.ofDays(1)))
        try {
            sweep.execute(mock(JobExecutionContext::class.java))

            val left = jdbc.queryForList("SELECT id FROM refresh_tokens WHERE user_id = ?", UUID::class.java, user)
            assertThat(left).containsExactlyInAnyOrder(live, endedButLive).doesNotContain(expired, endedAndExpired)
        } finally {
            jdbc.update("DELETE FROM users WHERE id = ?", user)
        }
    }

    @Test
    fun `the four invitation limits are platform rows, seeded`() {
        val seeded =
            jdbc
                .queryForList(
                    "SELECT key, value FROM settings WHERE key LIKE 'platform.invitations.%' AND org_id IS NULL AND project_id IS NULL",
                ).associate { it["key"] as String to it["value"] as String }

        assertThat(seeded).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                "platform.invitations.max-open-per-org" to "100",
                "platform.invitations.sends-per-hour-per-org" to "50",
                "platform.invitations.sends-per-day-per-address" to "5",
                "platform.invitations.sends-per-hour-overall" to "500",
            ),
        )
    }
}
