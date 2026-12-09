package com.synder.cruise.notifications.slack

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.notifications.QuestionKind
import com.synder.cruise.notifications.slack.domain.SlackQuestion
import com.synder.cruise.notifications.slack.domain.TaskSlackChannel
import com.synder.cruise.notifications.slack.repository.SlackQuestionRepository
import com.synder.cruise.notifications.slack.repository.TaskKeyRepository
import com.synder.cruise.notifications.slack.repository.TaskSlackChannelRepository
import com.synder.cruise.tenancy.AsSeedProject
import com.synder.cruise.tenancy.TenantContext
import java.time.Instant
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
 * The task's Slack channel and its questions against a real database: one open channel per task, a question found from
 * Slack's event by the organization alone, and both going with their task.
 *
 * Quartz is off: the scheduled passes must not touch the tasks under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class SlackRecordsIntegrationTest {
    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var channels: TaskSlackChannelRepository

    @Autowired lateinit var questions: SlackQuestionRepository

    @Autowired lateinit var keys: TaskKeyRepository

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'SLK-%'")
    }

    private fun task(key: String): UUID = tasks.save(DeliveryTask(issueKey = key, summary = "s", phase = DeliveryPhase.RESEARCH)).id!!

    private fun orgId(): UUID = jdbc.queryForObject("SELECT org_id FROM projects WHERE id = ?", UUID::class.java, TenantContext.get()!!.projectId)!!

    @Test
    fun `a task has one open channel at most, and as many archived ones as it outlived`() {
        val taskId = task("SLK-1")
        channels.saveAndFlush(TaskSlackChannel(taskId, "G1", "slk-1", archivedAt = Instant.now()))
        channels.saveAndFlush(TaskSlackChannel(taskId, "G2", "slk-1-2"))

        assertThatThrownBy {
            channels.saveAndFlush(
                TaskSlackChannel(taskId, "G3", "slk-1-3"),
            )
        }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(channels.findFirstByTaskIdAndArchivedAtIsNull(taskId)?.channelId).isEqualTo("G2")
    }

    @Test
    fun `a channel keeps its pinned status, and its task is found from Slack's event by the organization alone`() {
        val taskId = task("SLK-5")
        val channel = channels.saveAndFlush(TaskSlackChannel(taskId, "C5", "slk-5"))
        channel.statusTs = "1700000000.0005"
        channel.statusDigest = "a".repeat(64)
        channels.saveAndFlush(channel)

        assertThat(channels.findById(channel.id!!).get().statusTs).isEqualTo("1700000000.0005")
        assertThat(channels.findByArchivedAtIsNull().map { it.channelId }).contains("C5")
        val target = channels.findTarget(orgId(), "C5")
        assertThat(target?.taskId).isEqualTo(taskId)
        assertThat(target?.projectId).isEqualTo(TenantContext.get()!!.projectId)
        assertThat(channels.findTarget(UUID.randomUUID(), "C5")).isNull()
    }

    @Test
    fun `a task is found by its key in any case within the organization, and nowhere else`() {
        val taskId = task("SLK-6")

        assertThat(keys.findByKey(orgId(), "slk-6").map { it.taskId }).containsExactly(taskId)
        assertThat(keys.findByKey(orgId(), "SLK-6").single().projectId).isEqualTo(TenantContext.get()!!.projectId)
        assertThat(keys.findByKey(UUID.randomUUID(), "SLK-6")).isEmpty()
        assertThat(keys.findTargetById(orgId(), taskId)?.taskId).isEqualTo(taskId)
        assertThat(keys.findTargetById(UUID.randomUUID(), taskId)).isNull()
    }

    @Test
    fun `a question is found by its thread within the organization, and nowhere else`() {
        val taskId = task("SLK-2")
        val question = questions.saveAndFlush(SlackQuestion(taskId, QuestionKind.RESEARCH, UUID.randomUUID(), "G9", "1700000000.0001"))

        val target = questions.findTarget(orgId(), "G9", "1700000000.0001")

        assertThat(target?.questionId).isEqualTo(question.id)
        assertThat(target?.projectId).isEqualTo(TenantContext.get()!!.projectId)
        assertThat(questions.findTarget(UUID.randomUUID(), "G9", "1700000000.0001")).isNull()
        assertThat(questions.findTarget(orgId(), "G9", "1700000000.0002")).isNull()
        assertThatThrownBy { questions.saveAndFlush(SlackQuestion(taskId, QuestionKind.RESEARCH, UUID.randomUUID(), "G9", "1700000000.0001")) }
            .isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun `a channel's open question is its latest one not answered, within the organization`() {
        val taskId = task("SLK-4")
        val earlier =
            questions.saveAndFlush(
                SlackQuestion(taskId, QuestionKind.RESEARCH, UUID.randomUUID(), "G7", "1.0", askedAt = Instant.now().minusSeconds(60)),
            )
        val later = questions.saveAndFlush(SlackQuestion(taskId, QuestionKind.QA_CLARIFICATION, UUID.randomUUID(), "G7", "2.0"))

        assertThat(questions.findOpenInChannel(orgId(), "G7")?.questionId).isEqualTo(later.id)
        later.answeredAt = Instant.now()
        questions.saveAndFlush(later)
        assertThat(questions.findOpenInChannel(orgId(), "G7")?.questionId).isEqualTo(earlier.id)
        assertThat(questions.findOpenInChannel(orgId(), "G8")).isNull()
        assertThat(questions.findOpenInChannel(UUID.randomUUID(), "G7")).isNull()
    }

    @Test
    fun `channels and questions go with their task`() {
        val taskId = task("SLK-3")
        channels.saveAndFlush(TaskSlackChannel(taskId, "G4", "slk-3"))
        questions.saveAndFlush(SlackQuestion(taskId, QuestionKind.QA_CLARIFICATION, UUID.randomUUID(), "G4", "1.0"))

        jdbc.update("DELETE FROM delivery_tasks WHERE id = ?", taskId)

        assertThat(jdbc.queryForObject("SELECT count(*) FROM task_slack_channels WHERE task_id = ?", Int::class.java, taskId)).isZero()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM slack_questions WHERE task_id = ?", Int::class.java, taskId)).isZero()
    }
}
