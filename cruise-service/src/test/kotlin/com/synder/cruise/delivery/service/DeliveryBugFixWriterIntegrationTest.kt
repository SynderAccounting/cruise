package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.domain.DeliveryBugFixPr
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.AsSeedProject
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
 * What [DeliveryBugFixWriter] promises, against the real database: a change writes the columns it changed and nothing
 * else, a fix's log grows on the row whoever else writes the fix, and a pull request keeps when it merged. Quartz is off:
 * the scheduled passes must not touch the rows under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class DeliveryBugFixWriterIntegrationTest {
    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var fixes: DeliveryBugFixRepository

    @Autowired lateinit var prs: DeliveryBugFixPrRepository

    @Autowired lateinit var writer: DeliveryBugFixWriter

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    /** The fixes and their pull requests go with their task (foreign keys, on delete cascade). */
    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'BFW-%'")
    }

    private fun fix(): UUID {
        val taskId =
            tasks
                .save(
                    DeliveryTask(issueKey = "BFW-1", summary = "s", phase = DeliveryPhase.TESTING, phaseStatus = PhaseStatus.WAITING_APPROVAL),
                ).id!!
        return writer.create(DeliveryBugFix(taskId = taskId, bugKey = "BFW-11", bugSummary = "x", status = BugFixStatus.RUNNING)).id!!
    }

    /**
     * The session's output arrives while the status changes — here inside the very transaction, the closest two writers can
     * come. The change writes the status alone, so the line stays; a whole-row update would have put the log back as the
     * change found it.
     */
    @Test
    fun `a change writes the columns it changed, and a line appended meanwhile stays`() {
        val fixId = fix()
        fixes.appendLog(fixId, "first line\n", Instant.now())

        writer.update(fixId) { fix ->
            fixes.appendLog(fixId, "from the session\n", Instant.now())
            fix.status = BugFixStatus.MONITORING
        }

        val row = fixes.findById(fixId).orElseThrow()
        assertThat(row.status).isEqualTo(BugFixStatus.MONITORING)
        assertThat(row.logOutput).isEqualTo("first line\nfrom the session\n")
    }

    /** A line moves the fix's last write on: the watchdog reads a running fix's progress off it. */
    @Test
    fun `a line appended to the log is the fix's latest write`() {
        val fixId = fix()
        val later = Instant.now().plusSeconds(60).truncatedTo(ChronoUnit.MILLIS)

        fixes.appendLog(fixId, "output\n", later)

        assertThat(fixes.findById(fixId).orElseThrow().updatedAt).isEqualTo(later)
    }

    @Test
    fun `a pull request keeps when it merged`() {
        val fixId = fix()
        val prId =
            writer
                .createPr(
                    DeliveryBugFixPr(
                        bugFixId = fixId,
                        repo = "core",
                        fixBranch = "BFW-11-AI-fix",
                        baseBranch = "BFW-1-AI-x",
                        prUrl = "https://github.com/o/core/pull/11",
                        reviewMonitorActive = true,
                    ),
                ).id!!
        val mergedAt = Instant.parse("2026-08-14T09:30:00Z")

        writer.updatePr(prId) { pr ->
            pr.merged = true
            pr.mergedAt = mergedAt
            pr.reviewMonitorActive = false
        }

        val pr = prs.findById(prId).orElseThrow()
        assertThat(pr.merged).isTrue()
        assertThat(pr.mergedAt).isEqualTo(mergedAt)
        assertThat(pr.reviewMonitorActive).isFalse()
        assertThat(
            fixes
                .findById(fixId)
                .orElseThrow()
                .prs
                .map { it.id },
        ).containsExactly(prId)
    }
}
