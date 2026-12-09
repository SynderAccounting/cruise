package com.synder.cruise.delivery.needshuman

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.dto.CloseTaskRequest
import com.synder.cruise.delivery.dto.CreateCruiseTaskRequest
import com.synder.cruise.delivery.needshuman.domain.BaselineMoment
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.needshuman.domain.PrFileBaseline
import com.synder.cruise.delivery.needshuman.repository.PrFileBaselineRepository
import com.synder.cruise.delivery.needshuman.service.NeedsHumanDecisionsService
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.TaskActionRefusal
import com.synder.cruise.delivery.service.TaskCloseService
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles

/**
 * A task Cruise stopped for a person, against the database: a flag stands once a reason, holds the task and shows on its card
 * until a person settles it — Continue with Cruise, their note kept as a change request, or Take over, which closes the task in
 * Cruise for whoever may close it and leaves its issues as they are.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class NeedsHumanIntegrationTest {
    @Autowired lateinit var deliveryService: DeliveryService

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var needsHumanFlagsService: NeedsHumanFlagsService

    @Autowired lateinit var baselines: PrFileBaselineRepository

    @Autowired lateinit var needsHumanDecisionsService: NeedsHumanDecisionsService

    @Autowired lateinit var taskCloseService: TaskCloseService

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private lateinit var fixture: TenancyFixture

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "needs-human-${UUID.randomUUID().toString().take(6)}")
        setting(DeliverySettingKeys.TARGET_REPOS, """["web-app"]""")
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        fixture.close()
        settings.evict()
    }

    @Test
    fun `a flag stands once a reason, holds the task and shows on its card until a person lets Cruise go on`() {
        val id = made()
        val task = stored(id)

        inProject {
            assertThat(
                needsHumanFlagsService.raise(task, NeedsHumanReason.PR_GROWTH, "web-app #7 grew from 4 files to 9.", "pr-growth", "web-app", 7),
            ).isTrue()
            assertThat(needsHumanFlagsService.raise(task, NeedsHumanReason.PR_GROWTH, "web-app #7 grew to 10.", "pr-growth", "web-app", 7)).isFalse()
            assertThat(needsHumanFlagsService.raise(task, NeedsHumanReason.AGENT_ASKED, "The sandbox needs a 2FA code.", "the agent")).isTrue()
            assertThat(needsHumanFlagsService.isHeld(id)).isTrue()
            assertThat(deliveryService.getById(id).needsHuman.map { it.reason }).containsExactly("PR_GROWTH", "AGENT_ASKED")
        }
        assertThat(tasks.logOf(id)).contains("NEEDS A PERSON: The pull request grew past its plan — web-app #7")

        signIn("dev@acme.example", Roles.DEVELOPER)
        inProject { needsHumanDecisionsService.continueWithCruise(id, "dev@acme.example", " Keep the new client: the plan missed it ") }

        inProject {
            assertThat(needsHumanFlagsService.isHeld(id)).isFalse()
            assertThat(deliveryService.getById(id).needsHuman).isEmpty()
        }
        assertThat(column(id, "decision")).containsOnly("CONTINUE")
        assertThat(column(id, "decision_comment")).containsOnly("Keep the new client: the plan missed it")
        assertThat(jdbc.queryForList("SELECT comment FROM delivery_feedback WHERE task_id = ?", String::class.java, id))
            .containsExactly("Keep the new client: the plan missed it")
        assertThat(tasks.logOf(id)).contains("CONTINUE WITH CRUISE by dev@acme.example")
        inProject {
            assertThatThrownBy { needsHumanDecisionsService.continueWithCruise(id, "dev@acme.example", "again") }
                .describedAs("a second answer to the same stop finds nothing to settle")
                .isInstanceOf(TaskActionRefusal::class.java)
        }
        inProject {
            assertThat(
                needsHumanFlagsService.raise(stored(id), NeedsHumanReason.PR_GROWTH, "web-app #7 grew again.", "pr-growth", "web-app", 7),
            ).isTrue()
            assertThat(
                needsHumanFlagsService.raise(stored(id), NeedsHumanReason.AGENT_ASKED, "The sandbox needs a 2FA code.", "the agent", once = true),
            ).describedAs("an agent's line once raised and settled is not a new stop when its document is read again")
                .isFalse()
        }
    }

    @Test
    fun `take over closes the task in Cruise for whoever may close it, and a task nothing stopped is refused with why`() {
        setting(DeliverySettingKeys.CLOSE_BY_ROLE, """{"LEAD": ["RESEARCH"]}""")
        val id = made()
        signIn("dev@acme.example", Roles.DEVELOPER)
        inProject {
            assertThatThrownBy { needsHumanDecisionsService.continueWithCruise(id, "dev@acme.example", null) }
                .isInstanceOf(TaskActionRefusal::class.java)
                .hasMessageContaining("waits for nobody")
            needsHumanFlagsService.raise(stored(id), NeedsHumanReason.AGENT_ASKED, "The sandbox needs a 2FA code.", "the agent")
        }

        signIn("qa@acme.example", Roles.QA)
        inProject {
            assertThatThrownBy { needsHumanDecisionsService.takeOver(id, "qa@acme.example", "mine now") }
                .isInstanceOf(TaskActionRefusal::class.java)
                .hasMessageContaining("You may not close WEB-1 at Research")
            assertThat(needsHumanFlagsService.isHeld(id)).isTrue()
        }

        signIn("lead@acme.example", Roles.LEAD)
        inProject { needsHumanDecisionsService.takeOver(id, "lead@acme.example", "I finish it by hand") }

        assertThat(stored(id).phase).isEqualTo(DeliveryPhase.DONE)
        assertThat(column(id, "decision")).containsOnly("TAKE_OVER")
        assertThat(tasks.logOf(id))
            .contains("Taken over at Research by lead@acme.example: I finish it by hand")
            .contains("Left the pull requests and the task's issues as they are")
    }

    @Test
    fun `a task closed as done no longer waits for a person`() {
        setting(DeliverySettingKeys.CLOSE_BY_ROLE, """{"LEAD": ["RESEARCH"]}""")
        val id = made()
        inProject { needsHumanFlagsService.raise(stored(id), NeedsHumanReason.AGENT_ASKED, "The sandbox needs a 2FA code.", "the agent") }
        signIn("lead@acme.example", Roles.LEAD)

        inProject { taskCloseService.close(id, CloseTaskRequest(reason = "Done by hand")) }

        inProject { assertThat(needsHumanFlagsService.isHeld(id)).isFalse() }
        assertThat(column(id, "decision")).containsOnly("CLEARED_BY_CRUISE")
        assertThat(tasks.logOf(id)).contains("NO LONGER NEEDS A PERSON: The agent asks for a person — the task is done")
    }

    /** A look reads the latest baseline's count alone; when it was taken is one of the moments the guard knows. */
    @Test
    fun `a pull request's latest baseline is read without its files, and says when it was taken`() {
        val id = made()
        inProject {
            baselines.save(PrFileBaseline(id, "web-app", 7, "src/A.kt", 1, BaselineMoment.IMPLEMENT_APPROVED))
            baselines.save(PrFileBaseline(id, "web-app", 7, "src/A.kt\nsrc/B.kt", 2, BaselineMoment.LET_GO_ON))
        }
        jdbc.update("UPDATE pr_file_baselines SET created_at = now() - interval '1 hour' WHERE task_id = ? AND file_count = 1", id)

        val latest = inProject { baselines.findFirstByTaskIdAndRepoAndPrNumberOrderByCreatedAtDesc(id, "web-app", 7) }

        assertThat(latest?.fileCount).isEqualTo(2)
        assertThat(latest?.takenWhen).isEqualTo(BaselineMoment.LET_GO_ON)
        assertThatThrownBy {
            jdbc.update(
                "INSERT INTO pr_file_baselines (task_id, repo, pr_number, files, file_count, taken_when, project_id) " +
                    "VALUES (?, 'web-app', 8, 'src/A.kt', 1, 'Implement was approved', ?)",
                id,
                fixture.acmeWeb.projectId,
            )
        }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    private fun made(): UUID {
        val made =
            inProject {
                deliveryService.createInCruise(
                    CreateCruiseTaskRequest(
                        title = "Refund memo",
                        description = "Keep the refund's reason in the memo.",
                        issueType = "Task",
                        repos = listOf("web-app"),
                    ),
                    "dev@acme.example",
                )
            }
        return UUID.fromString(made.id)
    }

    private fun stored(id: UUID): DeliveryTask = inProject { tasks.findById(id).orElseThrow() }

    private fun column(
        id: UUID,
        name: String,
    ): List<String?> = jdbc.queryForList("SELECT $name FROM needs_human_flags WHERE task_id = ?", String::class.java, id)

    private fun <T> inProject(block: () -> T): T = TenantContext.run(fixture.acmeWeb) { block() }

    private fun setting(
        key: String,
        value: String,
    ) {
        jdbc.update(
            "INSERT INTO settings (key, value, category, encrypted, org_id, project_id) VALUES (?, ?, 'DELIVERY_SETTING', false, ?, ?)",
            key,
            value,
            fixture.acmeWeb.orgId,
            fixture.acmeWeb.projectId,
        )
        settings.evict()
    }

    private fun signIn(
        email: String,
        vararg roles: String,
    ) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(email, "x", roles.map { SimpleGrantedAuthority("ROLE_$it") })
    }
}
