package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.domain.ChatTurnStatus
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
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

/**
 * The chat turns a restart cut off, against a real database and through every live project, as the portal's startup goes
 * through them: Acme's and Globex's turns left RUNNING by the previous run fail and say why, each in its own project, while
 * a turn claimed since this run began — a message sent while the startup passes still run — goes on. Each chat's status
 * and the time it was last written are set in SQL, so what counts as before the boot does not hang on the clock.
 *
 * Quartz is off: the scheduled passes must not write alongside the one under test.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class ChatStartupReconcilerIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var chats: ChatRepository

    @Autowired lateinit var messages: ChatMessageRepository

    @Autowired lateinit var tenancy: Tenancy

    @Autowired lateinit var reconciler: ChatStartupReconciler

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private lateinit var fixture: TenancyFixture

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "chat-turns")
    }

    /** Deleting the organizations deletes their projects' chats and messages with them. */
    @AfterEach
    fun tearDown() {
        fixture.close()
    }

    /** A chat of [tenant]'s whose turn is [status], last written at [writtenAt]. */
    private fun chat(
        tenant: Tenant,
        status: ChatTurnStatus,
        writtenAt: Instant,
    ): UUID {
        val id = checkNotNull(TenantContext.run(tenant) { chats.save(Chat(title = "An idea", repoTargets = "core", primaryRepo = "core")).id })
        jdbc.update("UPDATE chats SET turn_status = ?, updated_at = ? WHERE id = ?", status.name, Timestamp.from(writtenAt), id)
        return id
    }

    private fun turnOf(id: UUID): String? = jdbc.queryForObject("SELECT turn_status FROM chats WHERE id = ?", String::class.java, id)

    /** What chat [id] was told, read as [tenant]: a note stored under another project would not be found. */
    private fun notes(
        tenant: Tenant,
        id: UUID,
    ): List<String> =
        TenantContext.run(tenant) {
            messages.findByChatIdOrderByCreatedAtAsc(id).filter { it.role == ChatMessageRole.SYSTEM }.map { it.content }
        }

    @Test
    fun `every organization's turns the restart cut off fail with why, and a turn claimed since the boot goes on`() {
        val beforeBoot = reconciler.bootedAt.minus(Duration.ofHours(1))
        val acmeCutOff = chat(fixture.acmeWeb, ChatTurnStatus.RUNNING, beforeBoot)
        val globexCutOff = chat(fixture.globexWeb, ChatTurnStatus.RUNNING, beforeBoot)
        val claimedSinceBoot = chat(fixture.acmeApi, ChatTurnStatus.RUNNING, Instant.now())
        val idle = chat(fixture.acmeWeb, ChatTurnStatus.IDLE, beforeBoot)

        tenancy.forEachActiveProject("chat turns reconcile") { reconciler.reconcileOnStartup() }

        assertThat(turnOf(acmeCutOff)).isEqualTo("FAILED")
        assertThat(notes(fixture.acmeWeb, acmeCutOff)).containsExactly(ChatStartupReconciler.RESTARTED)
        assertThat(turnOf(globexCutOff)).isEqualTo("FAILED")
        assertThat(notes(fixture.globexWeb, globexCutOff)).containsExactly(ChatStartupReconciler.RESTARTED)
        assertThat(turnOf(claimedSinceBoot)).isEqualTo("RUNNING")
        assertThat(notes(fixture.acmeApi, claimedSinceBoot)).isEmpty()
        assertThat(turnOf(idle)).isEqualTo("IDLE")
        assertThat(notes(fixture.acmeWeb, idle)).isEmpty()
    }

    @Test
    fun `run as one project, the pass leaves another project's turns alone`() {
        val beforeBoot = reconciler.bootedAt.minus(Duration.ofHours(1))
        val acme = chat(fixture.acmeWeb, ChatTurnStatus.RUNNING, beforeBoot)
        val globex = chat(fixture.globexWeb, ChatTurnStatus.RUNNING, beforeBoot)

        TenantContext.run(fixture.acmeWeb) { reconciler.reconcileOnStartup() }

        assertThat(turnOf(acme)).isEqualTo("FAILED")
        assertThat(turnOf(globex)).isEqualTo("RUNNING")
    }
}
