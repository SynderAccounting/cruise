package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.domain.DeliveryBugFixPr
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.service.WorkspaceJanitor
import com.synder.cruise.tenancy.AsSeedProject
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * The two questions the bug-fix queue and the fix-PR monitor ask of the database: which waiting fix goes next, and which
 * fixes wait on their pull requests. Quartz is off: the scheduled passes must not touch the rows under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class DeliveryBugFixRepositoryIntegrationTest {
    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var fixes: DeliveryBugFixRepository

    @Autowired lateinit var prs: DeliveryBugFixPrRepository

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    /** The fixes go with their task (foreign key, on delete cascade). */
    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'BFR-%'")
    }

    private fun task(): UUID =
        tasks.save(DeliveryTask(issueKey = "BFR-1", summary = "s", phase = DeliveryPhase.TESTING, phaseStatus = PhaseStatus.WAITING_APPROVAL)).id!!

    /** A fix of [taskId] in [status], last written [minutesAgo] minutes ago — set in SQL, so the order does not hang on the clock. */
    private fun fix(
        taskId: UUID,
        bugKey: String,
        status: BugFixStatus,
        minutesAgo: Long,
    ): UUID {
        val id = fixes.save(DeliveryBugFix(taskId = taskId, bugKey = bugKey, bugSummary = "x", status = status)).id!!
        jdbc.update("UPDATE delivery_bug_fixes SET updated_at = ? WHERE id = ?", Timestamp.from(now.minusSeconds(minutesAgo * 60)), id)
        return id
    }

    /** A fix that could not start is saved back to PENDING — newest — and so waits behind the others. */
    @Test
    fun `the waiting fix that has waited longest goes next`() {
        val taskId = task()
        fix(taskId, "BFR-11", BugFixStatus.PENDING, minutesAgo = 1)
        val oldest = fix(taskId, "BFR-12", BugFixStatus.PENDING, minutesAgo = 30)
        fix(taskId, "BFR-13", BugFixStatus.MONITORING, minutesAgo = 60)

        assertThat(fixes.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)?.id).isEqualTo(oldest)
    }

    @Test
    fun `the fixes waiting on their pull requests are read as ids, by status`() {
        val taskId = task()
        val monitoring = fix(taskId, "BFR-21", BugFixStatus.MONITORING, minutesAgo = 5)
        val failed = fix(taskId, "BFR-22", BugFixStatus.FAILED, minutesAgo = 5)
        fix(taskId, "BFR-23", BugFixStatus.MERGED, minutesAgo = 5)
        fix(taskId, "BFR-24", BugFixStatus.RUNNING, minutesAgo = 5)

        assertThat(fixes.findIdsByStatusIn(listOf(BugFixStatus.MONITORING, BugFixStatus.FAILED)))
            .contains(monitoring, failed)
            .doesNotContainAnyElementsOf(fixes.findByStatus(BugFixStatus.MERGED).mapNotNull { it.id })
    }

    /**
     * What the janitor keeps a bug's `docs/{KEY}/` exclusion for. A fix the watchdog gave up on stays FAILED while its pull
     * requests wait, and their review and CI rounds still run in its worktree — it is live as long as one of them is open.
     */
    @Test
    fun `the live bug keys are the fixes still at work and those with a pull request open`() {
        val taskId = task()
        fix(taskId, "BFR-41", BugFixStatus.RUNNING, minutesAgo = 1)
        val failedOpen = fix(taskId, "BFR-42", BugFixStatus.FAILED, minutesAgo = 1)
        val failedClosed = fix(taskId, "BFR-43", BugFixStatus.FAILED, minutesAgo = 1)
        val merged = fix(taskId, "BFR-44", BugFixStatus.MERGED, minutesAgo = 1)
        fix(taskId, "BFR-45", BugFixStatus.FAILED, minutesAgo = 1)
        pullRequest(failedOpen, "BFR-42")
        pullRequest(failedClosed, "BFR-43", closed = true)
        pullRequest(merged, "BFR-44", merged = true)

        assertThat(fixes.findLiveBugKeys(WorkspaceJanitor.LIVE_FIX_STATUSES).filter { it.startsWith("BFR-4") })
            .containsExactlyInAnyOrder("BFR-41", "BFR-42")
    }

    private fun pullRequest(
        fixId: UUID,
        bugKey: String,
        merged: Boolean = false,
        closed: Boolean = false,
    ) {
        prs.save(
            DeliveryBugFixPr(
                bugFixId = fixId,
                repo = "core",
                fixBranch = "$bugKey-AI-fix",
                baseBranch = "BFR-1-AI-x",
                prUrl = "https://github.com/o/core/pull/${bugKey.substringAfter('-')}",
            ).apply {
                this.merged = merged
                this.closed = closed
            },
        )
    }

    /**
     * A fix loads its pull requests with it, and a save of that copy used to write them back as they were then: a merge the
     * monitor recorded meanwhile went back to open, and the monitor read it all over again. The rows are written through
     * their own repository; a fix's save never touches them.
     */
    @Test
    fun `a save of a fix leaves its pull requests as they are`() {
        val fixId = fix(task(), "BFR-31", BugFixStatus.MONITORING, minutesAgo = 1)
        val prId =
            prs
                .save(
                    DeliveryBugFixPr(
                        bugFixId = fixId,
                        repo = "core",
                        fixBranch = "BFR-31-AI-fix",
                        baseBranch = "BFR-1-AI-x",
                        prUrl = "https://github.com/o/core/pull/31",
                        reviewMonitorActive = true,
                    ),
                ).id!!
        val loadedBefore = fixes.findById(fixId).orElseThrow()
        prs.save(
            prs.findById(prId).orElseThrow().apply {
                merged = true
                reviewMonitorActive = false
            },
        )

        fixes.save(loadedBefore.apply { status = BugFixStatus.FAILED })

        val pr = prs.findById(prId).orElseThrow()
        assertThat(pr.merged).isTrue()
        assertThat(pr.reviewMonitorActive).isFalse()
        assertThat(fixes.findById(fixId).orElseThrow().status).isEqualTo(BugFixStatus.FAILED)
    }
}
