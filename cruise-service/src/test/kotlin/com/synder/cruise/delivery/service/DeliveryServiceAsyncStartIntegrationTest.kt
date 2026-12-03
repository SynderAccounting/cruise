package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.AsSeedProject
import com.synder.cruise.tenancy.SeedOrgClaude
import com.synder.cruise.tenancy.TestTenancy
import java.io.File
import java.time.Duration
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * A local phase start, accepted after an approval or inside a transaction, against the real database, transaction
 * manager and pool.
 *
 * Approve & Run Next accepts the next phase's start once the approval's move is written: the start is prepared on a pool
 * thread that reads the task afresh, and finds the approval. One accepted inside a transaction is prepared only once that
 * commits, and not at all when it rolls back. The repository here is one git knows but cannot branch from — no commit,
 * no remote — so a start gets exactly as far as its worktree, and ends there, the way a start whose git fails does.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class DeliveryServiceAsyncStartIntegrationTest {
    @Autowired lateinit var deliveryService: DeliveryService

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var targets: DeliveryRepoTargetRepository

    @Autowired lateinit var starts: PhaseStarts

    @Autowired lateinit var sessions: AgentSessionManager

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var settingsRows: SettingsRepository

    @TempDir lateinit var repos: File

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private var reposBasePath: String? = null

    /** The seed organization's Claude subscription, written for these starts when it has none: a start of the seed project needs it. */
    private var subscription: SettingsEntry? = null

    @BeforeEach
    fun pointTheRepositoriesAtAnEmptyClone() {
        reposBasePath = setting(DeliverySettingKeys.REPOS_BASE_PATH)
        jdbc.update("UPDATE settings SET value = ? WHERE key = ?", repos.absolutePath, DeliverySettingKeys.REPOS_BASE_PATH)
        settings.evict()
        subscription = SeedOrgClaude.subscribe(settingsRows)
        val core = File(repos, ".projects/${TestTenancy.SEED.storageKey}/core").apply { mkdirs() }
        val init = ProcessBuilder("git", "init").directory(core).redirectErrorStream(true).start()
        check(init.waitFor() == 0) { init.inputStream.bufferedReader().readText() }
    }

    @AfterEach
    fun restore() {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ?", reposBasePath, DeliverySettingKeys.REPOS_BASE_PATH)
        settings.evict()
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'ASI-%'")
        SeedOrgClaude.unsubscribe(settingsRows, subscription)
    }

    private fun setting(key: String): String? = jdbc.queryForObject("SELECT value FROM settings WHERE key = ?", String::class.java, key)

    private fun task(
        key: String,
        phase: DeliveryPhase,
        status: PhaseStatus,
    ): UUID {
        val id = tasks.save(DeliveryTask(issueKey = key, summary = "s", phases = "PLAN,IMPLEMENT", phase = phase, phaseStatus = status)).id!!
        targets.save(DeliveryRepoTarget(taskId = id, repo = "core", branch = "$key-AI-thing"))
        return id
    }

    private fun row(id: UUID): Map<String, Any?> =
        jdbc.queryForMap("SELECT phase, phase_status, start_requested_at, start_request, log_output FROM delivery_tasks WHERE id = ?", id)

    @Test
    fun `Approve and Run Next accepts the next phase once the approval is written, and the worker finds the approval`() {
        val id = task("ASI-1", DeliveryPhase.PLAN, PhaseStatus.WAITING_APPROVAL)

        val response = deliveryService.advancePhase(id, autoStart = true)

        assertThat(response.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
        assertThat(response.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(response.preparingSince).isNotNull()
        assertThat(starts.awaitFinished(id, Duration.ofSeconds(60))).isTrue()
        val row = row(id)
        assertThat(row["phase"]).isEqualTo("IMPLEMENT")
        assertThat(row["phase_status"]).isEqualTo("FAILED")
        assertThat(row["start_requested_at"]).isNull()
        assertThat(row["log_output"] as String)
            .contains("--- preparing: core ---", "--- start failed: git worktree add failed for core/ASI-1-AI-thing")
            .describedAs("the worker found the task as the approval left it")
            .doesNotContain("start abandoned")
        assertThat(sessions.isBusy(id)).describedAs("the slot is given back").isFalse()
        assertThat(StartRequest.decode(row["start_request"] as String?))
            .describedAs("what the start carried is kept for a Retry & continue")
            .isEqualTo(
                StartRequest(
                    phase = DeliveryPhase.IMPLEMENT,
                    guidance = null,
                    skillsOn = false,
                    runPreStartHooks = true,
                    continueMode = false,
                    clearsDiscardedAttempts = true,
                ),
            )
    }

    @Test
    fun `a start accepted inside a transaction that rolls back leaves nothing behind`() {
        val id = task("ASI-2", DeliveryPhase.IMPLEMENT, PhaseStatus.PENDING)

        TransactionTemplate(transactionManager).executeWithoutResult { status ->
            deliveryService.startPhase(id)
            status.setRollbackOnly()
        }

        val row = row(id)
        assertThat(row["phase_status"]).isEqualTo("PENDING")
        assertThat(row["start_requested_at"]).isNull()
        assertThat(row["log_output"]).isNull()
        assertThat(starts.isPreparing(id)).isFalse()
        assertThat(sessions.isBusy(id)).isFalse()
    }
}
