package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.github.CiState
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubPr
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.tenancy.AsSeedProject
import java.sql.Timestamp
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean

private fun <T> eqTo(value: T): T = ArgumentMatchers.eq(value) ?: value

/**
 * A pass of the review monitor against a real database, with GitHub and Jira answered by mocks. What the pass promises
 * is about rows — that it writes what it read about the pull requests and nothing else, onto the task as it is by then —
 * so every check reads the row with plain SQL, and every "meanwhile" is another connection committing while the pass is
 * still reading GitHub.
 *
 * Quartz is off: the scheduled pass must not run alongside the one under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class PrReviewMonitorIntegrationTest {
    @Autowired lateinit var prReviewMonitorService: PrReviewMonitorService

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var targets: DeliveryRepoTargetRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var settings: DeliverySettingsResolver

    @MockitoBean lateinit var gitHubClient: GitHubClient

    @MockitoBean lateinit var jiraClient: JiraClient

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    /** What the pass is told the approvals are; reading them is also the moment "meanwhile" happens, once. */
    private var approvers = listOf("alice")

    private var meanwhile: () -> Unit = {}

    @BeforeEach
    fun gitHub() {
        `when`(gitHubClient.getPr(anyString(), eqTo("backend"), eqTo(7))).thenReturn(
            GitHubPr(
                number = 7,
                title = "PRM",
                state = "open",
                headRef = "PRM-AI",
                baseRef = "production",
                user = "dev",
                assignees = listOf("dev"),
                mergeable = true,
            ),
        )
        `when`(gitHubClient.getCiState(anyString(), eqTo("backend"), anyString())).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.countUnresolvedReviewThreads(anyString(), eqTo("backend"), eqTo(7))).thenReturn(0)
        `when`(gitHubClient.changeRequestReviewers(anyString(), eqTo("backend"), eqTo(7))).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments(anyString(), eqTo("backend"), eqTo(7))).thenReturn(emptyList())
        `when`(gitHubClient.listPrFiles(anyString(), eqTo("backend"), eqTo(7))).thenReturn(emptyList())
        val once = AtomicBoolean(false)
        `when`(gitHubClient.approvalLogins(anyString(), eqTo("backend"), eqTo(7))).thenAnswer {
            if (once.compareAndSet(false, true)) meanwhile()
            approvers
        }
    }

    /** The repo targets, timings and clarifications go with the task: their task_id foreign keys are ON DELETE CASCADE. */
    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'PRM-%'")
        handover(on = true)
    }

    /** The QA hand-over switch as Settings stores it; the database and the context outlive this class, so it is set back. */
    private fun handover(on: Boolean) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ?", on.toString(), DeliverySettingKeys.QA_HANDOVER_ENABLED)
        settings.evict()
    }

    /** A task in REVIEW whose one pull request is watched — what a pass works on. */
    private fun reviewTask(
        key: String,
        autopilot: Boolean = false,
        reviewDocDone: Boolean = false,
    ): Pair<UUID, UUID> {
        val id =
            tasks
                .save(
                    DeliveryTask(
                        issueKey = key,
                        summary = "s",
                        phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                        phase = DeliveryPhase.REVIEW,
                        phaseStatus = PhaseStatus.WAITING_APPROVAL,
                        // Where the review activity would move it anyway: the pass leaves Jira alone until it moves the phase.
                        jiraStatus = "In Review",
                        autopilot = autopilot,
                    ),
                ).id!!
        val target =
            targets
                .save(
                    DeliveryRepoTarget(
                        taskId = id,
                        repo = "backend",
                        branch = "PRM-AI",
                        prUrl = "https://github.com/acme-org/backend/pull/7",
                        reviewMonitorActive = true,
                        // Asked already, so the review handoff the pass retries has nothing left to ask.
                        reviewersRequested = "alice",
                        reviewDocGenerated = reviewDocDone,
                    ),
                ).id!!
        jdbc.update(
            "INSERT INTO delivery_phase_timings (project_id, task_id, phase, started_at) VALUES ('00000000-0000-4000-8000-0000000005d0', ?, 'REVIEW', now() - interval '1 hour')",
            id,
        )
        return id to target
    }

    /** Another writer: its own thread, so its own connection and its own transaction, committed before this returns. */
    private fun commitElsewhere(
        sql: String,
        vararg args: Any,
    ) {
        val other = Executors.newSingleThreadExecutor()
        try {
            other.submit { jdbc.update(sql, *args) }.get(30, TimeUnit.SECONDS)
        } finally {
            other.shutdownNow()
        }
    }

    private fun <T : Any> column(
        table: String,
        column: String,
        id: UUID,
        type: Class<T>,
    ): T? = jdbc.queryForObject("SELECT $column FROM $table WHERE id = ?", type, id)

    private fun askClarification(
        id: UUID,
        round: Int,
    ) = jdbc.update(
        "INSERT INTO delivery_qa_clarifications (project_id, task_id, phase, round_no, question, asked_at) VALUES ('00000000-0000-4000-8000-0000000005d0', ?, 'REVIEW', ?, 'Which currency?', now())",
        id,
        round,
    )

    @Test
    fun `a pass writes what it read about the pull request and keeps what changed on the task meanwhile`() {
        val (id, watched) = reviewTask("PRM-1")
        askClarification(id, round = 1)
        meanwhile = {
            commitElsewhere("UPDATE delivery_tasks SET phase_status = 'FAILED' WHERE id = ?", id)
            commitElsewhere("UPDATE delivery_repo_targets SET branch_created = true WHERE id = ?", watched)
            commitElsewhere(
                "UPDATE delivery_qa_clarifications SET answered_at = now(), answered_by = 'kate' WHERE task_id = ? AND round_no = 1",
                id,
            )
            commitElsewhere(
                "INSERT INTO delivery_qa_clarifications (project_id, task_id, phase, round_no, question, asked_at) VALUES ('00000000-0000-4000-8000-0000000005d0', ?, 'REVIEW', 2, 'And the rounding?', now())",
                id,
            )
        }

        prReviewMonitorService.checkActiveReviews()

        assertSoftly { softly ->
            softly.assertThat(column("delivery_repo_targets", "approval_count", watched, Int::class.java)).isEqualTo(1)
            softly.assertThat(column("delivery_repo_targets", "approved_by", watched, String::class.java)).isEqualTo("alice")
            softly.assertThat(column("delivery_repo_targets", "last_review_check", watched, Timestamp::class.java)).isNotNull()
            softly.assertThat(column("delivery_repo_targets", "pr_state", watched, String::class.java)).isEqualTo("OPEN")
            softly.assertThat(column("delivery_repo_targets", "pr_ci_state", watched, String::class.java)).isEqualTo("SUCCESS")
            softly
                .assertThat(column("delivery_tasks", "phase_status", id, String::class.java))
                .describedAs("a status another writer set while the pass read GitHub")
                .isEqualTo("FAILED")
            softly
                .assertThat(column("delivery_repo_targets", "branch_created", watched, Boolean::class.java))
                .describedAs("a field of the repository the monitor does not own")
                .isTrue()
            softly
                .assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM delivery_qa_clarifications WHERE task_id = ?", Int::class.java, id))
                .describedAs("a clarification row added meanwhile")
                .isEqualTo(2)
            softly
                .assertThat(
                    jdbc.queryForObject(
                        "SELECT answered_by FROM delivery_qa_clarifications WHERE task_id = ? AND round_no = 1",
                        String::class.java,
                        id,
                    ),
                ).describedAs("and an answer recorded meanwhile on the one already there")
                .isEqualTo("kate")
        }
    }

    @Test
    fun `a pass reads only the tasks that are not done and have a watched pull request`() {
        val (watched, _) = reviewTask("PRM-4")
        val (done, _) = reviewTask("PRM-5")
        jdbc.update("UPDATE delivery_tasks SET phase = 'DONE', phase_status = 'COMPLETED' WHERE id = ?", done)
        val (unwatched, unwatchedTarget) = reviewTask("PRM-6")
        jdbc.update("UPDATE delivery_repo_targets SET review_monitor_active = false WHERE id = ?", unwatchedTarget)
        val (noPullRequest, noPullRequestTarget) = reviewTask("PRM-7")
        jdbc.update("UPDATE delivery_repo_targets SET pr_url = NULL WHERE id = ?", noPullRequestTarget)

        val ids = tasks.findIdsUnderReviewWatch()

        assertThat(ids).contains(watched).doesNotContain(done, unwatched, noPullRequest)
    }

    @Test
    fun `the PR Info pass reads only the tasks that are not done and have an open pull request nobody watches`() {
        val (unwatched, unwatchedTarget) = reviewTask("PRM-8")
        jdbc.update("UPDATE delivery_repo_targets SET review_monitor_active = false, pr_state = 'OPEN' WHERE id = ?", unwatchedTarget)
        val (neverRead, neverReadTarget) = reviewTask("PRM-9")
        jdbc.update("UPDATE delivery_repo_targets SET review_monitor_active = false, pr_state = NULL WHERE id = ?", neverReadTarget)
        val (watched, _) = reviewTask("PRM-10")
        val (merged, mergedTarget) = reviewTask("PRM-11")
        jdbc.update("UPDATE delivery_repo_targets SET review_monitor_active = false, pr_state = 'MERGED' WHERE id = ?", mergedTarget)
        val (done, doneTarget) = reviewTask("PRM-12")
        jdbc.update("UPDATE delivery_repo_targets SET review_monitor_active = false WHERE id = ?", doneTarget)
        jdbc.update("UPDATE delivery_tasks SET phase = 'DONE', phase_status = 'COMPLETED' WHERE id = ?", done)
        val (noPullRequest, noPullRequestTarget) = reviewTask("PRM-13")
        jdbc.update("UPDATE delivery_repo_targets SET review_monitor_active = false, pr_url = NULL WHERE id = ?", noPullRequestTarget)

        val ids = tasks.findIdsWithUnwatchedOpenPrs()

        assertThat(ids).contains(unwatched, neverRead).doesNotContain(watched, merged, done, noPullRequest)
    }

    @Test
    fun `an approved REVIEW somebody stopped meanwhile is not moved on, and the log says why`() {
        val (id, watched) = reviewTask("PRM-2", autopilot = true, reviewDocDone = true)
        approvers = listOf("alice", "bob")
        meanwhile = { commitElsewhere("UPDATE delivery_tasks SET phase_status = 'FAILED' WHERE id = ?", id) }

        prReviewMonitorService.checkActiveReviews()

        assertThat(column("delivery_tasks", "phase", id, String::class.java)).isEqualTo("REVIEW")
        assertThat(column("delivery_tasks", "phase_status", id, String::class.java)).isEqualTo("FAILED")
        assertThat(column("delivery_tasks", "log_output", id, String::class.java)).contains("PREPARATION", "FAILED")
        assertThat(column("delivery_repo_targets", "approval_count", watched, Int::class.java)).isEqualTo(2)
        verify(jiraClient, never()).transitionToStatus(anyString(), eqTo("QUEUED FOR TEST"))
    }

    /** With the QA hand-over on, the move is the hand-over's (JiraHandoverIntegrationTest); off, the pass makes it itself. */
    @Test
    fun `with the QA hand-over off, an approved REVIEW nobody touched meanwhile moves on to QA, its clock stopped and its issue moved`() {
        handover(on = false)
        val (id, _) = reviewTask("PRM-3", autopilot = true, reviewDocDone = true)
        approvers = listOf("alice", "bob")

        prReviewMonitorService.checkActiveReviews()

        assertThat(column("delivery_tasks", "phase", id, String::class.java)).isEqualTo("PREPARATION")
        assertThat(column("delivery_tasks", "phase_status", id, String::class.java)).isEqualTo("WAITING_APPROVAL")
        assertThat(column("delivery_tasks", "jira_status", id, String::class.java)).isEqualTo("QUEUED FOR TEST")
        assertThat(
            jdbc.queryForObject(
                "SELECT completed_at FROM delivery_phase_timings WHERE task_id = ? AND phase = 'REVIEW'",
                Timestamp::class.java,
                id,
            ),
        ).isNotNull()
        verify(jiraClient).transitionToStatus("PRM-3", "QUEUED FOR TEST")
    }
}
