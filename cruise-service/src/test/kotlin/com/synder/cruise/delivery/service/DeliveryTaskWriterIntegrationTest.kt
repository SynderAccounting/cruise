package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryInsight
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaClarification
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.AsSeedProject
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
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
 * [DeliveryTaskWriter.update] against a real database. What it promises is about rows — that the task's row is the
 * update's from its read to its commit, so another writer of the task waits and then works on what it wrote, and that
 * writing one column leaves every child row as somebody else may have left it meanwhile — so every check below reads the
 * row with plain SQL, and every "meanwhile" is another connection committing while the update is under way.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class DeliveryTaskWriterIntegrationTest {
    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var targets: DeliveryRepoTargetRepository

    @Autowired lateinit var writer: DeliveryTaskWriter

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    /** The repo targets and the insights go with the task: their task_id foreign keys are ON DELETE CASCADE. */
    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'TWR-%'")
    }

    private fun newTask(key: String): UUID =
        tasks
            .save(
                DeliveryTask(issueKey = key, summary = "s", phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.WAITING_APPROVAL),
            ).id!!

    private fun newTarget(
        taskId: UUID,
        repo: String,
    ): UUID = targets.save(DeliveryRepoTarget(taskId = taskId, repo = repo, branch = "TWR-$repo")).id!!

    /** Another writer: its own thread, so its own connection and its own transaction, committed before this returns. */
    private fun meanwhile(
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

    /** [block] as the seed project, on whatever thread runs it: a thread of the test's own carries no tenant. */
    private fun <T> asSeed(block: () -> T): T = TenantContext.run(TestTenancy.SEED, block)

    /**
     * Waits until another connection to the database waits on a lock, as Postgres reports it: the writer the caller started.
     * Not told apart by its statement, which Postgres keeps only the first kilobyte of — the column list of a task's read is
     * longer. False when [finished] says the writer got through without waiting, or after ten seconds.
     */
    private fun awaitAWriterWaitingOnTheTask(finished: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline && !finished()) {
            val waiting =
                jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity " +
                        "WHERE datname = current_database() AND pid <> pg_backend_pid() AND wait_event_type = 'Lock'",
                    Int::class.java,
                )
            if ((waiting ?: 0) > 0) return true
            Thread.sleep(20)
        }
        return false
    }

    @Test
    fun `an update writes the columns it changed and keeps what another writer changed meanwhile on its children`() {
        val id = newTask("TWR-1")
        val backend = newTarget(id, "backend")
        val listener = newTarget(id, "listener")

        writer.update(id) { task ->
            // Committed after this copy was loaded and before it is written: the task's own row is the update's until it
            // commits, its children's rows are not.
            meanwhile("UPDATE delivery_repo_targets SET approval_count = 2 WHERE id = ?", backend)
            meanwhile("UPDATE delivery_repo_targets SET pr_url = 'https://github.com/o/listener/pull/9' WHERE id = ?", listener)
            task.jiraStatus = "In Review"
            task.repoTargets.single { it.repo == "backend" }.reviewMonitorActive = true
        }

        assertThat(column("delivery_tasks", "jira_status", id, String::class.java)).isEqualTo("In Review")
        assertThat(column("delivery_repo_targets", "review_monitor_active", backend, Boolean::class.java)).isTrue()
        assertThat(column("delivery_repo_targets", "approval_count", backend, Int::class.java))
            .describedAs("nor is a column of a child it changed something else on")
            .isEqualTo(2)
        assertThat(column("delivery_repo_targets", "pr_url", listener, String::class.java))
            .describedAs("nor a child it did not touch")
            .isEqualTo("https://github.com/o/listener/pull/9")
    }

    /**
     * Two writers of one task at once, the second while the first is in the middle of its change: the second waits on the
     * task's row until the first commits, then works on what the first wrote. Neither change is lost.
     */
    @Test
    fun `a second update of a task waits for the first and then works on what the first wrote`() {
        val id = newTask("TWR-7")
        val firstLoaded = CountDownLatch(1)
        val firstMayFinish = CountDownLatch(1)
        val secondRead = AtomicReference<String?>()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first =
                pool.submit<Unit> {
                    asSeed {
                        writer.update(id) { task ->
                            firstLoaded.countDown()
                            check(firstMayFinish.await(30, TimeUnit.SECONDS)) { "the first update was never let finish" }
                            task.jiraStatus = "first"
                        }
                    }
                }
            assertThat(firstLoaded.await(30, TimeUnit.SECONDS)).isTrue()
            val second =
                pool.submit<Unit> {
                    asSeed {
                        writer.update(id) { task ->
                            secondRead.set(task.jiraStatus)
                            task.jiraStatus = "${task.jiraStatus}+second"
                        }
                    }
                }
            val waited = awaitAWriterWaitingOnTheTask(finished = second::isDone)
            firstMayFinish.countDown()
            first.get(30, TimeUnit.SECONDS)
            second.get(30, TimeUnit.SECONDS)

            assertThat(column("delivery_tasks", "jira_status", id, String::class.java))
                .describedAs("both changes are on the row, the second made on top of the first")
                .isEqualTo("first+second")
            assertThat(secondRead.get()).describedAs("what the second update read").isEqualTo("first")
            assertThat(waited).describedAs("the second update waited on the task's row while the first held it").isTrue()
        } finally {
            firstMayFinish.countDown()
            pool.shutdownNow()
        }
    }

    /**
     * The lock an update holds is PostgreSQL's `FOR NO KEY UPDATE`: another writer of the task's row is kept out until the
     * update commits, while a row that only refers to the task is inserted at once. A run queued or a snapshot written in a
     * transaction of its own during an update relies on that: under `FOR UPDATE` it would wait for the very update that
     * waits for it.
     */
    @Test
    fun `while an update runs the task's row is locked against writers but not against rows that refer to it`() {
        val id = newTask("TWR-8")
        val project = column("delivery_tasks", "project_id", id, UUID::class.java)
        var refused: Throwable? = null

        writer.update(id) { task ->
            val other = Executors.newSingleThreadExecutor()
            try {
                refused =
                    runCatching {
                        other
                            .submit<Unit> { jdbc.queryForList("SELECT id FROM delivery_tasks WHERE id = ? FOR NO KEY UPDATE NOWAIT", id) }
                            .get(30, TimeUnit.SECONDS)
                    }.exceptionOrNull()
            } finally {
                other.shutdownNow()
            }
            meanwhile("INSERT INTO delivery_repo_targets (task_id, project_id, repo, branch) VALUES (?, ?, 'web', 'TWR-web')", id, project!!)
            task.jiraStatus = "In Review"
        }

        assertThat(refused).describedAs("another writer of the task, asked not to wait for it").isNotNull()
        assertThat(refused?.cause).hasMessageContaining("could not obtain lock")
        assertThat(jdbc.queryForList("SELECT repo FROM delivery_repo_targets WHERE task_id = ?", String::class.java, id)).containsExactly("web")
        assertThat(column("delivery_tasks", "jira_status", id, String::class.java)).isEqualTo("In Review")
    }

    /**
     * What a hand-over to the next repository relies on: the insights a session's wrap-up adds through an update are
     * inserted with it, and the start that follows saves the task the update returned — which must not insert them again.
     */
    @Test
    fun `children an update adds are inserted once, and saving the task it returned inserts none again`() {
        val id = newTask("TWR-2")

        val returned =
            writer.update(id) { task ->
                task.insights.add(DeliveryInsight(taskId = id, phase = DeliveryPhase.IMPLEMENT, source = "review (backend)", summary = "x"))
                task
            }!!
        tasks.save(returned)

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM delivery_insights WHERE task_id = ?", Int::class.java, id)).isEqualTo(1)
    }

    /** How a task is born — the Jira sync, an issue taken in by hand: the task, then what needs its id, in one go. */
    @Test
    fun `a task created with its repo targets is stored with them, each once and with its id`() {
        val task = DeliveryTask(issueKey = "TWR-4", summary = "s", phase = DeliveryPhase.RESEARCH, phaseStatus = PhaseStatus.PENDING)

        val created = writer.create(task) { it.repoTargets.add(DeliveryRepoTarget(taskId = it.id!!, repo = "backend", branch = "TWR-4-s")) }

        assertThat(created.repoTargets.single().id).describedAs("the id is set on the very target that was added").isNotNull()
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM delivery_repo_targets WHERE task_id = ?", Int::class.java, created.id))
            .isEqualTo(1)
    }

    /** What a change of a task's repositories does: the leaving rows go off the task in the update and are deleted after it. */
    @Test
    fun `a repo target taken off the task in an update and deleted once it is written is gone, and the one added is there`() {
        val id = newTask("TWR-5")
        newTarget(id, "backend")
        newTarget(id, "listener")

        val leaving =
            writer.update(id) { task ->
                val leaving = task.repoTargets.filter { it.repo == "listener" }
                task.repoTargets.add(DeliveryRepoTarget(taskId = id, repo = "web", branch = "TWR-web"))
                task.repoTargets.removeAll(leaving)
                leaving
            }!!
        targets.deleteAll(leaving)

        assertThat(jdbc.queryForList("SELECT repo FROM delivery_repo_targets WHERE task_id = ? ORDER BY repo", String::class.java, id))
            .containsExactly("backend", "web")
    }

    /** Two questions computed the same round: the database keeps one, and the other's writer hears it as what it is. */
    @Test
    fun `a write that breaks a constraint is reported as a data integrity violation`() {
        val id = newTask("TWR-6")

        fun question(text: String) = QaClarification(taskId = id, phase = DeliveryPhase.TESTING, round = 1, question = text, askedAt = Instant.now())
        writer.update(id) { it.qaClarifications.add(question("which tenant?")) }

        assertThatThrownBy { writer.update(id) { it.qaClarifications.add(question("which region?")) } }
            .isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(jdbc.queryForObject("SELECT question FROM delivery_qa_clarifications WHERE task_id = ?", String::class.java, id))
            .isEqualTo("which tenant?")
    }

    @Test
    fun `a change that throws writes nothing`() {
        val id = newTask("TWR-3")

        assertThatThrownBy {
            writer.update(id) { task ->
                task.jiraStatus = "In Review"
                throw IllegalStateException("changed its mind")
            }
        }.hasMessage("changed its mind")

        assertThat(column("delivery_tasks", "jira_status", id, String::class.java)).isNull()
    }

    @Test
    fun `a task that is gone answers null`() {
        assertThat(writer.update(UUID.randomUUID()) { "never" }).isNull()
    }
}
