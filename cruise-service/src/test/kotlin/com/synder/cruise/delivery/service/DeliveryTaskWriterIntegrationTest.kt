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
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
 * [DeliveryTaskWriter.update] against a real database. What it promises is about rows — that writing one column leaves
 * every other column, and every child row, as somebody else may have left them meanwhile — so every check below reads the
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

    @Test
    fun `an update writes the columns it changed and keeps what another writer changed meanwhile, on the task and its children`() {
        val id = newTask("TWR-1")
        val backend = newTarget(id, "backend")
        val listener = newTarget(id, "listener")

        writer.update(id) { task ->
            // Committed after this copy was loaded and before it is written: the window every background writer has.
            meanwhile("UPDATE delivery_tasks SET phase_status = 'FAILED' WHERE id = ?", id)
            meanwhile("UPDATE delivery_repo_targets SET approval_count = 2 WHERE id = ?", backend)
            meanwhile("UPDATE delivery_repo_targets SET pr_url = 'https://github.com/o/listener/pull/9' WHERE id = ?", listener)
            task.jiraStatus = "In Review"
            task.repoTargets.single { it.repo == "backend" }.reviewMonitorActive = true
        }

        assertThat(column("delivery_tasks", "jira_status", id, String::class.java)).isEqualTo("In Review")
        assertThat(column("delivery_tasks", "phase_status", id, String::class.java))
            .describedAs("a column the update did not change is not written back")
            .isEqualTo("FAILED")
        assertThat(column("delivery_repo_targets", "review_monitor_active", backend, Boolean::class.java)).isTrue()
        assertThat(column("delivery_repo_targets", "approval_count", backend, Int::class.java))
            .describedAs("nor is a column of a child it changed something else on")
            .isEqualTo(2)
        assertThat(column("delivery_repo_targets", "pr_url", listener, String::class.java))
            .describedAs("nor a child it did not touch")
            .isEqualTo("https://github.com/o/listener/pull/9")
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
