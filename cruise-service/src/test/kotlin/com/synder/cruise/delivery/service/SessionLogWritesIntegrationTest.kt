package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.AgentEngine
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * How often a session writes its task's row, counted by the database itself: a session that prints 3,000 lines writes its
 * log in pieces, not a statement a line, and the log holds every line, in order, by the time the session has ended. What
 * launches it is the real session manager with the portal's own task writer and log; only the engine is a stand-in, a
 * `cat` of the output.
 *
 * The context is QaAgentApiIntegrationTest's — a real port, Quartz off — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class SessionLogWritesIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var taskWriter: DeliveryTaskWriter

    @Autowired lateinit var taskLog: TaskLog

    @Autowired lateinit var wsPublisher: WebSocketEventPublisher

    @Autowired lateinit var dataSource: DataSource

    @TempDir
    lateinit var repos: File

    private lateinit var fixture: TenancyFixture
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val engines = mock(EngineSelector::class.java)

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "session-log-writes")
    }

    @AfterEach
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `a session that prints 3,000 lines writes its log in pieces, and all of it before it ends`() {
        val lines = (1..LINES).map { "line %04d of the session's output, the way a build prints it".format(it) }
        val output = File(repos, "output.txt").apply { writeText(lines.joinToString("\n", postfix = "\n")) }
        val id = task()

        val rowWrites = rowWritesDuring(id) { runSession(id, listOf("cat", output.absolutePath)) }

        val logWrites = rowWrites.count { it }
        println("A session of $LINES lines: ${rowWrites.size} UPDATE delivery_tasks, $logWrites of them its log")
        assertThat(logWrites).describedAs("the log's writes").isBetween(1, LINES / 20)
        assertThat(logOf(id)).isEqualTo(
            "--- Fake session started ---\n" + lines.joinToString("") { "$it\n" } + "\n--- Fake session ended (exit code: 0) ---",
        )
        assertThat(statusOf(id)).isEqualTo(PhaseStatus.WAITING_APPROVAL.name)
    }

    /** Runs task [id]'s Implement session on an engine whose CLI is [argv], as its project, and waits for its end. */
    private fun runSession(
        id: UUID,
        argv: List<String>,
    ) {
        `when`(settings.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
        `when`(settings.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)).thenReturn(100)
        `when`(engines.resolveLive(anyString())).thenReturn(EngineChoice(CatEngine(argv), model = null, authMethod = AuthMethod.SUBSCRIPTION))
        val manager =
            AgentSessionManager(
                taskWriter,
                wsPublisher,
                mock(CredentialResolver::class.java),
                settings,
                engines,
                PhaseTimeline(taskWriter, taskLog),
                mock(AgentBuildEnvironment::class.java),
                taskLog,
                mock(LocalSessionPolicy::class.java),
            )
        val ended = CountDownLatch(1)
        TenantContext.run(fixture.acmeWeb) {
            assertThat(manager.startSession(id, "p", null, DeliveryPhase.IMPLEMENT.name, cleanup = { ended.countDown() })).isTrue()
        }
        assertThat(ended.await(60, TimeUnit.SECONDS)).describedAs("the session ended").isTrue()
    }

    /**
     * Each UPDATE of task [id]'s row while [block] runs — true where it changed the log — as the database saw them: a trigger
     * on the row counts them, whatever wrote them.
     */
    private fun rowWritesDuring(
        id: UUID,
        block: () -> Unit,
    ): List<Boolean> {
        jdbc.execute("CREATE TABLE test_task_row_writes (n bigserial PRIMARY KEY, log_changed boolean NOT NULL)")
        jdbc.execute(
            """
            CREATE FUNCTION test_task_row_writes() RETURNS trigger LANGUAGE plpgsql AS ${'$'}${'$'}
            BEGIN
              INSERT INTO test_task_row_writes (log_changed) VALUES (NEW.log_output IS DISTINCT FROM OLD.log_output);
              RETURN NEW;
            END ${'$'}${'$'}
            """.trimIndent(),
        )
        jdbc.execute(
            "CREATE TRIGGER test_task_row_writes AFTER UPDATE ON delivery_tasks FOR EACH ROW WHEN (NEW.id = '$id') " +
                "EXECUTE FUNCTION test_task_row_writes()",
        )
        try {
            block()
            return jdbc.queryForList("SELECT log_changed FROM test_task_row_writes ORDER BY n", Boolean::class.java).map { it == true }
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS test_task_row_writes ON delivery_tasks")
            jdbc.execute("DROP FUNCTION IF EXISTS test_task_row_writes()")
            jdbc.execute("DROP TABLE IF EXISTS test_task_row_writes")
        }
    }

    private fun task(): UUID =
        TenantContext.run(fixture.acmeWeb) {
            taskWriter
                .create(DeliveryTask(issueKey = "SLW-1", summary = "Refunds", phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.PENDING))
                .id!!
        }

    private fun logOf(id: UUID): String? = jdbc.queryForObject("SELECT log_output FROM delivery_tasks WHERE id = ?", String::class.java, id)

    private fun statusOf(id: UUID): String? = jdbc.queryForObject("SELECT phase_status FROM delivery_tasks WHERE id = ?", String::class.java, id)

    /** An engine whose CLI is [argv] and whose output is the log's as it comes. */
    private class CatEngine(
        private val argv: List<String>,
    ) : AgentEngine {
        override val id = "fake"
        override val displayName = "Fake"
        override val modelsSetting = "delivery.test-models"
        override val supportedAuth = listOf(AuthMethod.SUBSCRIPTION)
        override val apiKeyEnvVar: String? = null

        override fun buildCommand(
            prompt: String,
            model: String?,
            maxTurns: Int,
        ): List<String> = argv

        override fun formatOutputLine(rawLine: String): String = rawLine

        override fun injectAuthEnv(
            env: MutableMap<String, String>,
            creds: CredentialResolver,
            method: AuthMethod,
        ) {
        }
    }

    private companion object {
        const val LINES = 3_000
    }
}
