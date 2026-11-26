package com.synder.cruise.sources.collector.repository

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.task
import com.synder.cruise.sources.collector.tasks
import com.synder.cruise.tenancy.AsSeedProject
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * A task's snapshots against a real database: one active collection per task at most and as many finished ones as it was
 * refreshed, numbers that never repeat, a claim only one thread wins, and snapshots going with their task.
 *
 * Quartz is off: the scheduled passes must not touch the tasks under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class SourceSnapshotRepositoryIntegrationTest {
    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var snapshots: SourceSnapshotRepository

    @Autowired lateinit var items: SourceItemRepository

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'SSR-%'")
    }

    private fun task(
        key: String,
        completedAt: Instant? = null,
    ): UUID =
        tasks
            .save(
                DeliveryTask(issueKey = key, summary = "s", phase = DeliveryPhase.RESEARCH, phaseStatus = PhaseStatus.RUNNING).also {
                    it.completedAt = completedAt
                },
            ).id!!

    private fun snapshot(
        taskId: UUID,
        number: Int,
        status: SnapshotStatus = SnapshotStatus.QUEUED,
    ) = SourceSnapshot(taskId = taskId, number = number, trigger = SnapshotTrigger.REFRESH, requestedBy = "kate@acme.example", status = status)

    @Test
    fun `a task collects one snapshot at a time, and keeps as many finished ones as it was refreshed`() {
        val taskId = task("SSR-1")
        snapshots.saveAndFlush(snapshot(taskId, 1, SnapshotStatus.READY))
        snapshots.saveAndFlush(snapshot(taskId, 2, SnapshotStatus.FAILED))
        snapshots.saveAndFlush(snapshot(taskId, 3))

        assertThatThrownBy { snapshots.saveAndFlush(snapshot(taskId, 4, SnapshotStatus.COLLECTING)) }
            .isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(snapshots.findByTaskIdOrderByNumberDesc(taskId).map { it.number }).containsExactly(3, 2, 1)
        assertThat(snapshots.findFirstByTaskIdAndStatusIn(taskId, SnapshotStatus.ACTIVE)?.number).isEqualTo(3)
        assertThat(snapshots.lastNumber(taskId)).isEqualTo(3)
    }

    @Test
    fun `a snapshot number is never used twice for one task`() {
        val taskId = task("SSR-2")
        snapshots.saveAndFlush(snapshot(taskId, 1, SnapshotStatus.READY))

        assertThatThrownBy { snapshots.saveAndFlush(snapshot(taskId, 1, SnapshotStatus.PARTIAL)) }
            .isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(snapshots.lastNumber(task("SSR-3"))).isZero()
    }

    @Test
    fun `only one thread claims a queued snapshot`() {
        val id = snapshots.saveAndFlush(snapshot(task("SSR-4"), 1)).id!!
        val at = Instant.now().truncatedTo(ChronoUnit.MILLIS)

        assertThat(snapshots.claim(id, at)).isEqualTo(1)
        assertThat(snapshots.claim(id, at)).isZero()
        val claimed = snapshots.findById(id).orElseThrow()
        assertThat(claimed.status).isEqualTo(SnapshotStatus.COLLECTING)
        assertThat(claimed.startedAt).isEqualTo(at)
    }

    @Test
    fun `a task's snapshots and their items go with the task`() {
        val taskId = task("SSR-5")
        val snapshotId = snapshots.saveAndFlush(snapshot(taskId, 1, SnapshotStatus.READY)).id!!
        items.saveAndFlush(
            SourceItem(
                snapshotId = snapshotId,
                sourceId = "jira:SSR-5",
                kind = SourceItemKind.JIRA_ISSUE,
                path = "ticket.md",
                status = SourceItemStatus.LOADED,
                reason = "the task",
                loadedBy = "collector",
            ),
        )

        jdbc.update("DELETE FROM delivery_tasks WHERE id = ?", taskId)

        assertThat(snapshots.findById(snapshotId)).isEmpty()
        assertThat(items.findBySnapshotIdOrderByCreatedAt(snapshotId)).isEmpty()
    }

    @Test
    fun `a deleted snapshot takes its items with it`() {
        val taskId = task("SSR-14")
        val snapshot = snapshots.saveAndFlush(snapshot(taskId, 1, SnapshotStatus.READY))
        items.saveAndFlush(
            SourceItem(
                snapshotId = snapshot.id!!,
                sourceId = "jira:SSR-14",
                kind = SourceItemKind.JIRA_ISSUE,
                path = "ticket.md",
                status = SourceItemStatus.LOADED,
                reason = "the task",
                loadedBy = "collector",
            ),
        )

        snapshots.delete(snapshot)
        snapshots.flush()

        assertThat(snapshots.findById(snapshot.id!!)).isEmpty()
        assertThat(items.findBySnapshotIdOrderByCreatedAt(snapshot.id!!)).isEmpty()
    }

    @Test
    fun `one item per source in a snapshot`() {
        val snapshotId = snapshots.saveAndFlush(snapshot(task("SSR-6"), 1, SnapshotStatus.READY)).id!!

        fun item() =
            SourceItem(
                snapshotId = snapshotId,
                sourceId = "repository:core",
                kind = SourceItemKind.REPOSITORY,
                status = SourceItemStatus.LOADED,
                reason = "a repository of the task",
                loadedBy = "collector",
            )
        items.saveAndFlush(item())

        assertThatThrownBy { items.saveAndFlush(item()) }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun `a run's requests are counted in the snapshot it asked in`() {
        val snapshotId = snapshots.saveAndFlush(snapshot(task("SSR-10"), 1, SnapshotStatus.READY)).id!!
        val run = UUID.randomUUID()

        fun asked(
            sourceId: String,
            by: UUID?,
        ) = items.saveAndFlush(
            SourceItem(
                snapshotId = snapshotId,
                sourceId = sourceId,
                kind = SourceItemKind.JIRA_LINKED_ISSUE,
                status = SourceItemStatus.LOADED,
                reason = "compare",
                loadedBy = if (by == null) "collector" else "RESEARCH #1",
                executionId = by,
            ),
        )
        asked("jira:SSR-11", run)
        asked("jira:SSR-12", run)
        asked("jira:SSR-13", null)

        assertThat(items.countBySnapshotIdAndExecutionId(snapshotId, run)).isEqualTo(2)
        assertThat(items.findBySnapshotIdAndSourceId(snapshotId, "jira:SSR-12")?.executionId).isEqualTo(run)
        assertThat(items.findBySnapshotIdAndSourceId(snapshotId, "jira:SSR-99")).isNull()
    }

    @Test
    fun `retention finds the snapshots of tasks finished before the cutoff, and only those`() {
        val now = Instant.now()
        val old = task("SSR-7", completedAt = now.minus(40, ChronoUnit.DAYS))
        val recent = task("SSR-8", completedAt = now.minus(2, ChronoUnit.DAYS))
        val open = task("SSR-9")
        snapshots.saveAndFlush(snapshot(old, 1, SnapshotStatus.READY))
        snapshots.saveAndFlush(snapshot(recent, 1, SnapshotStatus.READY))
        snapshots.saveAndFlush(snapshot(open, 1, SnapshotStatus.READY))

        val expired = snapshots.ofTasksCompletedBefore(now.minus(30, ChronoUnit.DAYS))

        assertThat(expired.map { it.taskId }).contains(old).doesNotContain(recent, open)
    }
}
