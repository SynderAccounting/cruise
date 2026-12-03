package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LogArchiveReason
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.AsSeedProject
import com.synder.cruise.tenancy.TenantContext
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

/**
 * The task log's own statements against a real database. What they promise is about rows, not objects — an append
 * lands on whatever the row holds now — so only Postgres can vouch for it. Every read below is plain SQL, so nothing
 * an entity remembers can stand in for what the row says.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class TaskLogIntegrationTest {
    @Autowired lateinit var repository: DeliveryTaskRepository

    @Autowired lateinit var taskLog: TaskLog

    @Autowired lateinit var taskLogArchiveService: TaskLogArchiveService

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'TLOG-%'")
    }

    private fun newTask(
        key: String,
        log: String? = null,
    ): UUID {
        val id = repository.save(DeliveryTask(issueKey = key, summary = "s")).id!!
        log?.let { jdbc.update("UPDATE delivery_tasks SET log_output = ? WHERE id = ?", it, id) }
        return id
    }

    private fun logOf(id: UUID): String? = jdbc.queryForObject("SELECT log_output FROM delivery_tasks WHERE id = ?", String::class.java, id)

    private fun activityOf(id: UUID): Instant? =
        jdbc.queryForObject("SELECT last_activity_at FROM delivery_tasks WHERE id = ?", Timestamp::class.java, id)?.toInstant()

    private fun jiraStatusOf(id: UUID): String? = jdbc.queryForObject("SELECT jira_status FROM delivery_tasks WHERE id = ?", String::class.java, id)

    /**
     * What this path exists for: a copy loaded before a session's output arrived, saved after it for a field of its
     * own — the review monitor's pass, the queue, a hand-over. The save used to write every column of that copy, so
     * the output vanished and the activity time went back to when the copy was loaded.
     */
    @Test
    fun `a stale copy saved after an append keeps the appended text and the activity time, and still writes its own field`() {
        val id = newTask("TLOG-5", log = "before\n")
        val stale = repository.findById(id).orElseThrow()

        taskLog.append(id, "session output\n", activity = true)
        val stamped = activityOf(id)
        stale.jiraStatus = "In Review"
        repository.save(stale)

        assertThat(logOf(id)).isEqualTo("before\nsession output\n")
        assertThat(activityOf(id)).isNotNull().isEqualTo(stamped)
        assertThat(jiraStatusOf(id)).isEqualTo("In Review")
    }

    /** No save writes the activity time, but the one that creates the row still does; the log, not on the entity, starts empty. */
    @Test
    fun `a new task's activity time is written by the insert that creates it, and its log starts empty`() {
        val at = Instant.parse("2026-10-03T09:00:00.654321Z")
        val id = repository.save(DeliveryTask(issueKey = "TLOG-6", summary = "s", lastActivityAt = at)).id!!

        assertThat(logOf(id)).isNull()
        assertThat(activityOf(id)).isEqualTo(at)
    }

    /**
     * The log is not on the entity: what needs it reads it from the row — whole, or whether it holds a line, which the
     * database answers without handing the log over. A line is matched as it is written, with no pattern in it.
     */
    @Test
    fun `the log is read from its row - whole, or whether it holds a line`() {
        val id = newTask("TLOG-7", log = "--- NO REVIEWER TO ASK ---\n100% of web_app, \uD83D\uDE80\n")
        val task = repository.findById(id).orElseThrow()

        assertThat(taskLog.text(task)).isEqualTo("--- NO REVIEWER TO ASK ---\n100% of web_app, \uD83D\uDE80\n")
        assertThat(taskLog.contains(task, "100% of web_app")).isTrue()
        assertThat(taskLog.contains(task, "100_ of web%app")).isFalse()
        assertThat(taskLog.contains(task, "\uD83D\uDE80")).isTrue()
        assertThat(taskLog.contains(repository.findById(newTask("TLOG-8")).orElseThrow(), "anything")).isFalse()
    }

    @Test
    fun `an append adds to what the row holds, and starts an empty log`() {
        val id = newTask("TLOG-1")

        taskLog.append(id, "first\n")
        taskLog.append(repository.findById(id).orElseThrow(), "second\n")

        assertThat(logOf(id)).isEqualTo("first\nsecond\n")
        assertThat(activityOf(id)).isNull()
    }

    @Test
    fun `a replace sets the whole log, and null clears it`() {
        val id = newTask("TLOG-2", log = "old attempt\n")
        val task = repository.findById(id).orElseThrow()

        taskLog.replace(task, "--- FULL REWORK ---\n", LogArchiveReason.FULL_REWORK)
        assertThat(logOf(id)).isEqualTo("--- FULL REWORK ---\n")

        taskLog.replace(task, null, LogArchiveReason.PHASE_MOVED_ON)
        assertThat(logOf(id)).isNull()
    }

    @Test
    fun `an append with activity and a touch both move the activity time`() {
        val id = newTask("TLOG-3")
        val task = repository.findById(id).orElseThrow()

        taskLog.append(task, "output\n", activity = true)
        // The row keeps microseconds; the clock may give nanoseconds.
        assertThat(activityOf(id)).isCloseTo(task.lastActivityAt!!, within(1, ChronoUnit.MICROS))

        val later = Instant.parse("2026-10-03T12:00:00.123456Z")
        taskLog.touch(id, later)
        assertThat(activityOf(id)).isEqualTo(later)
        assertThat(logOf(id)).isEqualTo("output\n")
    }

    /** A session's reader thread and a marker from a request thread writing at once: neither may lose the other's lines. */
    @Test
    fun `two writers appending at once lose nothing, and each keeps its own order`() {
        val id = newTask("TLOG-4")
        val lines = 200
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            // Each writer as the test's own project: a thread of the pool carries no tenant of its own.
            val session =
                pool.submit(
                    TenantContext.wrap {
                        barrier.await()
                        repeat(lines) { taskLog.append(id, "session-%03d\n".format(it), activity = true) }
                    },
                )
            val markers =
                pool.submit(
                    TenantContext.wrap {
                        val copy = repository.findById(id).orElseThrow()
                        barrier.await()
                        repeat(lines) { taskLog.append(copy, "marker-%03d\n".format(it)) }
                    },
                )
            session.get(60, TimeUnit.SECONDS)
            markers.get(60, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }

        val written = logOf(id)!!.lines().filter { it.isNotEmpty() }
        assertThat(written).hasSize(2 * lines)
        assertThat(written.filter { it.startsWith("session-") }).containsExactlyElementsOf((0 until lines).map { "session-%03d".format(it) })
        assertThat(written.filter { it.startsWith("marker-") }).containsExactlyElementsOf((0 until lines).map { "marker-%03d".format(it) })
    }

    // ── Reading what came since ────────────────────────────────────────────────

    /**
     * A follower hands back the length the previous answer gave and gets only what came after it. The length is the
     * database's own count — an emoji is one character there and two in a JavaScript string — so a follower that
     * counted on its side would land in the middle of a character.
     */
    @Test
    fun `a follower gets only what came after the length it was last given, counted in the database's characters`() {
        val id = newTask("TLOG-20", log = "start \uD83D\uDE80\n")
        val first = requireNotNull(taskLog.since(id))
        taskLog.append(id, "next\n")

        val next = requireNotNull(taskLog.since(id, after = first.length, epoch = first.epoch))

        assertThat(first.from).isZero()
        assertThat(first.text).isEqualTo("start \uD83D\uDE80\n")
        assertThat(first.length).isEqualTo(8)
        assertThat(next.text).isEqualTo("next\n")
        assertThat(next.from).isEqualTo(8)
        assertThat(next.length).isEqualTo(13)
        assertThat(next.epoch).isEqualTo(first.epoch)
    }

    /** A start, an approval or a full rework replaces the log: what the follower read is not the beginning of it any more. */
    @Test
    fun `a replaced log is handed over whole, from the start, under a new epoch`() {
        val id = newTask("TLOG-21", log = "the old run, long enough to be past the new one\n")
        val before = requireNotNull(taskLog.since(id))
        taskLog.replace(requireNotNull(repository.findById(id).orElse(null)), "--- FULL REWORK ---\n", LogArchiveReason.FULL_REWORK)
        taskLog.append(id, "a new line\n")

        val after = requireNotNull(taskLog.since(id, after = before.length, epoch = before.epoch))

        assertThat(after.from).isZero()
        assertThat(after.text).isEqualTo("--- FULL REWORK ---\na new line\n")
        assertThat(after.epoch).isEqualTo(before.epoch + 1)
    }

    @Test
    fun `an offset past the end, or one without an epoch, is handed the whole log`() {
        val id = newTask("TLOG-22", log = "line\n")
        val whole = requireNotNull(taskLog.since(id))

        val past = requireNotNull(taskLog.since(id, after = whole.length + 10, epoch = whole.epoch))
        val unanchored = requireNotNull(taskLog.since(id, after = 2))

        assertThat(listOf(past, unanchored)).allSatisfy {
            assertThat(it.from).isZero()
            assertThat(it.text).isEqualTo("line\n")
        }
    }

    @Test
    fun `a task without a log reads as an empty one, and a task that is gone as nothing`() {
        val id = newTask("TLOG-23")

        assertThat(taskLog.since(id)).isEqualTo(TaskLogSlice(text = "", from = 0, length = 0, epoch = 0))
        assertThat(taskLog.since(UUID.randomUUID())).isNull()
    }

    // ── The archive of replaced logs ────────────────────────────────────────────

    private fun archiveOf(id: UUID): List<Map<String, Any?>> =
        jdbc.queryForList(
            "SELECT phase, epoch, reason, log_text, log_length FROM delivery_task_log_archive WHERE task_id = ? ORDER BY created_at",
            id,
        )

    /** A phase's output is not thrown away when the task moves on: it is kept, saying whose it was and why it went. */
    @Test
    fun `a replaced log is archived with the phase it was, why it went and its epoch`() {
        val id = newTask("TLOG-30", log = "plan session \uD83D\uDE80\n")

        taskLog.replace(repository.findById(id).orElseThrow(), null, LogArchiveReason.PHASE_MOVED_ON, phase = DeliveryPhase.PLAN)

        val row = archiveOf(id).single()
        assertThat(row["phase"]).isEqualTo("PLAN")
        assertThat(row["epoch"]).isEqualTo(0)
        assertThat(row["reason"]).isEqualTo("PHASE_MOVED_ON")
        assertThat(row["log_text"]).isEqualTo("plan session \uD83D\uDE80\n")
        assertThat(row["log_length"]).isEqualTo(15)
        assertThat(logOf(id)).isNull()
    }

    @Test
    fun `an empty log leaves nothing in the archive`() {
        val id = newTask("TLOG-31")

        taskLog.replace(repository.findById(id).orElseThrow(), "--- FULL REWORK ---\n", LogArchiveReason.FULL_REWORK)

        assertThat(archiveOf(id)).isEmpty()
    }

    /** The replace locks the row before it reads what it archives, so a line another writer added is not lost with it. */
    @Test
    fun `a line appended after the task was loaded is archived with the rest`() {
        val id = newTask("TLOG-32", log = "first\n")
        val loaded = repository.findById(id).orElseThrow()
        taskLog.append(id, "last\n")

        taskLog.replace(loaded, null, LogArchiveReason.PHASE_STARTED)

        assertThat(archiveOf(id).single()["log_text"]).isEqualTo("first\nlast\n")
    }

    /**
     * An append and a replace racing for the row: the append holds it, uncommitted, when the replace asks for it. The
     * replace waits, then archives the log as the append left it — the late line is kept, not lost.
     */
    @Test
    fun `a replace that has to wait for an append archives the line the append added`() {
        val id = newTask("TLOG-37", log = "early\n")
        val loaded = repository.findById(id).orElseThrow()
        val appended = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            // Each worker as the test's own project: a thread of the pool carries no tenant of its own.
            val append =
                pool.submit(
                    TenantContext.wrap {
                        TransactionTemplate(transactionManager)
                            .apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }
                            .executeWithoutResult {
                                jdbc.update("UPDATE delivery_tasks SET log_output = log_output || 'late\n' WHERE id = ?", id)
                                appended.countDown()
                                release.await(30, TimeUnit.SECONDS)
                            }
                    },
                )
            assertThat(appended.await(30, TimeUnit.SECONDS)).isTrue()
            val replace = pool.submit(TenantContext.wrap { taskLog.replace(loaded, null, LogArchiveReason.PHASE_MOVED_ON) })
            Thread.sleep(500)
            assertThat(replace.isDone).describedAs("the replace waits for the row the append holds").isFalse()

            release.countDown()
            append.get(30, TimeUnit.SECONDS)
            replace.get(30, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }

        assertThat(archiveOf(id).single()["log_text"]).isEqualTo("early\nlate\n")
        assertThat(logOf(id)).isNull()
    }

    @Test
    fun `the archive goes with its task`() {
        val id = newTask("TLOG-33", log = "x\n")
        taskLog.replace(repository.findById(id).orElseThrow(), null, LogArchiveReason.PHASE_MOVED_ON)

        jdbc.update("DELETE FROM delivery_tasks WHERE id = ?", id)

        assertThat(archiveOf(id)).isEmpty()
    }

    @Test
    fun `the archive lists a task's replaced logs newest first, without their text, and hands one over whole`() {
        val id = newTask("TLOG-34", log = "plan\n")
        taskLog.replace(repository.findById(id).orElseThrow(), null, LogArchiveReason.PHASE_MOVED_ON, phase = DeliveryPhase.PLAN)
        taskLog.append(id, "implement\n")
        val implement = repository.findById(id).orElseThrow()
        taskLog.replace(implement, "--- FULL REWORK ---\n", LogArchiveReason.FULL_REWORK, phase = DeliveryPhase.IMPLEMENT)

        val summaries = taskLogArchiveService.summaries(id)

        assertThat(summaries.map { it.phase to it.reason }).containsExactly(
            DeliveryPhase.IMPLEMENT to LogArchiveReason.FULL_REWORK,
            DeliveryPhase.PLAN to LogArchiveReason.PHASE_MOVED_ON,
        )
        assertThat(summaries.map { it.epoch }).containsExactly(1, 0)
        assertThat(taskLogArchiveService.log(id, summaries.last().id).logText).isEqualTo("plan\n")
    }

    @Test
    fun `another task's archived log, or a task that is gone, is not found`() {
        val mine = newTask("TLOG-35", log = "mine\n")
        val theirs = newTask("TLOG-36", log = "theirs\n")
        taskLog.replace(repository.findById(theirs).orElseThrow(), null, LogArchiveReason.PHASE_MOVED_ON)
        val theirLog = taskLogArchiveService.summaries(theirs).single().id

        assertThatThrownBy { taskLogArchiveService.log(mine, theirLog) }.isInstanceOf(NotFoundException::class.java)
        assertThatThrownBy { taskLogArchiveService.summaries(UUID.randomUUID()) }.isInstanceOf(NotFoundException::class.java)
    }
}
