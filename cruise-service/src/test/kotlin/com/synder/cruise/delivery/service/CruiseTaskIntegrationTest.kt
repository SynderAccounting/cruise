package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.TaskBug
import com.synder.cruise.delivery.domain.TaskBugSource
import com.synder.cruise.delivery.domain.TaskSource
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.dto.CloseTaskRequest
import com.synder.cruise.delivery.dto.CreateCruiseTaskRequest
import com.synder.cruise.delivery.dto.QaBugReport
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.Tenant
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
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles

/**
 * Tasks made in Cruise (ACME-1459) on Acme's projects from [TenancyFixture], against the database: their keys — the
 * project's prefix and number, per project — their text, repositories and phases, and that nothing about them reaches
 * Jira: no status move, and a phase's context is the task's own text.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class CruiseTaskIntegrationTest {
    @Autowired lateinit var deliveryService: DeliveryService

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var writer: DeliveryTaskWriter

    @Autowired lateinit var taskKeys: TaskKeys

    @Autowired lateinit var taskJiraStatusService: TaskJiraStatusService

    @Autowired lateinit var contextReader: JiraPhaseContextReader

    @Autowired lateinit var cruiseBugsService: CruiseBugsService

    @Autowired lateinit var taskCloseService: TaskCloseService

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private lateinit var fixture: TenancyFixture

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "cruise-tasks-${UUID.randomUUID().toString().take(6)}")
        setting(fixture.acmeWeb, DeliverySettingKeys.TARGET_REPOS, """["web-app", "web-api"]""")
        setting(fixture.acmeApi, DeliverySettingKeys.TARGET_REPOS, """["api"]""")
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        fixture.close()
        settings.evict()
    }

    private fun setting(
        tenant: Tenant,
        key: String,
        value: String,
    ) {
        jdbc.update(
            "INSERT INTO settings (key, value, category, encrypted, org_id, project_id) VALUES (?, ?, 'DELIVERY_SETTING', false, ?, ?)",
            key,
            value,
            tenant.orgId,
            tenant.projectId,
        )
        settings.evict()
    }

    private fun <T> inProject(
        tenant: Tenant,
        block: () -> T,
    ): T = TenantContext.run(tenant) { block() }

    private fun request(
        title: String = "Round invoice totals half-up",
        repos: List<String> = listOf("web-app"),
        devTested: Boolean = false,
    ) = CreateCruiseTaskRequest(
        title = title,
        description = "Totals in multi-currency invoices round half-even today.\n\nThey should round half-up.",
        issueType = "Task",
        repos = repos,
        devTested = devTested,
    )

    private fun stored(id: String): DeliveryTask = inProject(fixture.acmeWeb) { tasks.findById(UUID.fromString(id)).orElseThrow() }

    @Test
    fun `a task made in Cruise gets the project's prefix and next number, its text, repositories and no tracker`() {
        val first = inProject(fixture.acmeWeb) { deliveryService.createInCruise(request(), "dev@acme.example") }
        val second = inProject(fixture.acmeWeb) { deliveryService.createInCruise(request(title = "Second"), "dev@acme.example") }

        assertThat(first.issueKey).isEqualTo("WEB-1")
        assertThat(second.issueKey).isEqualTo("WEB-2")
        assertThat(first.tracker).isEqualTo(TaskTracker.NONE)
        assertThat(first.source).isEqualTo(TaskSource.CRUISE)
        assertThat(first.description).startsWith("Totals in multi-currency invoices")
        val task = stored(first.id)
        assertThat(task.summary).isEqualTo("Round invoice totals half-up")
        assertThat(task.issueType).isEqualTo("Task")
        assertThat(task.repoTargets.map { it.repo }).containsExactly("web-app")
        assertThat(task.repoTargets.single().branch).isEqualTo("WEB-1-AI-round-invoice-totals-half-up")
        assertThat(task.jiraStatus).isNull()
    }

    @Test
    fun `each project counts its own tasks, and a prefix set for the project is used`() {
        val api = inProject(fixture.acmeApi) { deliveryService.createInCruise(request(repos = listOf("api")), null) }
        setting(fixture.acmeWeb, DeliverySettingKeys.TASK_KEY_PREFIX, "ACMEWEB")
        val web = inProject(fixture.acmeWeb) { deliveryService.createInCruise(request(), null) }

        assertThat(api.issueKey).isEqualTo("API-1")
        assertThat(web.issueKey).isEqualTo("ACMEWEB-1")
    }

    @Test
    fun `a prefix that is the project's Jira key makes no task, and the setting refuses it`() {
        setting(fixture.acmeWeb, DeliverySettingKeys.JIRA_PROJECT_KEY, "WEB")

        inProject(fixture.acmeWeb) {
            assertThat(taskKeys.prefix(fixture.acmeWeb.projectId!!)).isEqualTo("WEBC")
            assertThatThrownBy { taskKeys.validate(DeliverySettingKeys.TASK_KEY_PREFIX, "web") }
                .isInstanceOf(IllegalArgumentException::class.java)
            assertThat(taskKeys.validate(DeliverySettingKeys.TASK_KEY_PREFIX, " acme ")).isEqualTo("ACME")
            assertThatThrownBy { taskKeys.validate(DeliverySettingKeys.TASK_KEY_PREFIX, "A1") }.isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `with no repositories named, the project's only one is taken, and with several the task waits for them`() {
        val several = inProject(fixture.acmeWeb) { deliveryService.createInCruise(request(repos = emptyList()), null) }
        val single = inProject(fixture.acmeApi) { deliveryService.createInCruise(request(repos = emptyList()), null) }

        assertThat(stored(several.id).repoTargets).isEmpty()
        assertThat(single.repoTargets.map { it.repo }).containsExactly("api")
    }

    @Test
    fun `a prefix made from a long project key stops at ten letters, so a key fits its column`() {
        assertThat(TaskKeys.derived("a-b-c-d-e-f-g-h-i-j-k-l")).isEqualTo("ABCDEFGHIJ")
        assertThat(TaskKeys.derived("a-b-c-d-e-f-g-h-i-j-k-l", jiraKey = "ABCDEFGHIJ")).isEqualTo("ABCDEFGHIC")
    }

    @Test
    fun `the Prompts page previews a task made in Cruise with its own text`() {
        val made = inProject(fixture.acmeWeb) { deliveryService.createInCruise(request(), null) }

        val prompt =
            inProject(fixture.acmeWeb) {
                deliveryService.previewPhasePrompt(UUID.fromString(made.id), DeliveryPhase.RESEARCH, PromptTemplates.BUILT_IN)
            }

        assertThat(prompt).contains("Totals in multi-currency invoices round half-even today.")
    }

    @Test
    fun `repositories must be the project's, and a dev-tested task carries the dev-testing label`() {
        inProject(fixture.acmeWeb) {
            assertThatThrownBy { deliveryService.createInCruise(request(repos = listOf("someone-elses")), null) }
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("someone-elses")
        }
        setting(fixture.acmeWeb, DeliverySettingKeys.QA_DEV_TESTING_LABEL, "self-tested")
        val tested = inProject(fixture.acmeWeb) { deliveryService.createInCruise(request(devTested = true), null) }

        assertThat(stored(tested.id).jiraLabelsList()).describedAs("the label the project named").containsExactly("self-tested")
    }

    /** The label is the project's own: none stands in for it, and a project that named none carries none. */
    @Test
    fun `a dev-tested task of a project that named no dev-testing label carries no label`() {
        val made = inProject(fixture.acmeApi) { deliveryService.createInCruise(request(repos = listOf("api"), devTested = true), null) }
        val tested = inProject(fixture.acmeApi) { tasks.findById(UUID.fromString(made.id)).orElseThrow() }

        assertThat(tested.jiraLabelsList()).isEmpty()
        assertThat(tested.hasQaPhases()).describedAs("an organization without QA has no QA phase to drop").isFalse()
    }

    @Test
    fun `nothing of a task made in Cruise reaches Jira, and its phases read its own text`() {
        val made = inProject(fixture.acmeWeb) { deliveryService.createInCruise(request(), null) }
        val task = stored(made.id)

        assertThat(taskJiraStatusService.moveTo(task, "In Progress")).isFalse()
        assertThat(task.jiraStatus).isNull()
        assertThat(task.jiraTransitionError).isNull()

        task.phase = DeliveryPhase.RESEARCH
        val context = contextReader.read(task)!!
        assertThat(context.description).startsWith("Totals in multi-currency invoices")
        assertThat(context.sourceNotes).contains(JiraPhaseContextReader.IN_CRUISE_NOTE)
        assertThat(context.comments).isEmpty()
    }

    @Test
    fun `its text is edited by hand, and a Jira task's is not`() {
        val made = inProject(fixture.acmeWeb) { deliveryService.createInCruise(request(), null) }
        val edited = inProject(fixture.acmeWeb) { deliveryService.updateDescription(UUID.fromString(made.id), "  New text  ") }
        assertThat(edited.description).isEqualTo("New text")

        val jiraTask = inProject(fixture.acmeWeb) { writer.create(DeliveryTask(issueKey = "ACME-1", summary = "From Jira")) {} }
        inProject(fixture.acmeWeb) {
            assertThatThrownBy { deliveryService.updateDescription(jiraTask.id!!, "no") }
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("Jira")
        }
    }

    @Test
    fun `a bug is filed on a task made in Cruise while it is in QA, with the project's next key, and fixed as a Jira bug is read`() {
        val made = inProject(fixture.acmeWeb) { deliveryService.createInCruise(request(), null) }
        val task = stored(made.id)
        inProject(fixture.acmeWeb) {
            assertThatThrownBy { cruiseBugsService.report(task, "Too early", null, TaskBugSource.PERSON, "qa@acme.example") }
                .describedAs("not in QA yet")
                .isInstanceOf(IllegalArgumentException::class.java)
        }
        task.phase = DeliveryPhase.TESTING

        val bug =
            inProject(
                fixture.acmeWeb,
            ) { cruiseBugsService.report(task, "Totals still round half-even", "Steps: …", TaskBugSource.PERSON, "qa@acme.example") }

        assertThat(bug.bugKey).isEqualTo("WEB-2")
        inProject(fixture.acmeWeb) {
            assertThat(cruiseBugsService.list(task).map { it.key }).containsExactly("WEB-2")
            assertThat(cruiseBugsService.isCruiseBug("WEB-2")).isTrue()
            val issue = cruiseBugsService.issueOf("WEB-2")!!
            assertThat(issue.summary).isEqualTo("Totals still round half-even")
            assertThat(issue.status).isEqualTo(TaskBug.OPEN)
            assertThat(cruiseBugsService.moveTo("WEB-2", "Fixed")).isTrue()
            assertThat(cruiseBugsService.issueOf("WEB-2")!!.status).isEqualTo("Fixed")
            assertThat(cruiseBugsService.isCruiseBug("ACME-77")).describedAs("a Jira bug's key").isFalse()
        }
    }

    @Test
    fun `a Jira task's bugs are never filed in Cruise`() {
        val jiraTask =
            inProject(fixture.acmeWeb) { writer.create(DeliveryTask(issueKey = "ACME-2", summary = "From Jira", phase = DeliveryPhase.TESTING)) {} }

        inProject(fixture.acmeWeb) {
            assertThatThrownBy { cruiseBugsService.report(jiraTask, "No", null, TaskBugSource.PERSON, null) }
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("Jira")
        }
    }

    @Test
    fun `a QA agent's bug lists its steps and outcomes under their headings`() {
        val report = QaBugReport(title = "Wrong total", description = "On the invoice page.", steps = "1. Open", expected = "10.01", actual = "10.00")

        assertThat(report.text()).isEqualTo("On the invoice page.\n\n**Steps to reproduce**\n1. Open\n\n**Expected**\n10.01\n\n**Actual**\n10.00")
        assertThat(QaBugReport(title = "Bare").text()).isNull()
    }

    @Test
    fun `a task made in Cruise is closed as done by a role the project lets, and reads as any Done task`() {
        setting(fixture.acmeWeb, DeliverySettingKeys.CLOSE_BY_ROLE, """{"LEAD": ["RESEARCH"]}""")
        val made = inProject(fixture.acmeWeb) { deliveryService.createInCruise(request(), "dev@acme.example") }
        val id = UUID.fromString(made.id)
        signIn("qa@acme.example", Roles.QA)
        inProject(fixture.acmeWeb) {
            assertThat(deliveryService.getById(id).canClose).isFalse()
            assertThatThrownBy { taskCloseService.close(id, CloseTaskRequest(reason = "not mine to close")) }
                .isInstanceOf(TaskActionRefusal::class.java)
                .hasMessageContaining("You may not close WEB-1 at Research")
        }
        signIn("lead@acme.example", Roles.LEAD)

        val outcome =
            inProject(fixture.acmeWeb) {
                assertThat(deliveryService.getById(id).canClose).isTrue()
                taskCloseService.close(id, CloseTaskRequest(moveJira = true, closePullRequests = true, reason = "Done by hand in web-app"))
            }

        assertThat(outcome.done).contains("Moved WEB-1 to Done from Research")
        val task = stored(made.id)
        assertThat(task.phase).isEqualTo(DeliveryPhase.DONE)
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.COMPLETED)
        assertThat(task.completedAt).isNotNull()
        assertThat(tasks.logOf(task.id!!)).contains("Closed as done at Research by lead@acme.example: Done by hand in web-app")
        assertThat(task.jiraStatus).describedAs("a task made in Cruise has no Jira issue to move").isNull()
        assertThat(inProject(fixture.acmeWeb) { deliveryService.getById(id).canClose }).describedAs("a done task is closed already").isFalse()
    }

    private fun signIn(
        email: String,
        vararg roles: String,
    ) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(email, "x", roles.map { SimpleGrantedAuthority("ROLE_$it") })
    }
}
