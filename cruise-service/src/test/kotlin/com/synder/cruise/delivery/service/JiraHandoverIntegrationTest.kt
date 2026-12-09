package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.JiraApiException
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.tenancy.AsSeedProject
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.anyMap
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.never
import org.mockito.Mockito.reset
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean

/**
 * The QA hand-over end to end against a real database, with the settings the migration seeds: an approval of a REVIEW
 * with no pull request to read writes the two fields Settings names, records the attempt, moves the task into QA and the
 * issue to QUEUED FOR TEST — all in the transactions the service runs in production. Jira refusing the fields leaves the
 * task in REVIEW with the texts on the failed attempt, and a fill-in by hand then writes a person's texts as theirs.
 *
 * Only Jira and GitHub are mocks. Quartz is off: the scheduled passes must not touch the tasks under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class JiraHandoverIntegrationTest {
    @Autowired lateinit var jiraHandoverService: JiraHandoverService

    @Autowired lateinit var handoverKeptService: HandoverKeptService

    @Autowired lateinit var handoverKeptCards: HandoverKeptCards

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var targets: DeliveryRepoTargetRepository

    @Autowired lateinit var dataSource: DataSource

    @MockitoBean lateinit var gitHubClient: GitHubClient

    @MockitoBean lateinit var jiraClient: JiraClient

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val emptyNotes = "What to test on top of the ticket:\nNothing to add.\n\nWhat else could be affected:\nNothing to add."

    /** The attempts go with their tasks. */
    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'PRH-%'")
        reset(jiraClient)
    }

    /** A task in REVIEW waiting for approval, its one repository without a pull request — nothing for a session to read. */
    private fun reviewTask(key: String): UUID {
        val id =
            tasks
                .save(
                    DeliveryTask(
                        issueKey = key,
                        summary = "s",
                        phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                        phase = DeliveryPhase.REVIEW,
                        phaseStatus = PhaseStatus.WAITING_APPROVAL,
                        jiraStatus = "In Review",
                    ),
                ).id!!
        targets.save(DeliveryRepoTarget(taskId = id, repo = "backend", branch = "$key-AI"))
        jdbc.update(
            "INSERT INTO delivery_phase_timings (project_id, task_id, phase, started_at) VALUES ('00000000-0000-4000-8000-0000000005d0', ?, 'REVIEW', now() - interval '1 hour')",
            id,
        )
        return id
    }

    private fun <T : Any> column(
        table: String,
        name: String,
        where: String,
        id: UUID,
        type: Class<T>,
    ): T? = jdbc.queryForObject("SELECT $name FROM $table WHERE $where = ?", type, id)

    private fun attempt(taskId: UUID): Map<String, Any?> =
        jdbc.queryForMap("SELECT * FROM jira_handovers WHERE task_id = ? ORDER BY started_at DESC LIMIT 1", taskId)

    @Test
    fun `an approval writes the fields Settings names, records the attempt and moves the task into QA`() {
        val id = reviewTask("PRH-1")

        jiraHandoverService.start(id, JiraHandoverTrigger.APPROVE, "kate@acme.example")

        verify(jiraClient).updateFields(
            "PRH-1",
            mapOf(
                "customfield_10009" to JiraClient.adfDocMultiline(emptyNotes),
                "customfield_10008" to JiraClient.adfDocMultiline("None"),
            ),
        )
        val a = attempt(id)
        assertThat(a["state"]).isEqualTo("WRITTEN")
        assertThat(a["trigger_kind"]).isEqualTo("APPROVE")
        assertThat(a["requested_by"]).isEqualTo("kate@acme.example")
        assertThat(a["worked_by"]).isEqualTo("no pull request to read")
        assertThat(a["qa_notes"]).isEqualTo(emptyNotes)
        assertThat(a["migration_config"]).isEqualTo("None")
        assertThat(a["finished_at"]).isNotNull()
        assertThat(column("delivery_tasks", "phase", "id", id, String::class.java)).isEqualTo("PREPARATION")
        assertThat(column("delivery_tasks", "phase_status", "id", id, String::class.java)).isEqualTo("WAITING_APPROVAL")
        verify(jiraClient).transitionToStatus("PRH-1", "QUEUED FOR TEST")
    }

    @Test
    fun `fields Jira refuses keep the task in REVIEW, and texts filled in by hand are then written as the person's`() {
        val id = reviewTask("PRH-2")
        doThrow(JiraApiException("Field 'customfield_10009' cannot be set")).`when`(jiraClient).updateFields(anyString(), anyMap())

        jiraHandoverService.start(id, JiraHandoverTrigger.APPROVE, "kate@acme.example")

        val failed = attempt(id)
        assertThat(failed["state"]).isEqualTo("FAILED")
        assertThat(failed["error"] as String).startsWith("Jira did not take the fields")
        assertThat(failed["qa_notes"]).isEqualTo(emptyNotes)
        assertThat(column("delivery_tasks", "phase", "id", id, String::class.java)).isEqualTo("REVIEW")
        assertThat(column("delivery_tasks", "phase_status", "id", id, String::class.java)).isEqualTo("WAITING_APPROVAL")
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        assertThat(jiraHandoverService.cardInfo(tasks.findById(id).get())!!.error).startsWith("Jira did not take the fields")

        assertThatThrownBy { jiraHandoverService.writeByHand(id, "my notes", " ", "kate@acme.example") }.isInstanceOf(JiraApiException::class.java)
        assertThat(
            jiraHandoverService
                .byHandForm(id)
                .fields
                .first()
                .text,
        ).isEqualTo("my notes")

        reset(jiraClient)
        jiraHandoverService.writeByHand(
            id,
            "What to test on top of the ticket:\n- Memo\n\nWhat else could be affected:\nNothing to add.",
            null,
            "kate@acme.example",
        )

        val written = attempt(id)
        assertThat(written["state"]).isEqualTo("WRITTEN")
        assertThat(written["worked_by"]).isEqualTo("kate@acme.example by hand")
        assertThat(written["migration_config"]).isEqualTo("None")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM jira_handovers WHERE task_id = ?", Int::class.java, id)).isEqualTo(3)
        assertThat(column("delivery_tasks", "phase", "id", id, String::class.java)).isEqualTo("PREPARATION")
        verify(jiraClient).transitionToStatus("PRH-2", "QUEUED FOR TEST")
    }

    @Test
    fun `a field a person wrote stays as it is, the card offers Cruise's version, and Replace in Jira writes it`() {
        val id = reviewTask("PRH-3")
        `when`(jiraClient.getContextFields("PRH-3", listOf("customfield_10009", "customfield_10008")))
            .thenReturn(mapOf("customfield_10008" to "Run the group backfill first"))

        jiraHandoverService.start(id, JiraHandoverTrigger.APPROVE, "kate@acme.example")

        verify(jiraClient).updateFields("PRH-3", mapOf("customfield_10009" to JiraClient.adfDocMultiline(emptyNotes)))
        val a = attempt(id)
        assertThat(a["state"]).isEqualTo("WRITTEN")
        assertThat(a["migration_config_kept"]).isEqualTo(true)
        assertThat(a["qa_notes_kept"]).isEqualTo(false)
        assertThat(column("delivery_tasks", "phase", "id", id, String::class.java)).isEqualTo("PREPARATION")
        val task = tasks.findById(id).get()
        assertThat(handoverKeptCards.of(listOf(task))[id].orEmpty().map { it.field to it.text }).containsExactly("MIGRATION_CONFIG" to "None")

        handoverKeptService.decide(id, HandoverField.MIGRATION_CONFIG, replace = true, person = "kate@acme.example")

        verify(jiraClient).updateFields("PRH-3", mapOf("customfield_10008" to JiraClient.adfDocMultiline("None")))
        assertThat(attempt(id)["migration_config_kept"]).isEqualTo(false)
        assertThat(handoverKeptCards.of(listOf(task))).isEmpty()
        assertThatThrownBy { handoverKeptService.decide(id, HandoverField.MIGRATION_CONFIG, replace = false, person = "kate@acme.example") }
            .isInstanceOf(IllegalStateException::class.java)
    }
}
